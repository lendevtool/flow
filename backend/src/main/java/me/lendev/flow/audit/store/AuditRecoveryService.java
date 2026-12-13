package me.lendev.flow.audit.store;

import static me.lendev.flow.audit.store.AuditStore.*;

import java.time.*;
import java.util.*;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import me.lendev.flow.audit.AuditProperties;
import me.lendev.flow.audit.model.*;
import me.lendev.flow.audit.store.mapper.AuditStoreMapper;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 恢复过期租约和未确认的外部意图，校验人工重试所需的版本号。
 */
@RequiredArgsConstructor
@Slf4j
class AuditRecoveryService {
    private final AuditStoreMapper mapper;
    private final AuditProperties properties;
    private final Clock clock;
    private final TransactionTemplate independent;
    private final AuditPayloadCodec codec;
    private final AuditEventWriter events;
    private final AuditDeliveryStore delivery;

    /**
     * 恢复过期租约：将锁定期已过的 PROCESSING 记录按 LEASE_EXPIRED 失败处理，重新进入重试。
     */
    void recoverExpired() {
        List<Lease> expired = mapper.expiredLeases(time(now(clock)), properties.getBatchSize());
        expired.forEach(lease -> delivery.failed(lease, "LEASE_EXPIRED", false));
        if (!expired.isEmpty()) {
            log.info("已扫描过期投递租约，数量={}", expired.size());
        }
    }

    /**
     * 恢复超时准备事件：将超过准备期限仍为 PREPARED 的记录发布为 UNKNOWN 结果进入投递；
     * 载荷校验失败的记录直接置为 DEAD。
     */
    void recoverPrepared() {
        List<Delivery> expired = mapper.expiredPrepared(time(now(clock)), properties.getBatchSize());
        for (Delivery candidate : expired) {
            try {
                independent.executeWithoutResult(status -> {
                    Delivery current = events.find(candidate.id());
                    if (!"PREPARED".equals(current.status()) || current.rowVersion() != candidate.rowVersion()) {
                        return;
                    }
                    AuditEvent unknown = codec.decode(current).toBuilder().result("UNKNOWN").durationMs(null)
                            .occurredAt(now(clock)).errorCode("OUTCOME_UNKNOWN").errorMessage("外部操作结果未能确认").build();
                    int changed = mapper.recoverPrepared(current, codec.encode(unknown), time(now(clock)), time(now(clock)), time(now(clock)), time(now(clock)));
                    if (changed == 1) {
                        log.warn("外部审计意图超时，已将 UNKNOWN 结果加入投递，请按操作 ID 核对外部系统是否已经执行，outboxId={} eventId={} operationId={} errorCode=OUTCOME_UNKNOWN",
                                current.id(), current.eventId(), current.operationId());
                    }
                });
            } catch (AuditPayloadException exception) {
                int changed = mapper.invalidatePrepared(candidate, time(now(clock)));
                if (changed == 1) {
                    log.warn("准备事件载荷校验失败且已标记 DEAD，请检查审计存储完整性和事件格式，outboxId={} eventId={} operationId={} payloadBytes={} errorType={}",
                            candidate.id(), candidate.eventId(), candidate.operationId(), candidate.payloadBytes(),
                            exception.getClass().getSimpleName());
                }
            }
        }
    }

    /**
     * 在当前可写业务事务内人工重试一条 RETRY/DEAD 记录：按乐观版本号重置状态并清零本轮失败次数。
     *
     * @param id      outbox 记录主键
     * @param version 调用方持有的行版本号
     * @param actorId 发起重试的操作者标识，不可为 {@code null}
     * @return 重试成功返回 true；版本过期或状态不允许重试时返回 false
     */
    boolean retry(long id, long version, String actorId) {
        requireTransaction();
        return mapper.retry(id, version, Objects.requireNonNull(actorId), time(now(clock)), time(now(clock)), time(now(clock))) == 1;
    }
}
