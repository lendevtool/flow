package me.lendev.flow.performance;

import static org.junit.jupiter.api.Assertions.*;

import java.util.UUID;

import com.zaxxer.hikari.HikariDataSource;
import me.lendev.flow.support.ApiTestBase;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 只依赖评审版本已有的表和 HTTP 入口。H2、内嵌 Redis 和 MockMvc 的结果仅用于同条件对比。
 */
@EnabledIfSystemProperty(named = "flow.load.enabled", matches = "true")
@Import(SqlProbe.class)
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@TestPropertySource(properties = {
        "spring.datasource.url=jdbc:h2:mem:history_load;MODE=MySQL;DATABASE_TO_LOWER=TRUE",
        "spring.datasource.hikari.maximum-pool-size=10", "workflow.business.delivery.enabled=false",
        "document.cleanup.enabled=false", "logging.level.root=WARN"
})
class BackendOptimizationLoadTest extends ApiTestBase {
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private HikariDataSource pool;
    private String token;

    @Test
    void historyUsesTwoReadsWithoutLoadingSnapshots() throws Exception {
        int bytes = ReadLoad.setting("inputBytes", 1024, 4 * 1024 * 1024 - 100);
        seed(bytes);
        token = loginAsAdmin();
        System.out.printf("LOAD_ENV java=%s heapLimitMiB=%d pool=%d inputBytes=%d%n", Runtime.version(),
                Runtime.getRuntime().maxMemory() >> 20, pool.getMaximumPoolSize(), bytes);
        for (int size : new int[]{20, 50, 100}) {
            long start = System.nanoTime();
            int reads = history(size);
            System.out.printf("LOAD_FIRST size=%d sql=%d micros=%d%n", size, reads, (System.nanoTime() - start) / 1000);
        }
        ReadLoad.run("HISTORY", pool, () -> history(20));
    }

    private void seed(int bytes) throws Exception {
        jdbc.update("""
                INSERT INTO biz_doc_template(id,code,name,createdBy,updatedBy,createdAt,updatedAt)
                VALUES(101,'load_history','历史记录',1,1,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP)
                """);
        jdbc.update("""
                INSERT INTO biz_doc_template_version(id,templateId,versionNo,status,templateFormat,inputSchema,
                    createdBy,updatedBy,createdAt,updatedAt)
                VALUES(101,101,1,'DRAFT','POI_TL_V1','{}',1,1,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP)
                """);
        for (int i = 0; i < 100; i++) {
            String input = writeJson(map("title", "x".repeat(i == 99 ? bytes : 1024)));
            jdbc.update("""
                    INSERT INTO biz_doc_generation(templateVersionId,createdBy,requestKey,requestHash,status,
                        errorCode,inputJson,createdAt,finishedAt)
                    VALUES(101,1,?,?,'FAILED','RENDER_FAILED',?,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP)
                    """, UUID.randomUUID().toString(), "a".repeat(64), input);
        }
    }

    private int history(int size) throws Exception {
        int[] reads = {0};
        try (var ignored = SqlProbe.observe(sql -> {
            if (sql.startsWith("select") && sql.contains("biz_doc_")) reads[0]++;
        })) {
            var page = data(getJson("/document-generation/generations", token, "pageSize", size));
            assertEquals(100, page.path("total").asInt());
            assertEquals(size, page.path("records").size());
            assertTrue(page.path("records").get(0).path("hasInput").asBoolean());
        }
        if (!Boolean.getBoolean("flow.load.reference")) assertEquals(2, reads[0]);
        return reads[0];
    }
}
