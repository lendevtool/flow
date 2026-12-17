package me.lendev.flow.docgen;

import static me.lendev.flow.audit.AuditOperation.DOCGEN_FINISH;
import static me.lendev.flow.docgen.DocGenerationModels.*;
import static me.lendev.flow.docgen.DocGenerationSupport.*;
import static me.lendev.flow.document.DocumentGenerationFiles.Target.GENERATION;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;

import me.lendev.flow.docgen.entity.DocGenRecord;
import me.lendev.flow.docgen.entity.DocGenTemplate;
import me.lendev.flow.docgen.entity.DocGenVersion;
import me.lendev.flow.docgen.render.DocxRenderer;
import me.lendev.flow.document.DocumentCenter;
import me.lendev.flow.document.DocumentGenerationFiles;
import me.lendev.flow.document.SftpDocumentStorageProperties;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.util.unit.DataSize;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 从生成服务入口复现并发预约、提交和文件采纳的不同结果，锁后行与原预约对象相互独立。
 */
class DocumentGenerationServiceTest {
    private static final JsonMapper JSON = new JsonMapper();
    private static final JsonNode INPUT = JSON.createObjectNode().put("name", "示例");
    private static final String KEY = "a0000000-1111-4444-8888-000000000001";
    private static final Actor USER = Actor.user(7);
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-13T00:00:00Z"), ZoneOffset.UTC);
    private static final Duration RETENTION = Duration.ofDays(30);
    private static final Duration TIMEOUT = Duration.ofMinutes(5);
    private static final DocumentCenter.Version UPLOADED = new DocumentCenter.Version(61, 51, "1", "示例.docx",
            "示例.docx", DOCX_TYPE, 2L, CLOCK.instant());

    private final DocGenerationRepository repository = mock(DocGenerationRepository.class);
    private final DocGenerationTemplates templates = mock(DocGenerationTemplates.class);
    private final DocumentGenerationFiles files = mock(DocumentGenerationFiles.class);
    private final DocGenerationTemplateGraph graph = mock(DocGenerationTemplateGraph.class);
    private final DocGenerationAudit audit = mock(DocGenerationAudit.class);
    private final PlatformTransactionManager manager = mock(PlatformTransactionManager.class);
    private final DocGenerationCompletion completion = new DocGenerationCompletion(repository, files, audit);
    private final DocumentGenerationService service = service(RETENTION, TIMEOUT);

    private DocumentGenerationService service(Duration retention, Duration timeout) {
        return new DocumentGenerationService(repository, templates, files, mock(SftpDocumentStorageProperties.class),
                graph, JSON, audit, CLOCK, manager, new DocGenerationQuota(1),
                mock(DocGenerationMaintenanceService.class), completion, retention, timeout, DataSize.ofBytes(2));
    }

    private DocGenVersion published() {
        var version = new DocGenVersion();
        version.setId(2L);
        version.setTemplateId(1L);
        version.setVersionNo(1);
        version.setStatus(PUBLISHED);
        var template = new DocGenTemplate();
        template.setId(1L);
        template.setName("示例");
        template.setEnabled(true);
        template.setCurrentVersionId(2L);
        when(repository.version(2L, false)).thenReturn(version);
        when(templates.require(eq(1L), anyBoolean())).thenReturn(template);
        when(manager.getTransaction(any())).thenAnswer(call -> new SimpleTransactionStatus());
        return version;
    }

    private static DocGenRecord generationRecord(String status) {
        var row = new DocGenRecord();
        row.setId(41L);
        row.setTemplateVersionId(2L);
        row.setCreatedBy(7);
        row.setInputJson(INPUT);
        row.setStatus(status);
        row.setCreatedAt(now(CLOCK).minusMinutes(1));
        if (!RUNNING.equals(status)) row.setFinishedAt(now(CLOCK));
        return row;
    }

    private DocGenVersion reserve(DocGenRecord locked) {
        var version = published();
        doAnswer(call -> {
            DocGenRecord row = call.getArgument(0);
            row.setId(41L);
            return null;
        }).when(repository).insert(any(DocGenRecord.class));
        when(repository.generation(41L, true)).thenReturn(locked);
        return version;
    }

