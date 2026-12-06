package me.lendev.flow.workbench.flow;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import me.lendev.flow.support.ApiTestBase;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;

@Transactional(propagation = Propagation.NOT_SUPPORTED)
@TestPropertySource(properties = {
        "spring.datasource.url=jdbc:h2:mem:product_launch_api;MODE=MySQL;DATABASE_TO_LOWER=TRUE",
        "workflow.business.delivery.poll-ms=600000"
})
@Sql({"/db/seed/product-lifecycle-uat-01-configuration.sql", "/db/seed/product-lifecycle-uat-02-scenarios.sql"})
class ProductLaunchApiTest extends ApiTestBase {

    private static final String API = "/workbench/products";
    private static final String PASSWORD = "PclUat!2026";

    @Autowired
    WorkflowBusinessDeliveryWorker delivery;

    @Test
    void approvedLaunchPublishesReviewedProductAndStructuredPrices() throws Exception {
        String operator = login("pcl_operator", PASSWORD);
        String qa = login("pcl_qa", PASSWORD);
        String finance = login("pcl_finance", PASSWORD);
        String owner = login("pcl_owner", PASSWORD);
        String viewer = login("pcl_viewer", PASSWORD);
        String path = create("structured-launch", operator);

        approvePreparation(path, operator, qa, viewer);
        approvePricing(path, operator, finance);
        submit(path, operator, "listing", "launch-listing-fill", Map.of());
        submit(path, owner, "listing", "launch-listing-review", Map.of());
        assertPublishedLaunch(path, viewer);
    }

    private void approvePreparation(String path, String operator, String qa, String viewer) throws Exception {
        var start = lifecycle(path, operator, "basic");
        assertEquals("ACTIVE", nodeStatus(start, "prepare"));
        assertEquals("ACTIVE", nodeStatus(start, "basic"));
        assertEquals("NOT_STARTED", nodeStatus(start, "pack"));
        assertTrue(lifecycle(path, operator, "pack").path("task").isNull());
        assertTrue(lifecycle(path, viewer, "basic").path("task").isNull());
        var basic = submission(start, "launch-basic-fill", map("pcl_name", "首发验收成品", "pcl_brand", "审批品牌"));
        body(postJson(seeded("UAT-PCL-QA", viewer) + "/lifecycle/actions/submit", operator, basic), 404);
        data(postJson(path + "/lifecycle/actions/submit", operator, basic));
        submit(path, qa, "basic", "launch-basic-review", Map.of());

        var packing = lifecycle(path, operator, "pack");
        assertEquals("DONE", nodeStatus(packing, "basic"));
        assertEquals("ACTIVE", nodeStatus(packing, "prepare"));
        submit(path, operator, "pack", "launch-pack-fill",
                map("pcl_package_type", "纸箱", "pcl_transport_conditions", "常温"));
        submit(path, qa, "pack", "launch-pack-review", map("pcl_transport_conditions", "避光"));
    }

    private void approvePricing(String path, String operator, String finance) throws Exception {
        var pricing = lifecycle(path, operator, "pricing");
        assertEquals("DONE", nodeStatus(pricing, "prepare"));
        assertEquals("ACTIVE", nodeStatus(pricing, "pricing"));
        assertEquals("NOT_STARTED", nodeStatus(pricing, "listing"));
        var pricingFields = map("pcl_sku_code", "LAUNCH-SMALL", "pcl_price_type", "RETAIL", "pcl_currency", "CNY",
                "pcl_next_price", "19.25");
        var skuRecords = List.of(map("key", "small", "code", "LAUNCH-SMALL", "specification", "小包装", "unit", "袋"),
                map("key", "large", "code", "LAUNCH-LARGE", "specification", "大包装", "unit", "箱"));
        var invalid = submission(pricing, "launch-pricing-invalid", pricingFields);
        invalid.put("recordChanges", map("skus", skuRecords, "prices", List.of(price("small", "18.00"), price("small", "19.25"))));
        body(postJson(path + "/lifecycle/actions/submit", operator, invalid), 400);
        assertTrue(lifecycle(path, operator, "pricing").path("records").isEmpty());

        var valid = submission(pricing, "launch-pricing-fill", pricingFields);
        valid.put("recordChanges", map("skus", skuRecords, "prices", List.of(price("small", "18.00"), price("large", "84.75"))));
        data(postJson(path + "/lifecycle/actions/submit", operator, valid));
        var review = lifecycle(path, finance, "pricing");
        assertEquals(2, review.path("records").path("skus").size());
        assertTrue(review.path("recordPermissions").isEmpty());
        submit(path, finance, "pricing", "launch-pricing-review", map("pcl_next_price", "21.50"));
    }

