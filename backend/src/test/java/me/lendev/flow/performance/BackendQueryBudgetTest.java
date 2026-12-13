package me.lendev.flow.performance;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;

import me.lendev.flow.pms.inapp.InAppMessageService;
import me.lendev.flow.pms.inapp.InAppMessageService.Write;
import me.lendev.flow.support.ApiTestBase;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.jdbc.Sql;

/**
 * 只统计已登录请求，使用与商品验收一致的流程、角色和历史记录。
 */
@TestPropertySource(properties = {
        "spring.datasource.url=jdbc:h2:mem:query_budget;MODE=MySQL;DATABASE_TO_LOWER=TRUE",
        "workflow.business.delivery.enabled=false", "document.cleanup.enabled=false"
})
@Sql({"/db/seed/product-lifecycle-uat-01-configuration.sql", "/db/seed/product-lifecycle-uat-02-scenarios.sql"})
class BackendQueryBudgetTest extends ApiTestBase {
    private static final String PRODUCTS = "/workbench/products";

    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private SqlProbe probe;
    @Autowired
    private InAppMessageService messages;

    @Test
    void currentPricesAreOrderedGroupedAndChunked() throws Exception {
        String token = loginAsAdmin();
        long product = product("UAT-PCL-DELIST");
        String path = PRODUCTS + "/" + product + "/skus";
        data(getJson(path, token));
        int count = 1;
        for (int size : List.of(1, 20, 100, 499, 500, 501)) {
            while (count < size) {
                jdbc.update("""
                        INSERT INTO wb_product_sku (product_id,code,specification,unit,status)
                        VALUES (?,?,'Standard','item','ACTIVE')
                        """, product, "batch-" + count++);
            }
            if (size == 20) {
                for (String currency : List.of("USD", "CNY")) {
                    jdbc.update("""
                            INSERT INTO wb_product_price (sku_id,price_type,currency,amount,valid_from)
                            SELECT id,'RETAIL',?,12.340000,CURRENT_TIMESTAMP FROM wb_product_sku
                            WHERE product_id=? AND code='batch-1'
                            """, currency, product);
                }
                jdbc.update("""
                        INSERT INTO wb_product_price (sku_id,price_type,currency,amount,valid_from,valid_to)
                        SELECT id,'RETAIL','USD',99.0,TIMESTAMP '2020-01-01 00:00:00',CURRENT_TIMESTAMP
                        FROM wb_product_sku WHERE product_id=? AND code='batch-1'
                        """, product);
            }
            try (var sample = probe.start()) {
                var rows = data(getJson(path, token));
                assertEquals(size, rows.size());
                if (size > 1) {
                    var prices = rows.get(1).path("prices");
                    assertEquals(List.of("USD", "CNY"), prices.valueStream().map(p -> p.path("currency").asString()).toList());
                    assertEquals("12.34", prices.get(0).path("amount").asString());
                    assertTrue(rows.get(2).path("prices").isEmpty());
                }
                int batches = size > 500 ? 2 : 1;
                assertEquals(batches, sample.reads("wb_product_price").size());
                assertEquals(3 + batches, sample.reads("wb_product").size());
            }
        }
    }

    @Test
    void productPagesUseOnlyTheProgressNeededForDisplay() throws Exception {
        String token = loginAsAdmin();
        var expected = data(getJson(PRODUCTS, token));
        try (var sample = probe.start()) {
            var rows = data(getJson(PRODUCTS, token));
            assertEquals(expected, rows);
            assertEquals(6, rows.path("pageData").size());
            assertEquals(List.of("UAT-PCL-CLOSED=运维已结束", "UAT-PCL-DELIST=运维",
                            "UAT-PCL-NEW=基础资料 · 基础资料填报 · 商品验收运营", "UAT-PCL-PRICE=修改定价 · 运维中 · 商品验收财务",
                            "UAT-PCL-QA=包装资料 · 包装质控 · 商品验收质控", "UAT-PCL-SALE=运维"),
                    rows.path("pageData").valueStream().map(r ->
                            r.path("code").asString() + "=" + r.path("progress").asString()).sorted().toList());
            checkProgressQueries(sample, 6);
        }
        String path = PRODUCTS + "/" + product("UAT-PCL-PRICE");
        try (var sample = probe.start()) {
            var operations = data(getJson(path + "/operations", token)).path("pageData");
            assertEquals(1, operations.size());
            assertEquals("WAITING_APPROVAL", operations.get(0).path("status").asString());
            checkProgressQueries(sample, 5);
        }
    }

    private static void checkProgressQueries(SqlProbe.Sample sample, int productReads) {
        assertEquals(productReads, sample.reads("wb_product").size());
        assertTrue(sample.reads("wb_product").stream().noneMatch(sql -> sql.contains("launch_draft_json")
                && sql.contains("order by") || sql.contains("input_json") || sql.contains("result_json")));
        assertEquals(2, sample.reads("wf_").size());
        assertEquals(1, sample.reads("wf_instance").size());
        assertEquals(1, sample.reads("wf_node_instance").size());
        assertTrue(sample.reads("wf_").stream().noneMatch(sql -> sql.contains("fieldvaluesjson")
                || sql.contains("attachmentsnapshotjson") || sql.contains("stepsstatejson")));
        assertEquals(2, sample.reads("role ").size());
    }

