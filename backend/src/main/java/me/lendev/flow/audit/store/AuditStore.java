package me.lendev.flow.audit.store;

import java.time.*;
import java.time.temporal.ChronoUnit;
import java.util.*;

import com.mybatisflex.core.row.RowMapperInvoker;
import me.lendev.flow.audit.AuditProperties;
import me.lendev.flow.audit.model.*;
import me.lendev.flow.audit.query.mapper.AuditQueryMapper;
import me.lendev.flow.audit.store.mapper.AuditStoreMapper;
import org.apache.ibatis.session.SqlSessionFactory;
import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.ObjectMapper;

/**
 * 同数据源的持久化审计队列（outbox）：生产者绝不在业务事务内直接调用消费者， 二者仅通过队列记录交接。
 */
@Repository
public class AuditStore {

    private final Clock clock;
    private final AuditEventWriter events;
    private final AuditDeliveryStore delivery;
    private final AuditRecoveryService recovery;

    /**
     * 让投递、恢复和独立意图共用同一个新事务模板。
     */
    public AuditStore(AuditStoreMapper mapper, AuditQueryMapper logs, SqlSessionFactory sqlSessions, ObjectMapper json,
                      PlatformTransactionManager manager, AuditProperties properties, Clock clock) {
        this.clock = clock;
        var independent = new TransactionTemplate(manager);
        independent.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        var codec = new AuditPayloadCodec(json, properties);
        events = new AuditEventWriter(mapper, properties, clock, independent, codec);
        delivery = new AuditDeliveryStore(mapper, logs, new RowMapperInvoker(sqlSessions), json, properties,
                clock, independent, codec, events);
        recovery = new AuditRecoveryService(mapper, properties, clock, independent, codec, events, delivery);
    }

    /**
     * outbox 队列记录快照；payload 仅在按条读取时携带。
     */
    public record Delivery(long id, String eventId, String operationId, String status, long rowVersion,
                           long payloadBytes, String payloadHash, String payload,
                           int attempts, int failureCount, int manualRetryCount) {
    }

    /**
     * 投递租约：主键加一次性令牌，用于并发领取后的独占校验。
     */
    public record Lease(long id, String token) {
    }

    /**
     * 将 UTC 瞬时时间截断到毫秒并转为 {@link LocalDateTime}，供持久化列绑定使用。
     *
     * @param value 瞬时时间，{@code null} 原样返回
     * @return 毫秒精度的 UTC 本地时间，入参为 {@code null} 时返回 {@code null}
     */
    public static LocalDateTime time(Instant value) {
        return value == null ? null : LocalDateTime.ofInstant(value.truncatedTo(ChronoUnit.MILLIS), ZoneOffset.UTC);
    }

    /**
     * @return 统一时钟的当前时间，截断到毫秒
     */
    public Instant now() {
        return now(clock);
    }

    static Instant now(Clock clock) {
        return clock.instant().truncatedTo(ChronoUnit.MILLIS);
    }

    static void requireTransaction() {
        if (!TransactionSynchronizationManager.isActualTransactionActive()
                || TransactionSynchronizationManager.isCurrentTransactionReadOnly()) {
            throw new IllegalStateException("审计写入必须处于可写业务事务中");
        }
    }

    /**
     * 在当前可写业务事务内将成功事件加入 outbox，状态为 PENDING 并立即可投递。
     *
     * @param event 已冻结的审计事件
     * @return outbox 记录主键
     * @throws IllegalStateException 当前不处于可写业务事务时抛出
     */
    public long enqueue(AuditEvent event) {
        return events.enqueue(event);
    }

    /**
     * 在独立新事务（REQUIRES_NEW）中持久化外部操作意图； 该提交必须先于任何非事务性业务副作用完成。
     *
     * @param event 意图事件
     * @return outbox 记录主键
     */
    public long prepare(AuditEvent event) {
        return events.prepare(event);
    }

    /**
     * 在当前业务事务内持久化意图：事务回滚则意图随之消失， 外部步骤仅在本事务提交后才会启动。
     *
     * @param event 意图事件
     * @return outbox 记录主键
     */
    public long prepareInTransaction(AuditEvent event) {
        return events.prepareInTransaction(event);
    }

