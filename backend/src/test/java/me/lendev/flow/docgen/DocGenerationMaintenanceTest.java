package me.lendev.flow.docgen;

import static me.lendev.flow.audit.AuditOperation.DOCGEN_FINISH;
import static me.lendev.flow.audit.AuditOperation.DOCGEN_PURGE_INPUT;
import static me.lendev.flow.document.DocumentGenerationFiles.Target.GENERATION;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import me.lendev.flow.document.DocumentCenter;
import me.lendev.flow.document.DocumentGenerationFiles;
import me.lendev.flow.document.DocumentGenerationFiles.Unadopted;
import me.lendev.flow.performance.SqlProbe;
import me.lendev.flow.support.JdbcFixtureConfiguration;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * 真实事务验证清理与审计原子性。独立数据库允许两个维护线程读取相同的已提交候选。
 */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:doc_maintenance;MODE=MySQL;DATABASE_TO_LOWER=TRUE;LOCK_TIMEOUT=5000",
        "document.cleanup.enabled=false", "workflow.business.delivery.enabled=false"
})
@ActiveProfiles({"h2", "test"})
@Import({JdbcFixtureConfiguration.class, SqlProbe.class})
@DirtiesContext
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class DocGenerationMaintenanceTest {
    private static final LocalDateTime OLD = LocalDateTime.of(2020, 1, 1, 0, 0);

    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private DocumentGenerationService service;
    @Autowired
    private SqlProbe probe;
    @MockitoBean
    private DocumentGenerationFiles files;
    @MockitoSpyBean
    private DocGenerationAudit audit;
    @MockitoSpyBean
    private DocGenerationRepository repository;

    @BeforeAll
    void seedVersion() {
        jdbc.update("""
                INSERT INTO biz_doc_template (id, code, name, createdBy, updatedBy, createdAt, updatedAt)
                VALUES (101, 'maintenance', '维护测试', 0, 0, ?, ?)
                """, OLD, OLD);
        jdbc.update("""
                INSERT INTO biz_doc_template_version (id, templateId, versionNo, status, templateFormat, inputSchema,
                    createdBy, updatedBy, createdAt, updatedAt)
                VALUES (101, 101, 1, 'DRAFT', 'POI_TL_V1', '{}', 0, 0, ?, ?)
                """, OLD, OLD);
    }

    @BeforeEach
    void clearFixtures() {
        jdbc.update("DELETE FROM biz_doc_generation WHERE templateVersionId = 101");
    }

    void insertRecord(long id, boolean running) {
        jdbc.update("""
                        INSERT INTO biz_doc_generation (id, templateVersionId, createdByAppId, requestKey, requestHash,
                            inputJson, status, errorCode, createdAt, finishedAt) VALUES (?, 101, 42, ?, ?, ?, ?, ?, ?, ?)
                        """, id, "maintenance-" + id, "0".repeat(64), "{\"sample\":true}",
                running ? "RUNNING" : "FAILED", running ? null : "RENDER_FAILED", OLD, running ? null : OLD);
    }

    private int remaining() {
        return jdbc.queryForObject("SELECT COUNT(*) FROM biz_doc_generation WHERE inputJson IS NOT NULL", Integer.class);
    }

    private String status(long id) {
        return jdbc.queryForObject("SELECT status FROM biz_doc_generation WHERE id = ?", String.class, id);
    }

    @Test
    void failingFirstPageRollsBackButDoesNotStarveLaterRows() {
        for (int id = 1; id <= 101; id++) insertRecord(id, false);
        doThrow(new IllegalStateException("audit unavailable")).when(audit)
                .generation(eq(DOCGEN_PURGE_INPUT), longThat(id -> id <= 100), anyMap());
        try (var sample = probe.start()) {
            service.maintain();
            var scans = sample.reads("biz_doc_generation");
            assertEquals(3, scans.size());
            for (String sql : scans) {
                var projection = sql.substring(0, sql.indexOf(" from "));
                assertFalse(projection.contains("inputjson") || projection.contains("*"), sql);
            }
        }
        assertEquals(100, remaining());
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM biz_doc_generation WHERE id=101 AND inputJson IS NULL",
                Integer.class));
        verify(audit).generation(eq(DOCGEN_PURGE_INPUT), eq(101L), anyMap());
    }

    @Test
    void serialMaintenancePurgesAndAuditsAnExpiredInputOnce() {
        insertRecord(201, false);
        service.maintain();
        assertEquals(0, remaining());
        service.maintain();
        verify(audit).generation(eq(DOCGEN_PURGE_INPUT), eq(201L), anyMap());
    }

    @Test
    void repeatedCandidateCanOnlyBePurgedAndAuditedOnce() throws Exception {
        insertRecord(200, false);
        var gate = new CyclicBarrier(2);
        doAnswer(invocation -> {
            var page = invocation.callRealMethod();
            gate.await(5, TimeUnit.SECONDS);
            return page;
        }).when(repository).expiredInputs(any(), isNull(), eq(100));
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var one = pool.submit(service::maintain);
            var two = pool.submit(service::maintain);
            one.get(10, TimeUnit.SECONDS);
            two.get(10, TimeUnit.SECONDS);
        }
        assertEquals(0, remaining());
        verify(audit, times(1)).generation(eq(DOCGEN_PURGE_INPUT), eq(200L), anyMap());
    }

    @Test
    void failedScanAndFailedRecoveryDoNotBlockOtherRecordsOrReclamation() {
        insertRecord(301, true);
        insertRecord(302, true);
        doThrow(new IllegalStateException("scan")).when(repository).expiredInputs(any(), isNull(), anyInt());
        var ready = List.of(mock(DocumentCenter.Version.class), mock(DocumentCenter.Version.class));
        when(files.readyGeneration(301, 0)).thenReturn(ready);
        doThrow(new IllegalStateException("audit")).when(audit).generation(eq(DOCGEN_FINISH), eq(301L), anyMap());
        when(files.unadopted(any())).thenReturn(List.of(new Unadopted(GENERATION, "301", 1, 10, OLD),
                new Unadopted(GENERATION, "invalid", 2, 20, OLD), new Unadopted(GENERATION, "302", 3, 30, OLD)));
        service.maintain();
        assertEquals("RUNNING", status(301));
        assertEquals("FAILED", status(302));
        verify(files, never()).discard(eq(GENERATION), eq(301L), anyLong(), anyLong(), anyInt());
        verify(files).discard(GENERATION, 302, 3, 30, 0);
    }

    @Test
    void lockedRowMustStillBeStaleAndConflictingFilesAreDiscardedOnlyAfterCommit() {
        insertRecord(401, true);
        insertRecord(402, true);
        insertRecord(403, true);
        doAnswer(invocation -> {
            var page = invocation.callRealMethod();
            jdbc.update("UPDATE biz_doc_generation SET createdAt=? WHERE id=401", LocalDateTime.now(ZoneOffset.UTC));
            jdbc.update("UPDATE biz_doc_generation SET status='FAILED', errorCode='RENDER_FAILED', finishedAt=createdAt WHERE id=402");
            return page;
        }).when(repository).stale(any());
        var a = mock(DocumentCenter.Version.class);
        var b = mock(DocumentCenter.Version.class);
        when(a.id()).thenReturn(1L);
        when(b.id()).thenReturn(2L);
        when(files.readyGeneration(403, 0)).thenReturn(List.of(a, b));
        when(files.discard(eq(GENERATION), eq(403L), anyLong(), anyLong(), eq(0))).thenAnswer(invocation -> {
            assertFalse(TransactionSynchronizationManager.isActualTransactionActive());
            assertEquals("FAILED", status(403));
            return true;
        });
        service.maintain();
        assertEquals("RUNNING", status(401));
        assertEquals("FAILED", status(402));
        verify(files, never()).readyGeneration(402, 0);
        verify(files, times(2)).discard(eq(GENERATION), eq(403L), anyLong(), anyLong(), eq(0));
    }
}
