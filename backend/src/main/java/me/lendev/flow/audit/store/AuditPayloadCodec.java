package me.lendev.flow.audit.store;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.*;
import java.util.*;

import lombok.RequiredArgsConstructor;
import me.lendev.flow.audit.AuditProperties;
import me.lendev.flow.audit.model.*;
import me.lendev.flow.audit.store.AuditStore.Delivery;
import me.lendev.flow.audit.store.mapper.AuditStoreMapper.Payload;
import tools.jackson.databind.ObjectMapper;

/**
 * 审计载荷的 JSON 格式、UTF-8 字节数、摘要与事件结构校验。
 */
@RequiredArgsConstructor
class AuditPayloadCodec {
    private final ObjectMapper json;
    private final AuditProperties properties;

    Payload encode(AuditEvent event) {
        validate(event);
        String payload = json.writeValueAsString(event);
        byte[] bytes = payload.getBytes(StandardCharsets.UTF_8);
        if (bytes.length > properties.getMaxPayloadBytes()) {
            throw new IllegalArgumentException("审计事件过大，请分批操作");
        }
        return new Payload(payload, bytes.length, hash(bytes));
    }

    AuditEvent decode(Delivery delivery) {
        try {
            byte[] bytes = delivery.payload().getBytes(StandardCharsets.UTF_8);
            if (bytes.length != delivery.payloadBytes() || !hash(bytes).equals(delivery.payloadHash())) {
                throw new AuditPayloadException();
            }
            AuditEvent event = json.readValue(delivery.payload(), AuditEvent.class);
            validate(event);
            if (!event.eventId().equals(delivery.eventId()) || !event.operationId().equals(delivery.operationId())) {
                throw new AuditPayloadException();
            }
            return event;
        } catch (RuntimeException exception) {
            throw new AuditPayloadException();
        }
    }

    private void validate(AuditEvent event) {
        try {
            if (event.schemaVersion() != 1 || !UUID.fromString(event.eventId()).toString().equals(event.eventId())
                    || !UUID.fromString(event.operationId()).toString().equals(event.operationId())
                    || event.startedAt() == null || event.occurredAt() == null || event.actor() == null
                    || event.actor().name() == null || event.moduleCode() == null || event.operationCode() == null
                    || event.action() == null || event.summary() == null || event.sourceType() == null
                    || !Set.of("SUCCESS", "FAILURE", "PARTIAL", "NO_CHANGE", "UNKNOWN").contains(event.result())
                    || !Set.of("RESULT", "DATABASE_COMMIT", "EXTERNAL_RESULT", "ATTEMPT").contains(event.phase())
                    || event.durationMs() != null && event.durationMs() < 0) {
                throw new AuditPayloadException();
            }
            Set<String> objects = new HashSet<>();
            for (AuditChange change : event.objects()) {
                AuditObject object = change.object();
                if (!objects.add(object.objectType() + ":" + object.objectId()) || change.snapshotVersion() != 1
                        || !Set.of("CHANGE", "REFERENCE").contains(change.entryType())) {
                    throw new AuditPayloadException();
                }
                if ("REFERENCE".equals(change.entryType()) && (change.beforeData() != null || change.afterData() != null
                        || !change.changes().isEmpty() || !"NONE".equals(change.snapshotScope()))) {
                    throw new AuditPayloadException();
                }
            }
        } catch (NullPointerException | IllegalArgumentException exception) {
            throw new AuditPayloadException();
        }
    }

    private static String hash(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (java.security.NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256不可用");
        }
    }
}