    /**
     * 在独立新事务中记录已完成事务后的失败尝试，仅限 ATTEMPT 阶段事件。
     *
     * @param event 失败尝试事件，phase 必须为 ATTEMPT
     * @throws IllegalArgumentException 事件阶段不是 ATTEMPT 时抛出
     */
    public void recordAttempt(AuditEvent event) {
        events.recordAttempt(event);
    }

    /**
     * 在独立新事务中用已知结果改写 PREPARED 意图并发布为待投递事件。
     *
     * <p>若超时恢复已先行发布 UNKNOWN 结果（更新 0 行），不得改写既成历史，
     * 改为追加一条携带新 eventId 的结果事件。
     *
     * @param id          outbox 中意图记录的主键
     * @param knownResult 已确认的结果事件，eventId/operationId 须与意图一致
     * @throws AuditPayloadException 意图与结果事件标识不一致时抛出
     */
    public void completePrepared(long id, AuditEvent knownResult) {
        events.completePrepared(id, knownResult);
    }

    /**
     * 按主键读取队列记录（含 payload）。
     *
     * @param id outbox 记录主键
     * @return 队列记录快照
     * @throws EmptyResultDataAccessException 记录不存在时抛出
     */
    public Delivery find(long id) {
        return events.find(id);
    }

    static <T> T requireRow(T row) {
        if (row == null) {
            throw new EmptyResultDataAccessException(1);
        }
        return row;
    }

    /**
     * 查询到期待投递记录的有界元数据；大载荷仅在单条领取成功后才加载。
     *
     * @return 待投递候选列表（不含 payload）
     */
    public List<Delivery> due() {
        return delivery.due();
    }

    /**
     * 基于 rowVersion 乐观并发控制领取一条到期记录，成功后进入 PROCESSING 并持有租约。
     *
     * @param candidate 到期候选记录（不含 payload）
     * @return 领取成功的租约；他人已领取或状态已变化时返回 {@code null}
     */
    public Lease claim(Delivery candidate) {
        return delivery.claim(candidate);
    }

    /**
     * 在独立新事务中投递一条已领取记录：栅栏校验租约、解码并校验载荷、幂等写入
     * 历史摘要与对象明细，最后标记 DONE。
     *
     * @param lease 领取成功的投递租约
     * @throws IllegalStateException 租约已失效时抛出
     * @throws AuditPayloadException 载荷校验失败或与已入历史的哈希不一致时抛出
     */
    public void consume(Lease lease) {
        delivery.consume(lease);
    }

    /**
     * 记录一次投递失败：累加失败次数，永久失败或达到上限时置为 DEAD，
     * 否则置为 RETRY 并按失败次数退避延后下次投递。
     *
     * @param lease     投递租约
     * @param errorCode 稳定的失败分类码
     * @param permanent 是否为永久失败（如载荷无效），true 时直接置为 DEAD
     */
    public void failed(Lease lease, String errorCode, boolean permanent) {
        delivery.failed(lease, errorCode, permanent);
    }

    /**
     * 恢复过期租约：将锁定期已过的 PROCESSING 记录按 LEASE_EXPIRED 失败处理，重新进入重试。
     */
    public void recoverExpired() {
        recovery.recoverExpired();
    }

    /**
     * 恢复超时准备事件：将超过准备期限仍为 PREPARED 的记录发布为 UNKNOWN 结果进入投递；
     * 载荷校验失败的记录直接置为 DEAD。
     */
    public void recoverPrepared() {
        recovery.recoverPrepared();
    }

    /**
     * 在当前可写业务事务内人工重试一条 RETRY/DEAD 记录：按乐观版本号重置状态并清零本轮失败次数。
     *
     * @param id      outbox 记录主键
     * @param version 调用方持有的行版本号
     * @param actorId 发起重试的操作者标识，不可为 {@code null}
     * @return 重试成功返回 true；版本过期或状态不允许重试时返回 false
     */
    public boolean retry(long id, long version, String actorId) {
        return recovery.retry(id, version, actorId);
    }

    static long requireGeneratedId(int changed, Long id) {
        if (changed != 1 || id == null) {
            throw new IllegalStateException("审计事实未能持久化");
        }
        return id;
    }
}
