package me.lendev.flow.audit.store;

import static me.lendev.flow.audit.store.AuditStore.*;

import java.time.*;
import java.util.*;

import com.mybatisflex.core.row.RowMapperInvoker;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import me.lendev.flow.audit.AuditProperties;
import me.lendev.flow.audit.model.*;
import me.lendev.flow.audit.persistence.OperationChange;
import me.lendev.flow.audit.persistence.OperationLog;
import me.lendev.flow.audit.query.mapper.AuditQueryMapper;
import me.lendev.flow.audit.store.mapper.AuditStoreMapper;
import me.lendev.flow.audit.store.mapper.OperationChangeMapper;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.ObjectMapper;

/**
 * 领取并投递到期消息，历史摘要、对象明细和完成标记在同一独立事务提交。
 */
@RequiredArgsConstructor
@Slf4j
class AuditDeliveryStore {
    private final AuditStoreMapper mapper;
    private final AuditQueryMapper logs;
    private final RowMapperInvoker batch;
    private final ObjectMapper json;
    private final AuditProperties properties;
    private final Clock clock;
    private final TransactionTemplate independent;
    private final AuditPayloadCodec codec;
    private final AuditEventWriter events;

    private final String workerId = UUID.randomUUID().toString();

    /**
     * 查询到期待投递记录的有界元数据；大载荷仅在单条领取成功后才加载。
     *
     * @return 待投递候选列表（不含 payload）
     */
    List<Delivery> due() {
        return mapper.due(time(now(clock)), properties.getBatchSize());
    }

    /**
     * 基于 rowVersion 乐观并发控制领取一条到期记录，成功后进入 PROCESSING 并持有租约。
     *
     * @param candidate 到期候选记录（不含 payload）
     * @return 领取成功的租约；他人已领取或状态已变化时返回 {@code null}
     */
    Lease claim(Delivery candidate) {
        // 基于 rowVersion 的乐观并发控制：他人已领取或状态已变化时更新 0 行，返回 null 表示领取失败。
        String token = UUID.randomUUID().toString();
        int changed = mapper.claim(candidate, workerId, token, time(now(clock).plusSeconds(properties.getLeaseSeconds())),
                time(now(clock)), time(now(clock)));
        return changed == 1 ? new Lease(candidate.id(), token) : null;
    }

    /**
     * 在独立新事务中投递一条已领取记录：栅栏校验租约、解码并校验载荷、幂等写入
     * 历史摘要与对象明细，最后标记 DONE。
     *
     * @param lease 领取成功的投递租约
     * @throws IllegalStateException 租约已失效时抛出
     * @throws AuditPayloadException 载荷校验失败或与已入历史的哈希不一致时抛出
     */
    void consume(Lease lease) {
        independent.executeWithoutResult(status -> {
            // 任何终态历史写入之前，先对有效租约做栅栏校验（fence token）并推进版本号。
            int fenced = mapper.fenceLease(lease, time(now(clock)));
            if (fenced != 1) {
                throw new IllegalStateException("审计投递租约已失效");
            }
            Delivery delivery = events.find(lease.id());
            AuditEvent event = codec.decode(delivery);
            String existingHash = logs.loggedPayloadHash(event.eventId());
            if (existingHash != null) {
                // 幂等保护：同一 eventId 已入历史表时，仅当载荷哈希一致才允许跳过重复写入。
                if (!delivery.payloadHash().equals(existingHash)) {
                    throw new AuditPayloadException();
                }
            } else {
                long logId = insertSummary(event, delivery);
                insertChanges(logId, event);
            }
            int done = mapper.markDone(lease, time(now(clock)), time(now(clock)));
            if (done != 1) {
                throw new IllegalStateException("审计投递租约已失效");
            }
        });
    }

