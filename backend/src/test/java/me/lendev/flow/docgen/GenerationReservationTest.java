package me.lendev.flow.docgen;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.time.Clock;
import java.util.Locale;

import me.lendev.flow.docgen.entity.DocGenTemplate;
import me.lendev.flow.docgen.entity.DocGenVersion;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

/**
 * 验证幂等空间及输入上限，预约时必须再次确认模板版本仍然生效。
 */
class GenerationReservationTest {
    private static final JsonMapper JSON = new JsonMapper();
    private final DocGenerationRepository repository = mock(DocGenerationRepository.class);
    private final DocGenerationTemplates templates = mock(DocGenerationTemplates.class);
    private final GenerationReservation reservation = new GenerationReservation(repository, templates,
            mock(DocGenerationAudit.class), JSON, Clock.systemUTC(), mock(TransactionTemplate.class));

    @Test
    void keyHasCanonicalUuidForm() {
        String key = "A0000000-1111-4444-8888-000000000001";
        assertEquals(key.toLowerCase(Locale.ROOT), reservation.normalizeKey(key));
        for (var invalid : new String[]{null, " ", "1-2-3-4-5", key + " "}) {
            var error = assertThrows(DocGenerationFailure.class, () -> reservation.normalizeKey(invalid));
            assertEquals("INVALID_INPUT", error.code());
        }
    }

    @Test
    void canonicalHashIgnoresObjectOrderButPreservesVersionAndArrayOrder() {
        var first = JSON.readTree("""
                {"b":[1,{"value":2,"id":3}],"a":null}
                """);
        var same = JSON.readTree("""
                {"a":null,"b":[1,{"id":3,"value":2}]}
                """);
        var reordered = JSON.readTree("""
                {"a":null,"b":[{"id":3,"value":2},1]}
                """);
        var hash = reservation.hash(1, first);
        assertEquals(hash, reservation.hash(1, same));
        assertNotEquals(hash, reservation.hash(2, first));
        assertNotEquals(hash, reservation.hash(1, reordered));
        var array = JSON.createArrayNode();
        assertThrows(DocGenerationFailure.class, () -> reservation.hash(1, null));
        assertThrows(DocGenerationFailure.class, () -> reservation.hash(1, array));
    }

    @Test
    void serializedByteLimitIsInclusiveAndCountsMultibyteCharacters() {
        var input = JSON.createObjectNode().put("x", "文");
        var padding = "x".repeat(4 * 1024 * 1024 - JSON.writeValueAsBytes(input).length);
        input.put("x", "文" + padding);
        assertEquals(64, reservation.hash(1, input).length());
        input.put("x", "文" + padding + "x");
        var failure = assertThrows(DocGenerationFailure.class, () -> reservation.hash(1, input));
        assertEquals(HttpStatus.CONTENT_TOO_LARGE, failure.status());
        assertEquals("FILE_TOO_LARGE", failure.code());
    }

    @Test
    void acceptsThirtyTwoLevelsAndRejectsTheNextChild() {
        var root = JSON.createObjectNode();
        var current = root;
        for (int i = 0; i < 32; i++) current = current.putObject("next");
        assertEquals(64, reservation.hash(1, root).length());
        current.put("value", 1);
        var failure = assertThrows(DocGenerationFailure.class, () -> reservation.hash(1, root));
        assertEquals("INVALID_INPUT", failure.code());
    }

    @Test
    void missingUnpublishedDisabledAndReplacedVersionsCannotBeReserved() {
        var version = new DocGenVersion();
        version.setTemplateId(2L);
        version.setStatus("DRAFT");
        when(repository.version(1L, false)).thenReturn(null, version);
        for (int i = 0; i < 2; i++) {
            var missing = assertThrows(DocGenerationFailure.class, () -> reservation.currentVersion(1, true));
            assertEquals("TEMPLATE_NOT_FOUND", missing.code());
        }
        verifyNoInteractions(templates);
        version.setStatus("PUBLISHED");
        var template = new DocGenTemplate();
        template.setCurrentVersionId(3L);
        when(templates.require(2L, true)).thenReturn(template);
        for (Boolean enabled : new Boolean[]{null, false, true}) {
            template.setEnabled(enabled);
            var conflict = assertThrows(DocGenerationFailure.class, () -> reservation.currentVersion(1, true));
            assertEquals("TEMPLATE_VERSION_CHANGED", conflict.code());
        }
        template.setCurrentVersionId(1L);
        assertSame(version, reservation.currentVersion(1, true));
    }

    @Test
    void quotaIsReleasedEvenWhenTheOuterJobFails() {
        assertThrows(IllegalArgumentException.class, () -> new DocGenerationQuota(0));
        var quota = new DocGenerationQuota(1);
        var failure = assertThrows(DocGenerationFailure.class, () -> quota.run(() -> quota.run(() -> "busy")));
        assertEquals("GENERATION_BUSY", failure.code());
        assertEquals(HttpStatus.TOO_MANY_REQUESTS, failure.status());
        assertEquals("next", quota.run(() -> "next"));
    }
}