    private void assertPublishedLaunch(String path, String viewer) throws Exception {
        var pending = lifecycle(path, viewer, "listing");
        assertEquals("DONE", nodeStatus(pending, "listing"));
        assertEquals("PENDING_LIST", pending.path("product").path("status").asString());
        assertTrue(data(getJson(path + "/skus", viewer)).isEmpty());
        delivery.poll();

        var listed = lifecycle(path, viewer, "listing");
        assertEquals("LISTED", listed.path("product").path("status").asString());
        assertEquals("首发验收成品", listed.path("product").path("name").asString());
        assertEquals("审批品牌", listed.path("product").path("brand").asString());
        assertEquals("AVAILABLE", nodeStatus(listed, "operation_group"));
        assertTrue(listed.path("task").isNull());
        assertEquals("避光", entry(listed.path("fields"), "code", "pcl_transport_conditions").path("value").asString());

        var skus = data(getJson(path + "/skus", viewer));
        assertEquals(2, skus.size());
        assertSku(skus, "LAUNCH-SMALL", "小包装", "袋", "21.5");
        assertSku(skus, "LAUNCH-LARGE", "大包装", "箱", "84.75");
        delivery.poll();
        assertEquals(skus, data(getJson(path + "/skus", viewer)));
    }

    @Test
    void cancellingLaunchRetainsProductWithoutPublishingSkus() throws Exception {
        String operator = login("pcl_operator", PASSWORD);
        String viewer = login("pcl_viewer", PASSWORD);
        String path = create("cancel-launch", operator);
        var running = lifecycle(path, operator, "basic");
        assertTrue(running.path("canCancel").asBoolean());

        cancel(running, operator, "cancel-launch-flow");
        delivery.poll();

        var cancelled = lifecycle(path, viewer, "basic");
        assertEquals("PENDING_LIST", cancelled.path("product").path("status").asString());
        assertEquals("首发已取消", cancelled.path("product").path("progress").asString());
        assertEquals("CANCELLED", nodeStatus(cancelled, "basic"));
        assertFalse(cancelled.path("canCancel").asBoolean());
        assertTrue(cancelled.path("task").isNull());
        assertTrue(data(getJson(path + "/skus", viewer)).isEmpty());
    }