    /**
     * 记录一次投递失败：累加失败次数，永久失败或达到上限时置为 DEAD，
     * 否则置为 RETRY 并按失败次数退避延后下次投递。
     *
     * @param lease     投递租约
     * @param errorCode 稳定的失败分类码
     * @param permanent 是否为永久失败（如载荷无效），true 时直接置为 DEAD
     */
    void failed(Lease lease, String errorCode, boolean permanent) {
        int failures = requireRow(mapper.findFailureCount(lease.id())) + 1;
        boolean dead = permanent || failures >= properties.getMaxFailures();
        int changed = mapper.markFailed(lease, dead ? "DEAD" : "RETRY", dead ? null : time(now(clock).plusSeconds(backoff(failures))),
                time(now(clock)), errorCode);
        if (changed == 0) {
            log.info("审计投递租约已失效，跳过失败回写，outboxId={}", lease.id());
        } else {
            log.info("审计失败回写，outboxId={} status={} failureCount={}", lease.id(), dead ? "DEAD" : "RETRY", failures);
        }
    }

    private long backoff(int failures) {
        return switch (failures) {
            case 1 -> 5;
            case 2 -> 30;
            case 3 -> 120;
            case 4 -> 600;
            case 5 -> 1800;
            default -> 3600;
        };
    }

    private long insertSummary(AuditEvent event, Delivery delivery) {
        var row = new OperationLog();
        row.setEventId(event.eventId());
        row.setOperationId(event.operationId());
        row.setRequestId(event.requestId());
        row.setTraceId(event.traceId());
        row.setBatchId(event.batchId());
        row.setSchemaVersion(event.schemaVersion());
        row.setPhase(event.phase());
        row.setStartedAt(time(event.startedAt()));
        row.setOccurredAt(time(event.occurredAt()));
        row.setIndexedAt(time(now(clock)));
        row.setDurationMs(event.durationMs());
        var actor = event.actor();
        row.setActorType(actor.type());
        row.setActorId(actor.id());
        row.setActorAccount(actor.account());
        row.setActorName(actor.name());
        row.setActorRoleCode(actor.roleCode());
        row.setActorRoleName(actor.roleName());
        row.setClaimedAccount(event.claimedAccount());
        row.setModuleCode(event.moduleCode());
        row.setOperationCode(event.operationCode());
        row.setAction(event.action());
        row.setSummary(event.summary());
        row.setObjectCount(event.objects().size());
        row.setChangedObjectCount(event.changedObjectCount());
        row.setFieldChangeCount(event.fieldChangeCount());
        row.setResult(event.result());
        row.setHttpStatus(event.httpStatus());
        row.setBusinessCode(event.businessCode());
        row.setErrorCode(event.errorCode());
        row.setErrorMessage(event.errorMessage());
        row.setSourceIp(event.sourceIp());
        row.setRequestMethod(event.requestMethod());
        row.setRequestPath(event.requestPath());
        row.setSourceType(event.sourceType());
        row.setPayloadHash(delivery.payloadHash());
        row.setPayloadBytes(delivery.payloadBytes());
        return requireGeneratedId(logs.insert(row), row.getId());
    }

    private void insertChanges(long logId, AuditEvent event) {
        if (event.objects().isEmpty()) {
            return;
        }
        var occurredAt = time(event.occurredAt());
        List<OperationChange> rows = new ArrayList<>(event.objects().size());
        for (var change : event.objects()) {
            var row = new OperationChange();
            row.setLogId(logId);
            row.setObjectNo(rows.size());
            row.setEntryType(change.entryType());
            var object = change.object();
            row.setObjectType(object.objectType());
            row.setObjectId(object.objectId());
            row.setObjectCode(object.objectCode());
            row.setObjectName(object.objectName());
            row.setParentType(object.parentType());
            row.setParentId(object.parentId());
            row.setOccurredAt(occurredAt);
            row.setSnapshotVersion(change.snapshotVersion());
            row.setSnapshotScope(change.snapshotScope());
            row.setBeforeData(change.beforeData() == null ? null : json.writeValueAsString(change.beforeData()));
            row.setAfterData(change.afterData() == null ? null : json.writeValueAsString(change.afterData()));
            row.setChanges(json.writeValueAsString(change.changes()));
            row.setFieldChangeCount(change.changes().size());
            rows.add(row);
        }
        // 使用当前数据源的会话工厂，确保批量明细和投递状态在同一事务中提交。
        batch.executeBatch(rows, rows.size(), OperationChangeMapper.class, OperationChangeMapper::insert);
    }
}