    private void upload(DocGenRecord locked) {
        var version = reserve(locked);
        when(graph.render(version, INPUT, 7)).thenReturn(new byte[]{1, 2});
        when(files.upload(eq(GENERATION), eq(41L), isNull(), eq(7), eq("示例-41.docx"), any())).thenReturn(UPLOADED);
    }

    private GenerationView generate() {
        return service.generate(USER, KEY, 2L, INPUT);
    }

    @Test
    void duplicateInsertRechecksOriginalOnlyAfterRollback() {
        var version = published();
        var original = generationRecord(SUCCEEDED);
        when(repository.byRequest(USER, KEY)).thenReturn(null, original);
        doAnswer(call -> {
            DocGenRecord attempt = call.getArgument(0);
            original.setRequestHash(attempt.getRequestHash());
            throw new DuplicateKeyException("duplicate");
        }).when(repository).insert(any(DocGenRecord.class));
        var replay = generate();
        assertEquals("41", replay.id());
        assertEquals(SUCCEEDED, replay.status());
        var order = inOrder(repository, manager);
        order.verify(repository).insert(any(DocGenRecord.class));
        order.verify(manager).rollback(any());
        order.verify(repository).byRequest(USER, KEY);
        verify(graph, never()).render(version, INPUT, 7);
        verifyNoInteractions(files, audit);
    }

    @Test
    void unrelatedDuplicateCannotBeReportedAsAReplay() {
        published();
        var duplicate = new DuplicateKeyException("other constraint");
        doThrow(duplicate).when(repository).insert(any(DocGenRecord.class));
        assertSame(duplicate, assertThrows(DuplicateKeyException.class, this::generate));
        verify(repository, times(2)).byRequest(USER, KEY);
        verifyNoInteractions(files, audit);
    }

    @ParameterizedTest
    @CsvSource({"SUCCEEDED,61,false", "SUCCEEDED,62,true", "FAILED,,true"})
    void concurrentTerminalResultIsAuthoritative(String status, Long adopted, boolean discard) {
        var terminal = generationRecord(status);
        terminal.setOutputVersionId(adopted);
        upload(terminal);
        var result = generate();
        assertEquals(status, result.status());
        assertEquals(SUCCEEDED.equals(status), result.hasFile());
        verify(files, times(discard ? 1 : 0)).discard(GENERATION, 41, 51, 61, 7);
        verify(files, never()).bind(any(), anyLong(), anyLong(), anyLong(), anyInt());
        verify(repository, never()).finish(any());
        verify(audit, never()).generation(eq(DOCGEN_FINISH), anyLong(), anyMap());
    }

    @Test
    void failedFinalWriteRollsBackBindingAndRetainsUploadForRecovery() {
        var locked = generationRecord(RUNNING);
        upload(locked);
        when(repository.finish(locked)).thenReturn(0);
        var result = generate();
        assertEquals(RUNNING, result.status());
        assertFalse(result.hasFile());
        var order = inOrder(manager, files, repository);
        order.verify(manager).commit(any());
        order.verify(files).upload(eq(GENERATION), eq(41L), isNull(), eq(7), anyString(), any());
        order.verify(repository).generation(41, true);
        order.verify(files).bind(GENERATION, 41, 51, 61, 7);
        order.verify(repository).finish(locked);
        order.verify(manager).rollback(any());
        verify(audit, never()).generation(eq(DOCGEN_FINISH), anyLong(), anyMap());
        verify(files, never()).discard(any(), anyLong(), anyLong(), anyLong(), anyInt());
    }

    @Test
    void lateRenderingFailureCannotOverwriteRecoveredSuccess() {
        var locked = generationRecord(SUCCEEDED);
        locked.setOutputVersionId(62L);
        var version = reserve(locked);
        when(graph.render(version, INPUT, 7)).thenThrow(new IllegalStateException("render"));
        var result = generate();
        assertEquals(SUCCEEDED, result.status());
        assertTrue(result.hasFile());
        assertNull(result.errorCode());
        verifyNoInteractions(files);
        verify(repository, never()).finish(any());
    }

