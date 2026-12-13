package me.lendev.flow.audit.store;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.stream.Stream;

import me.lendev.flow.audit.AuditProperties;
import me.lendev.flow.audit.model.AuditActor;
import me.lendev.flow.audit.model.AuditChange;
import me.lendev.flow.audit.model.AuditEvent;
import me.lendev.flow.audit.model.AuditObject;
import me.lendev.flow.audit.store.AuditStore.Delivery;
import me.lendev.flow.audit.store.mapper.AuditStoreMapper.Payload;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import tools.jackson.databind.json.JsonMapper;

/**
 * 核对审计事件的持久化边界，特别是队列身份与业务对象引用。
 */
class AuditPayloadCodecTest {
    private static final JsonMapper JSON = new JsonMapper();
    private static final AuditObject USER = new AuditObject("USER", "7", null, "操作员", null, null);
    private static final AuditChange REF = new AuditChange(USER, "REFERENCE", 1, "NONE", null, null, List.of());
    private static final AuditEvent EVENT = AuditEvent.builder()
            .eventId("a0000000-1111-4444-8888-000000000001").operationId("b0000000-1111-4444-8888-000000000002")
            .schemaVersion(1).phase("DATABASE_COMMIT").startedAt(Instant.EPOCH).occurredAt(Instant.EPOCH)
            .durationMs(0L).actor(AuditActor.system("后台任务")).moduleCode("pms").operationCode("user.update")
            .action("UPDATE").summary("更新用户").result("SUCCESS").sourceType("SYSTEM").objects(List.of(REF)).build();
    private final AuditProperties limits = new AuditProperties();
    private final AuditPayloadCodec codec = new AuditPayloadCodec(JSON, limits);

    private static Delivery delivery(Payload payload, String eventId, String operationId) {
        return new Delivery(1, eventId, operationId, "PENDING", 0, payload.bytes(), payload.hash(), payload.text(),
                0, 0, 0);
    }

    @Test
    void encodedLimitCountsUtf8BytesAndDeliveryMustMatchBothIds() {
        var payload = codec.encode(EVENT);
        int bytes = payload.text().getBytes(StandardCharsets.UTF_8).length;
        assertEquals(bytes, payload.bytes());
        assertTrue(bytes > payload.text().length());
        limits.setMaxPayloadBytes(bytes);
        assertEquals(payload, codec.encode(EVENT));
        assertEquals(EVENT, codec.decode(delivery(payload, EVENT.eventId(), EVENT.operationId())));
        var wrongEvent = delivery(payload, EVENT.operationId(), EVENT.operationId());
        var wrongOperation = delivery(payload, EVENT.eventId(), EVENT.eventId());
        assertThrows(AuditPayloadException.class, () -> codec.decode(wrongEvent));
        assertThrows(AuditPayloadException.class, () -> codec.decode(wrongOperation));
        limits.setMaxPayloadBytes(bytes - 1);
        assertThrows(IllegalArgumentException.class, () -> codec.encode(EVENT));
    }

    static Stream<AuditEvent> malformedEvents() {
        return Stream.of(EVENT.toBuilder().schemaVersion(2), EVENT.toBuilder().eventId("A0000000-1111-4444-8888-000000000001"),
                EVENT.toBuilder().operationId("B0000000-1111-4444-8888-000000000002"),
                EVENT.toBuilder().startedAt(null), EVENT.toBuilder().occurredAt(null),
                EVENT.toBuilder().actor(null), EVENT.toBuilder().actor(AuditActor.system(null)),
                EVENT.toBuilder().moduleCode(null), EVENT.toBuilder().operationCode(null),
                EVENT.toBuilder().action(null), EVENT.toBuilder().summary(null), EVENT.toBuilder().sourceType(null),
                EVENT.toBuilder().result("PENDING"), EVENT.toBuilder().phase("STARTED"), EVENT.toBuilder().durationMs(-1L),
                EVENT.toBuilder().objects(List.of(REF, REF))).map(AuditEvent.AuditEventBuilder::build);
    }

    @ParameterizedTest(name = "拒绝不完整或不一致的事件 {index}")
    @MethodSource("malformedEvents")
    void refusesInvalidEvent(AuditEvent event) {
        assertThrows(AuditPayloadException.class, () -> codec.encode(event));
    }

    static Stream<AuditChange> malformedReferences() {
        var snapshot = JSON.createObjectNode().put("name", "示例");
        var change = new AuditChange.FieldChange("name", "名称", "UPDATE", null, null);
        return Stream.of(
                new AuditChange(USER, "REFERENCE", 2, "NONE", null, null, List.of()),
                new AuditChange(USER, "OTHER", 1, "NONE", null, null, List.of()),
                new AuditChange(USER, "REFERENCE", 1, "NONE", snapshot, null, List.of()),
                new AuditChange(USER, "REFERENCE", 1, "NONE", null, snapshot, List.of()),
                new AuditChange(USER, "REFERENCE", 1, "NONE", null, null, List.of(change)),
                new AuditChange(USER, "REFERENCE", 1, "FULL", null, null, List.of()));
    }

    @ParameterizedTest(name = "拒绝非法引用 {index}")
    @MethodSource("malformedReferences")
    void referenceCannotCarryChangeData(AuditChange reference) {
        var event = EVENT.toBuilder().objects(List.of(reference)).build();
        assertThrows(AuditPayloadException.class, () -> codec.encode(event));
    }
}