    @Test
    void mismatchedSourceIsRejectedAndLatestEventRespectsStatusPrecedence() throws Exception {
        String token = loginAsAdmin();
        long product = product("UAT-PCL-PRICE");
        long flow = jdbc.queryForObject("SELECT flow_instance_id FROM wb_product_operation WHERE product_id=?", Long.class, product);
        String path = PRODUCTS + "/" + product + "/operations";
        jdbc.update("""
                UPDATE wf_flow_event SET createdAt = TIMESTAMP '2026-01-01 12:00:00', eventType='RETURNED'
                WHERE flowInstanceId=? AND id=(SELECT MAX(id) FROM wf_flow_event WHERE flowInstanceId=?)
                """, flow, flow);
        jdbc.update("UPDATE wf_flow_event SET createdAt=TIMESTAMP '2026-01-01 12:00:00' WHERE flowInstanceId=?", flow);
        assertEquals("RETURNED", data(getJson(path, token)).path("pageData").get(0).path("status").asString());
        for (var status : List.of("DONE", "CANCELLED")) {
            jdbc.update("UPDATE wf_instance SET status=?,closedAt=CURRENT_TIMESTAMP WHERE id=?", status, flow);
            assertEquals("DONE".equals(status) ? "PENDING_EFFECT" : "CANCELLED",
                    data(getJson(path, token)).path("pageData").get(0).path("status").asString());
        }
        jdbc.update("UPDATE wf_instance SET businessId='9999999' WHERE id=?", flow);
        body(getJson(path, token), 404);
        body(getJson(PRODUCTS, token), 404);
    }

    @Test
    void historyBeyondOneHundredDoesNotHidePendingOrSpecificallyRequestedOperations() throws Exception {
        String token = loginAsAdmin();
        long product = product("UAT-PCL-PRICE");
        String path = PRODUCTS + "/" + product;
        long pending = jdbc.queryForObject("SELECT id FROM wb_product_operation WHERE product_id=?", Long.class, product);
        for (int i = 0; i < 102; i++) {
            jdbc.update("""
                    INSERT INTO wb_product_operation
                        (product_id,sku_id,action_code,action_kind,lifecycle_definition_id,status,reason,input_json,
                         closed_at,request_key,request_hash,created_by)
                    SELECT product_id,sku_id,action_code,action_kind,lifecycle_definition_id,'CANCELLED',reason,
                           input_json,CURRENT_TIMESTAMP,?,request_hash,created_by FROM wb_product_operation WHERE id=?
                    """, "history-" + i, pending);
        }
        long specific = jdbc.queryForObject("SELECT id FROM wb_product_operation WHERE request_key='history-0'", Long.class);
        for (int size : List.of(1, 20, 100)) {
            try (var sample = probe.start()) {
                var page = data(getJson(path + "/operations", token, "pageSize", size));
                assertEquals(size, page.path("pageData").size());
                assertEquals(4, sample.reads("wb_product").size());
                assertTrue(sample.reads("wf_").isEmpty());
            }
        }
        var rows = data(getJson(path + "/lifecycle", token, "operationId", specific)).path("operations");
        assertEquals(102, rows.size());
        var ids = rows.valueStream().map(row -> row.path("id").asLong()).distinct().toList();
        assertEquals(102, ids.size());
        assertTrue(ids.containsAll(List.of(pending, specific)));
    }

    @Test
    void resolvesOnlyPageTargetsAndKeepsMessagesAfterVisibilityChanges() throws Exception {
        String token = loginAsAdmin();
        long task = jdbc.queryForObject("SELECT MIN(id) FROM wf_node_task", Long.class);
        long todo = jdbc.queryForObject("SELECT todoId FROM wf_node_task WHERE id=?", Long.class, task);
        long flow = jdbc.queryForObject("""
                SELECT n.flowInstanceId FROM wf_node_task t JOIN wf_node_instance n ON n.id=t.nodeInstanceId WHERE t.id=?
                """, Long.class, task);
        jdbc.update("UPDATE wb_todo SET ownerUserId=1 WHERE id=?", todo);
        for (int i = 0; i < 25; i++) {
            publish("WORKBENCH_TODO", todo, "todo" + i);
            publish("WORKFLOW_TASK", task, "task" + i);
            publish("WORKFLOW_INSTANCE", flow, "flow" + i);
            publish(null, null, "note" + i);
        }
        String path = "/in-app-messages";
        data(getJson(path, token, "pageSize", 1));
        for (int size : List.of(1, 20, 100)) {
            try (var sample = probe.start()) {
                var rows = data(getJson(path, token, "pageSize", size)).path("items");
                assertEquals(size, rows.size());
                assertTrue(rows.get(0).path("targetUrl").isNull());
                if (size > 1) {
                    String base = "/workbench/workflow-task/" + flow;
                    assertEquals(base, rows.get(1).path("targetUrl").asString());
                    assertEquals(base + "?mode=task&todo=" + todo, rows.get(2).path("targetUrl").asString());
                    assertEquals("/workbench/todos?todo=" + todo, rows.get(3).path("targetUrl").asString());
                }
                assertEquals(1, sample.reads("sys_in_app_message").size());
                assertTrue(sample.total() <= 11);
                int lookups = size == 1 ? 0 : 1;
                assertEquals(lookups, sample.reads("wf_node_task").size());
                assertEquals(lookups, sample.reads("wf_instance").size());
                assertEquals(lookups, sample.reads("wb_todo").size());
            }
        }
        jdbc.update("UPDATE wb_todo SET ownerUserId=assigneeUserId WHERE id=?", todo);
        var page = data(getJson(path, token, "pageSize", 4)).path("items");
        assertEquals(4, page.size());
        assertTrue(page.get(3).path("targetUrl").isNull());
    }

    private void publish(String type, Long id, String key) {
        messages.publish(new Write(1, "TEST", key, "TEST_NOTICE", "Notice", null, type, id));
    }

    private long product(String code) {
        return jdbc.queryForObject("SELECT id FROM wb_product WHERE code=?", Long.class, code);
    }
}
