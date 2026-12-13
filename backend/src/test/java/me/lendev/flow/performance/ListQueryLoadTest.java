package me.lendev.flow.performance;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;

import com.zaxxer.hikari.HikariDataSource;
import me.lendev.flow.pms.inapp.InAppMessageService;
import me.lendev.flow.pms.inapp.InAppMessageService.Write;
import me.lendev.flow.support.ApiTestBase;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 只依赖评审版本已有的表和 HTTP 入口。H2、内嵌 Redis 和 MockMvc 的结果仅用于同条件对比。
 */
@EnabledIfSystemProperty(named = "flow.load.enabled", matches = "true")
@Import(SqlProbe.class)
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@TestPropertySource(properties = {
        "spring.datasource.url=jdbc:h2:mem:list_load;MODE=MySQL;DATABASE_TO_LOWER=TRUE",
        "spring.datasource.hikari.maximum-pool-size=10", "workflow.business.delivery.enabled=false",
        "document.cleanup.enabled=false", "logging.level.root=WARN"
})
@Sql({"/db/seed/product-lifecycle-uat-01-configuration.sql", "/db/seed/product-lifecycle-uat-02-scenarios.sql"})
class ListQueryLoadTest extends ApiTestBase {
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private HikariDataSource pool;
    @Autowired
    private InAppMessageService messages;
    @Autowired
    private TransactionTemplate transaction;
    private String token;

    @Test
    void mixedProductsAndMessageTargets() throws Exception {
        token = loginAsAdmin();
        long task = jdbc.queryForObject("SELECT MIN(id) FROM wf_node_task", Long.class);
        long todo = jdbc.queryForObject("SELECT todoId FROM wf_node_task WHERE id=?", Long.class, task);
        long flow = jdbc.queryForObject("""
                SELECT n.flowInstanceId FROM wf_node_task t JOIN wf_node_instance n ON n.id=t.nodeInstanceId WHERE t.id=?
                """, Long.class, task);
        transaction.executeWithoutResult(status -> {
            jdbc.update("UPDATE wb_todo SET ownerUserId=1 WHERE id=?", todo);
            for (int i = 0; i < 25; i++) {
                publish("WORKBENCH_TODO", todo, "todo" + i);
                publish("WORKFLOW_TASK", task, "task" + i);
                publish("WORKFLOW_INSTANCE", flow, "flow" + i);
                publish(null, null, "note" + i);
            }
        });
        System.out.printf("LIST_ENV java=%s heapLimitMiB=%d pool=%d%n", Runtime.version(),
                Runtime.getRuntime().maxMemory() >> 20, pool.getMaximumPoolSize());
        ReadLoad.run("PRODUCT", pool, () -> measured(14, this::products));
        ReadLoad.run("INBOX", pool, () -> measured(11, () -> inbox(flow, todo)));
    }

    private void publish(String type, Long id, String key) {
        messages.publish(new Write(1, "TEST", key, "TEST_NOTICE", "Notice", null, type, id));
    }

    private void products() throws Exception {
        var rows = data(getJson("/workbench/products", token));
        assertEquals(List.of("UAT-PCL-CLOSED=运维已结束", "UAT-PCL-DELIST=运维",
                        "UAT-PCL-NEW=基础资料 · 基础资料填报 · 商品验收运营", "UAT-PCL-PRICE=修改定价 · 运维中 · 商品验收财务",
                        "UAT-PCL-QA=包装资料 · 包装质控 · 商品验收质控", "UAT-PCL-SALE=运维"),
                rows.path("pageData").valueStream().map(r ->
                        r.path("code").asString() + "=" + r.path("progress").asString()).sorted().toList());
    }

    private void inbox(long flow, long todo) throws Exception {
        var items = data(getJson("/in-app-messages", token, "pageSize", 20)).path("items");
        assertEquals(20, items.size());
        String base = "/workbench/workflow-task/" + flow;
        for (int i = 0; i < items.size(); i += 4) {
            assertTrue(items.get(i).path("targetUrl").isNull());
            assertEquals(base, items.get(i + 1).path("targetUrl").asString());
            assertEquals(base + "?mode=task&todo=" + todo, items.get(i + 2).path("targetUrl").asString());
            assertEquals("/workbench/todos?todo=" + todo, items.get(i + 3).path("targetUrl").asString());
        }
    }

    private static int measured(int budget, org.junit.jupiter.api.function.Executable request) throws Exception {
        int[] reads = {0};
        try (var ignored = SqlProbe.observe(sql -> {
            if (sql.startsWith("select")) reads[0]++;
        })) {
            assertDoesNotThrow(request);
        }
        assertTrue(reads[0] > 0);
        if (!Boolean.getBoolean("flow.load.reference")) {
            assertTrue(reads[0] <= budget, () -> "查询次数超出预算 " + reads[0]);
        }
        return reads[0];
    }
}