    @Test
    void withdrawnPriceChangeRetainsActivePriceAndReleasesSku() throws Exception {
        String operator = login("pcl_operator", PASSWORD);
        String finance = login("pcl_finance", PASSWORD);
        String viewer = login("pcl_viewer", PASSWORD);
        String path = seeded("UAT-PCL-SALE", viewer);
        String otherPath = seeded("UAT-PCL-DELIST", viewer);
        var operations = path + "/operations";
        var original = data(getJson(path + "/skus", viewer)).get(0);
        String skuId = original.path("id").asString();
        String foreignSkuId = data(getJson(otherPath + "/skus", viewer)).get(0).path("id").asString();
        var input = map("requestKey", "cancel-reprice", "actionCode", "reprice", "skuId", foreignSkuId,
                "reason", "申请调价", "fields", map("pcl_next_price", "85.00"));
        body(postJson(operations, operator, input), 400);
        input.put("skuId", skuId);
        input.put("actionCode", "unknown");
        body(postJson(operations, operator, input), 400);
        input.put("actionCode", "reprice");

        var started = data(postJson(operations, operator, input));
        assertEquals(started, data(postJson(operations, operator, input)));
        var conflicting = new LinkedHashMap<>(input);
        conflicting.put("reason", "其他申请原因");
        body(postJson(operations, operator, conflicting), 409);
        String operationId = started.path("id").asString();
        String operation = operations + "/" + operationId;
        var review = data(getJson(operation, finance));
        data(postJson(path + "/lifecycle/actions/submit?operationId=" + operationId, finance,
                submission(review, "cancel-reprice-review", map("pcl_next_price", "86.00"))));
        assertFalse(entry(data(getJson(path + "/skus", viewer)), "id", skuId).path("availableForReprice").asBoolean());

        cancel(data(getJson(operation, operator)), operator, "cancel-reprice-flow");
        delivery.poll();

        var cancelled = entry(data(getJson(operations, viewer)).path("pageData"), "id", operationId);
        assertEquals("CANCELLED", cancelled.path("status").asString());
        assertEquals(original, entry(data(getJson(path + "/skus", viewer)), "id", skuId));
    }

    private String create(String requestKey, String operator) throws Exception {
        var created = data(postJson(API, operator,
                map("requestKey", requestKey, "name", "待审批商品", "category", "验收分类", "unit", "件")));
        return API + "/" + created.path("id").asString();
    }

    private String seeded(String code, String viewer) throws Exception {
        var product = entry(data(getJson(API, viewer)).path("pageData"), "code", code);
        return API + "/" + product.path("id").asString();
    }

    private JsonNode lifecycle(String path, String actor, String node) throws Exception {
        return data(getJson(path + "/lifecycle", actor, "nodeKey", node));
    }

    private void submit(String path, String actor, String node, String key, Map<String, Object> fields) throws Exception {
        var current = lifecycle(path, actor, node);
        data(postJson(path + "/lifecycle/actions/submit", actor, submission(current, key, fields)));
    }

    private Map<String, Object> submission(JsonNode lifecycle, String key, Map<String, Object> fields) {
        var task = lifecycle.path("task");
        assertFalse(task.isNull(), key);
        return map("requestKey", key, "version", task.path("version").asLong(), "todoId", task.path("todoId").asString(),
                "fields", fields);
    }

    private void cancel(JsonNode lifecycle, String actor, String key) throws Exception {
        String path = "/workflow/instances/" + lifecycle.path("flowInstanceId").asString() + "/actions/cancel";
        data(postJson(path, actor, map("requestKey", key, "version", lifecycle.path("flowVersion").asLong(),
                "reason", "撤销审批申请")));
    }

    private Map<String, Object> price(String skuKey, String amount) {
        return map("skuKey", skuKey, "priceType", "RETAIL", "currency", "CNY", "amount", amount);
    }

    private static String nodeStatus(JsonNode lifecycle, String key) {
        return entry(lifecycle.path("nodes"), "key", key).path("status").asString();
    }

    private static JsonNode entry(JsonNode rows, String field, String value) {
        return rows.valueStream().filter(row -> value.equals(row.path(field).asString())).findFirst().orElseThrow();
    }

    private static void assertSku(JsonNode skus, String code, String specification, String unit, String amount) {
        var sku = entry(skus, "code", code);
        assertEquals(specification, sku.path("specification").asString());
        assertEquals(unit, sku.path("unit").asString());
        assertEquals("ACTIVE", sku.path("status").asString());
        assertTrue(sku.path("availableForReprice").asBoolean());
        var prices = sku.path("prices");
        assertEquals(1, prices.size());
        var price = entry(prices, "priceType", "RETAIL");
        assertEquals("CNY", price.path("currency").asString());
        assertEquals(amount, price.path("amount").asString());
        assertTrue(price.path("validTo").isNull());
    }
}
