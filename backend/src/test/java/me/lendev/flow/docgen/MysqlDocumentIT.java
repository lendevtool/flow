package me.lendev.flow.docgen;

import static me.lendev.flow.document.DocumentGenerationFiles.Target.GENERATION;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.stream.IntStream;

import me.lendev.flow.audit.AuditSystemContext;
import me.lendev.flow.document.DocumentCenter;
import me.lendev.flow.document.DocumentGenerationFiles;
import me.lendev.flow.support.ConcurrentPair;
import me.lendev.flow.support.MysqlSandbox;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 在一次性 MySQL 库中重跑与 H2 相同的业务及持久化断言。
 */
@EnabledIfEnvironmentVariable(named = "RUN_FLOW_OPTIMIZATION_IT", matches = "true")
@ContextConfiguration(initializers = MysqlSandbox.class)
class MysqlDocumentIT extends DocGenerationMaintenanceTest {
    @Autowired
    private JdbcTemplate database;
    @Autowired
    private DocumentGenerationFiles storage;
    @Autowired
    private DocGenerationRepository records;
    @Autowired
    private DocGenerationCompletion completion;
    @Autowired
    private DocumentGenerationService generations;
    @Autowired
    private TransactionTemplate transactions;

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void uploadedFileIsBoundOnceAcrossCompletionAndRecovery(boolean concurrent) throws Exception {
        database.update("DELETE FROM doc_document_version WHERE id=12 AND documentId=3");
        database.update("DELETE FROM doc_document WHERE id=3");
        insertRecord(501, true);
        database.update("INSERT INTO doc_document(id,name,createdBy,updatedBy) VALUES (3,'生成结果',1,1)");
        database.update("""
                INSERT INTO doc_document_version(id,documentId,versionDate,dailySequence,originalFileName,
                    contentType,sizeBytes,storageKey,status,createdBy)
                VALUES (12,3,CURRENT_DATE,1,'test.docx','application/octet-stream',20,'generation-501','READY',1)
                """);
        var file = new DocumentCenter.Version(12, 3, "v1", "test.docx", "test.docx", "application/octet-stream",
                20, Instant.now());
        when(storage.readyGeneration(501, 0)).thenReturn(List.of(file));
        if (concurrent) {
            ConcurrentPair.run(() -> {
                complete(file);
                return true;
            }, () -> {
                generations.maintain();
                return true;
            });
        } else {
            complete(file);
            assertCompletedOnce();
            generations.maintain();
        }
        assertCompletedOnce();
    }

    private void assertCompletedOnce() {
        verify(storage).bind(GENERATION, 501, 3, 12, 0);
        verify(storage, never()).discard(GENERATION, 501, 3, 12, 0);
        assertEquals(12L, database.queryForObject(
                "SELECT outputVersionId FROM biz_doc_generation WHERE id=501 AND status='SUCCEEDED'", Long.class));
    }

    private void complete(DocumentCenter.Version file) {
        try (var ignored = AuditSystemContext.open("正常回写")) {
            transactions.executeWithoutResult(status -> {
                var row = records.generation(501, true);
                if ("RUNNING".equals(row.getStatus())) {
                    completion.accept(row, file, 0, LocalDateTime.now(ZoneOffset.UTC));
                }
            });
        }
    }

    @Test
    void explainGenerationHistoryOnMixedOwners() {
        database.batchUpdate("""
                INSERT INTO biz_doc_generation(templateVersionId,createdBy,requestKey,requestHash,status,
                    errorCode,inputJson,createdAt,finishedAt)
                VALUES(101,?,?,?,'FAILED','RENDER_FAILED','{}',CURRENT_TIMESTAMP,CURRENT_TIMESTAMP)
                """, IntStream.range(0, 2000).mapToObj(i ->
                new Object[]{i % 20 + 1, "history-" + i, "0".repeat(64)}).toList());
        database.queryForList("ANALYZE TABLE biz_doc_generation, biz_doc_template_version, biz_doc_template");
        var plan = database.queryForList("""
                EXPLAIN FORMAT=TRADITIONAL SELECT g.id, v.templateId, g.templateVersionId, t.name, v.versionNo, g.status, g.errorCode,
                    g.createdAt, g.finishedAt, CASE WHEN g.inputJson IS NULL THEN 0 ELSE 1 END AS inputPresent
                FROM biz_doc_generation g JOIN biz_doc_template_version v ON g.templateVersionId=v.id
                JOIN biz_doc_template t ON v.templateId=t.id WHERE g.createdBy=?
                ORDER BY g.createdAt DESC, g.id DESC LIMIT 20
                """, 1);
        assertEquals(3, plan.size());
        for (var step : plan) {
            assertNotNull(step.get("table"));
            System.out.printf("HISTORY_PLAN table=%s key=%s rows=%s extra=%s%n",
                    step.get("table"), step.get("key"), step.get("rows"), step.get("Extra"));
        }
    }
}