    @ParameterizedTest
    @ValueSource(strings = {"FILE_TOO_LARGE", "TEMPLATE_NOT_FOUND", "UNSUPPORTED_FILE_TYPE", "RENDER_FAILED"})
    void renderErrorsAreRecordedOnceWithoutUploading(String expected) {
        var locked = generationRecord(RUNNING);
        var version = reserve(locked);
        var render = when(graph.render(version, INPUT, 7));
        switch (expected) {
            case "FILE_TOO_LARGE" -> render.thenReturn(new byte[3]);
            case "TEMPLATE_NOT_FOUND" -> render.thenThrow(DocGenerationFailure.templateMissing());
            case "UNSUPPORTED_FILE_TYPE" -> render.thenAnswer(call -> {
                new DocxRenderer().validateFile(new byte[0]);
                throw new AssertionError("空文件不应通过 DOCX 校验");
            });
            default -> render.thenThrow(new IllegalStateException("render"));
        }
        when(repository.finish(locked)).thenReturn(1);
        var failure = generate();
        assertEquals(FAILED, failure.status());
        assertEquals(expected, failure.errorCode());
        assertFalse(failure.hasFile());
        verify(repository).finish(locked);
        verify(audit).generation(eq(DOCGEN_FINISH), eq(41L), anyMap());
        verifyNoInteractions(files);
    }

    @Test
    void missingForeignAndIncompleteGenerationsNeverReachFileStorage() {
        var running = generationRecord(RUNNING);
        when(repository.generation(41, false)).thenReturn(null, running);
        var writer = mock(DocumentCenter.Download.class);
        var app = Actor.app(7);
        var other = Actor.user(8);
        assertEquals("GENERATION_NOT_FOUND", assertThrows(DocGenerationFailure.class,
                () -> service.download(USER, 41, writer)).code());
        assertEquals("GENERATION_NOT_FOUND", assertThrows(DocGenerationFailure.class,
                () -> service.download(app, 41, writer)).code());
        assertEquals("GENERATION_NOT_FOUND", assertThrows(DocGenerationFailure.class,
                () -> service.download(other, 41, writer)).code());
        assertEquals("GENERATION_FILE_UNAVAILABLE", assertThrows(DocGenerationFailure.class,
                () -> service.download(USER, 41, writer)).code());
        running.setInputJson(null);
        assertEquals("INPUT_EXPIRED", assertThrows(DocGenerationFailure.class, () -> service.input(USER, 41)).code());
        verifyNoInteractions(files, writer);
    }

    @Test
    void rejectsInvalidHistoryFiltersBeforeQuerying() {
        var day = LocalDate.of(2026, 12, 13);
        for (var query : List.of(
                new GenerationQuery(1, 20, 0L, null, null, null),
                new GenerationQuery(1, 20, null, "OTHER", null, null),
                new GenerationQuery(1, 20, null, null, day, day.minusDays(1)),
                new GenerationQuery(1, 20, null, null, LocalDate.of(1969, 12, 31), null),
                new GenerationQuery(1, 20, null, null, null, LocalDate.of(9999, 1, 1)))) {
            var error = assertThrows(DocGenerationFailure.class, () -> service.history(USER, query));
            assertEquals("INVALID_INPUT", error.code());
        }
        verifyNoInteractions(repository);
    }

    @Test
    void historyUsesInclusiveShanghaiDaysAndExclusiveUtcEnd() {
        var day = LocalDate.of(2026, 12, 13);
        var query = new GenerationQuery(1, 20, 1L, SUCCEEDED, day, day);
        var start = LocalDateTime.of(2026, 12, 12, 16, 0);
        when(repository.history(USER, query, start, start.plusDays(1))).thenReturn(new Slice<>(List.of(), 0));
        assertTrue(service.history(USER, query).records().isEmpty());
        verify(repository).history(USER, query, start, start.plusDays(1));
    }

    @Test
    void invalidRetentionAndTimeoutPreventServiceCreation() {
        var negative = Duration.ofSeconds(-1);
        assertThrows(IllegalArgumentException.class, () -> service(negative, TIMEOUT));
        assertThrows(IllegalArgumentException.class, () -> service(RETENTION, Duration.ZERO));
        assertThrows(IllegalArgumentException.class, () -> service(RETENTION, negative));
    }
}
