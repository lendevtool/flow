package me.lendev.flow.audit.store;

import static me.lendev.flow.audit.store.AuditStore.*;

import java.time.*;
import java.util.*;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import me.lendev.flow.audit.AuditProperties;
import me.lendev.flow.audit.model.*;
import me.lendev.flow.audit.persistence.AuditOutbox;
import me.lendev.flow.audit.store.mapper.AuditStoreMapper.Payload;
import me.lendev.flow.audit.store.mapper.AuditStoreMapper;
import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 在调用方指定的事务边界内记录审计事件、准备意图及最终结果。
 */
@RequiredArgsConstructor
@Slf4j
class AuditEventWriter {
    private final AuditStoreMapper mapper;
    private final AuditProperties properties;
    private final Clock clock;
    private final TransactionTemplate independent;
    private final AuditPayloadCodec codec;

    /**
     * 在当前可写业务事务内将成功事件加入 outbox，状态为 PENDING 并立即可投递。
     *
     * @param event 已冻结的审计事件
     * @return outbox 记录主键
     * @throws IllegalStateException 当前不处于可写业务事务时抛出
     */
    long enqueue(AuditEvent event) {
        requireTransaction();
        return insertEvent(event, false);
    }

    /**
     * 在独立新事务（REQUIRES_NEW）中持久化外部操作意图； 该提交必须先于任何非事务性业务副作用完成。
     *
     * @param event 意图事件
     * @return outbox 记录主键
     */
    long prepare(AuditEvent event) {
        return independent.execute(status -> insertEvent(event, true));
    }

    /**
     * 在当前业务事务内持久化意图：事务回滚则意图随之消失， 外部步骤仅在本事务提交后才会启动。
     *
     * @param event 意图事件
     * @return outbox 记录主键
     */
    long prepareInTransaction(AuditEvent event) {
        requireTransaction();
        return insertEvent(event, true);
    }

    /**
     * 在独立新事务中记录已完成事务后的失败尝试，仅限 ATTEMPT 阶段事件。
     *
     * @param event 失败尝试事件，phase 必须为 ATTEMPT
     * @throws IllegalArgumentException 事件阶段不是 ATTEMPT 时抛出
     */
    void recordAttempt(AuditEvent event) {
        if (!"ATTEMPT".equals(event.phase())) {
            throw new IllegalArgumentException("仅供已完成事务后的失败尝试记录");
        }
        independent.executeWithoutResult(status -> insertEvent(event, false));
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
    void completePrepared(long id, AuditEvent knownResult) {
        independent.executeWithoutResult(status -> {
            Payload payload = codec.encode(knownResult);
            int changed = mapper.completePrepared(id, knownResult, payload, time(knownResult.occurredAt()), time(now(clock)), time(now(clock)));
            if (changed == 0) {
                // 超时恢复可能已先行发布 UNKNOWN 结果，不得改写既成历史；此时改为追加一条新事件。
                Delivery original = find(id);
                if (!original.eventId().equals(knownResult.eventId()) || !original.operationId().equals(knownResult.operationId())) {
                    throw new AuditPayloadException();
                }
                log.info("准备事件已被恢复流程发布，追加结果事件，事件队列ID={} 原eventId={}", id, original.eventId());
                insertEvent(knownResult.toBuilder().eventId(UUID.randomUUID().toString()).build(), false);
            }
        });
    }

    /**
     * 按主键读取队列记录（含 payload）。
     *
     * @param id outbox 记录主键
     * @return 队列记录快照
     * @throws EmptyResultDataAccessException 记录不存在时抛出
     */
    Delivery find(long id) {
        return requireRow(mapper.find(id));
    }

    private long insertEvent(AuditEvent event, boolean prepared) {
        Payload payload = codec.encode(event);
        Instant now = now(clock);
        var row = new AuditOutbox();
        row.setEventId(event.eventId());
        row.setOperationId(event.operationId());
        row.setRequestId(event.requestId());
        row.setTraceId(event.traceId());
        row.setBatchId(event.batchId());
        row.setSchemaVersion(event.schemaVersion());
        row.setOccurredAt(time(event.occurredAt()));
        row.setModuleCode(event.moduleCode());
        row.setOperationCode(event.operationCode());
        row.setPhase(event.phase());
        row.setResult(event.result());
        row.setPayload(payload.text());
        row.setPayloadBytes(payload.bytes());
        row.setPayloadHash(payload.hash());
        row.setStatus(prepared ? "PREPARED" : "PENDING");
        row.setNextRetryAt(prepared ? null : time(now));
        row.setPrepareDeadlineAt(prepared ? time(now.plusSeconds(properties.getPrepareTimeoutSeconds())) : null);
        row.setCreatedAt(time(now));
        row.setUpdatedAt(time(now));
        return requireGeneratedId(mapper.insertSelective(row), row.getId());
    }
}
