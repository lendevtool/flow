package me.lendev.flow.workbench.flow;

import static org.junit.jupiter.api.Assertions.*;

import java.math.BigDecimal;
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
import tools.jackson.databind.node.ObjectNode;

@Transactional(propagation = Propagation.NOT_SUPPORTED)
@TestPropertySource(properties = {
        "spring.datasource.url=jdbc:h2:mem:product_lifecycle_uat;MODE=MySQL;DATABASE_TO_LOWER=TRUE",
        "workflow.business.delivery.poll-ms=600000"
})
@Sql({"/db/seed/product-lifecycle-uat-01-configuration.sql", "/db/seed/product-lifecycle-uat-02-scenarios.sql"})
class ProductLifecycleUatTest extends ApiTestBase {

    private static final String API = "/workbench/products";
    private static final String PASSWORD = "PclUat!2026";

    @Autowired
    WorkflowBusinessDeliveryWorker delivery;

    @Test
    void seededAccountsCanReadAndAdvanceTheirOwnScenarios() throws Exception {
        String operator = login("pcl_operator", PASSWORD);
        String qa = login("pcl_qa", PASSWORD);
        String finance = login("pcl_finance", PASSWORD);
        String owner = login("pcl_owner", PASSWORD);
        String manager = login("pcl_config", PASSWORD);
        String viewer = login("pcl_viewer", PASSWORD);
        String denied = login("pcl_denied", PASSWORD);
        code(getJson(API, denied), 11003);

        var list = data(getJson(API, viewer));
        assertEquals(6, list.path("total").asInt());
        assertEquals("DELISTED", product(list, "UAT-PCL-CLOSED").path("status").asString());
        String configApi = "/workbench/product-lifecycle-definitions";
        var existingConfig = data(getJson(configApi, manager)).path("pageData").get(0);
        assertEquals("PUBLISHED", existingConfig.path("status").asString());
        code(getJson("/workflow/definitions", manager), 11003);

        returnPackagingToOperator(list, qa, operator, viewer);

        var input = map("requestKey", "uat-create", "name", "接口验收新商品", "category", "验收分类", "unit", "件");
        var created = data(postJson(API, operator, input));
        assertEquals(created.path("id"), data(postJson(API, operator, input)).path("id"));
        assertEquals("PENDING_LIST", created.path("status").asString());

        String priceProduct = product(list, "UAT-PCL-PRICE").path("id").asString();
        var priceReview = lifecycle(priceProduct, finance, "reprice");
        assertPrice(priceProduct, viewer, "69.00");
        String submission = API + "/" + priceProduct + "/lifecycle/actions/submit";
        var financeTask = priceReview.path("task");
        var priceInput = map("requestKey", "uat-finance", "version", financeTask.path("version").asLong(),
                "todoId", financeTask.path("todoId").asString(), "fields", Map.of());
        data(postJson(submission, finance, priceInput));
        data(postJson(submission, finance, priceInput));
        var priceFinal = lifecycle(priceProduct, owner, "reprice");
        assertPriceRoles(list, lifecycle(priceProduct, viewer, "reprice"));
        approve(priceFinal, owner, "uat-price-final");
        assertPrice(priceProduct, viewer, "69.00");
        delivery.poll();
        assertPrice(priceProduct, viewer, "75.00");
        assertEquals("运维", product(data(getJson(API, viewer)), "UAT-PCL-PRICE").path("progress").asString());

        String saleProduct = product(list, "UAT-PCL-SALE").path("id").asString();
        var saleSkus = data(getJson(API + "/" + saleProduct + "/skus", operator));
        String saleOperations = API + "/" + saleProduct + "/operations";
        var reprice = map("requestKey", "uat-sale-std", "actionCode", "reprice", "skuId", saleSkus.get(0).path("id").asString(),
                "reason", "并行调价", "fields", map("pcl_next_price", "95.00"));
        data(postJson(saleOperations, operator, reprice));
        assertTrue(lifecycle(saleProduct, operator, "reprice").path("canStartOperation").asBoolean());
        assertFalse(lifecycle(saleProduct, operator, "delist").path("canStartOperation").asBoolean());
        reprice.put("requestKey", "uat-sale-duplicate-sku");
        body(postJson(saleOperations, operator, reprice), 409);
        reprice.put("requestKey", "uat-sale-distinct-sku");
        reprice.put("skuId", saleSkus.get(1).path("id").asString());
        data(postJson(saleOperations, operator, reprice));
        assertParallelRoles(saleProduct, saleOperations, finance, viewer);

        String delistProduct = product(list, "UAT-PCL-DELIST").path("id").asString();
        var delistRequest = map("requestKey", "uat-delist", "actionCode", "delist", "reason", "验收下架", "confirmed", true);
        String operations = API + "/" + delistProduct + "/operations";
        data(postJson(operations, operator, delistRequest));
        assertEquals("LISTED", lifecycle(delistProduct, viewer, "delist").path("product").path("status").asString());
        approve(lifecycle(delistProduct, owner, "delist"), owner, "uat-delist-final");
        assertEquals("LISTED", lifecycle(delistProduct, viewer, "delist").path("product").path("status").asString());
        delivery.poll();
        var delisted = lifecycle(delistProduct, viewer, "delist");
        assertEquals("DELISTED", delisted.path("product").path("status").asString());
        assertFalse(delisted.path("canStartOperation").asBoolean());
        delistRequest.put("requestKey", "uat-delist-again");
        body(postJson(operations, operator, delistRequest), 409);

        var newNodes = existingConfig.path("nodes").deepCopy();
        ((ObjectNode) newNodes.get(0)).put("title", "商品准备新修订");
        var newOperations = existingConfig.path("operations").deepCopy();
        ((ObjectNode) newOperations.get(0)).put("order", 2);
        ((ObjectNode) newOperations.get(1)).put("order", 1);
        var draft = data(postJson(configApi, manager, map("code", existingConfig.path("code").asString(),
                "name", "接口验收配置", "nodes", newNodes, "operations", newOperations)));
        var published = data(postJson(configApi + "/" + draft.path("id").asString() + "/publish", manager,
                map("version", draft.path("version").asLong())));
        assertEquals("PUBLISHED", published.path("status").asString());
        var oldLaunch = lifecycle(created.path("id").asString(), viewer, "basic");
        assertTrue(oldLaunch.path("nodes").valueStream().noneMatch(row -> "商品准备新修订".equals(row.path("title").asString())));
        input.put("requestKey", "uat-create-current-version");
        var afterPublish = data(postJson(API, operator, input));
        var newLaunch = lifecycle(afterPublish.path("id").asString(), viewer, "basic");
        assertTrue(newLaunch.path("nodes").valueStream().anyMatch(row -> "商品准备新修订".equals(row.path("title").asString())));

        String admin = loginAsAdmin();
        var launchTemplate = data(getJson("/workflow/instances/" + newLaunch.path("flowInstanceId").asString(), admin)).path("definition");
        body(postJson("/workflow/definitions/" + launchTemplate.path("id").asString() + "/retire", admin,
                map("version", launchTemplate.path("version").asLong())), 400);
        delivery.poll();
        assertPrice(priceProduct, viewer, "75.00");
    }

    private void returnPackagingToOperator(JsonNode list, String qa, String operator, String viewer) throws Exception {
        String qaProduct = product(list, "UAT-PCL-QA").path("id").asString();
        var review = lifecycle(qaProduct, qa, "pack");
        assertEquals(List.of("pack_fill"), review.path("task").path("rejectTargets").valueStream().map(JsonNode::asString).toList());
        assertLaunchRole(list, lifecycle(qaProduct, viewer, "pack"));
        var task = review.path("task");
        String rejectPath = "/workflow/instances/" + review.path("flowInstanceId").asString() + "/actions/reject";
        body(postJson(rejectPath, qa, map("requestKey", "uat-cross-node", "version", task.path("version").asLong(),
                "todoId", task.path("todoId").asLong(), "targetNodeKey", "basic_fill", "reason", "回到上一业务节点")), 409);
        data(postJson(rejectPath, qa, map("requestKey", "uat-within-node", "version", task.path("version").asLong(),
                "todoId", task.path("todoId").asLong(), "reason", "更新包装资料")));
        assertFalse(lifecycle(qaProduct, operator, "pack").path("task").isNull());
        assertEquals(List.of("商品验收运营"), currentRoles(lifecycle(qaProduct, viewer, "pack"), "pack"));
    }

    private static void assertLaunchRole(JsonNode list, JsonNode view) {
        assertTrue(view.path("task").isNull());
        assertEquals("包装资料 · 包装质控 · 商品验收质控", product(list, "UAT-PCL-QA").path("progress").asString());
        assertEquals(List.of("商品验收质控"), currentRoles(view, "prepare"));
        assertEquals(List.of("商品验收质控"), currentRoles(view, "pack"));
        assertTrue(currentRoles(view, "basic").isEmpty());
        assertHistoryStep(view, "basic_review", "基础资料复核", "商品验收质控");
        var started = view.path("history").valueStream().filter(row -> "STARTED".equals(row.path("type").asString())).findFirst().orElseThrow();
        assertTrue(started.path("stepTitle").isNull());
        assertTrue(started.path("roleName").isNull());
    }

    private static void assertPriceRoles(JsonNode list, JsonNode view) {
        assertEquals("修改定价 · 运维中 · 商品验收财务", product(list, "UAT-PCL-PRICE").path("progress").asString());
        assertEquals(List.of("商品验收负责人"), currentRoles(view, "operation_group"));
        assertEquals(List.of("商品验收负责人"), currentRoles(view, "reprice"));
        assertEquals("商品验收负责人", view.path("operations").get(0).path("currentRoleName").asString());
        assertHistoryStep(view, "reprice_review", "财务审批", "商品验收财务");
    }

    private static void assertHistoryStep(JsonNode view, String key, String title, String role) {
        var item = view.path("history").valueStream().filter(row -> key.equals(row.path("nodeKey").asString())).findFirst().orElseThrow();
        assertEquals(title, item.path("stepTitle").asString());
        assertEquals(role, item.path("roleName").asString());
    }

    private void assertParallelRoles(String productId, String operations, String finance, String viewer) throws Exception {
        var requests = data(getJson(operations, viewer));
        assertEquals(2, requests.path("total").asInt());
        String id = requests.path("pageData").get(0).path("id").asString();
        var first = data(getJson(API + "/" + productId + "/lifecycle", finance, "operationId", id));
        approve(first, finance, "uat-parallel-finance");
        var roles = currentRoles(lifecycle(productId, viewer, "reprice"), "reprice");
        assertEquals(2, roles.size());
        assertTrue(roles.containsAll(List.of("商品验收财务", "商品验收负责人")));
    }

    private static List<String> currentRoles(JsonNode lifecycle, String key) {
        return lifecycle.path("nodes").valueStream().filter(row -> key.equals(row.path("key").asString())).findFirst()
                .orElseThrow().path("currentRoleNames").valueStream().map(JsonNode::asString).toList();
    }

    private static JsonNode product(JsonNode list, String code) {
        return list.path("pageData").valueStream().filter(row -> code.equals(row.path("code").asString())).findFirst().orElseThrow();
    }

    private JsonNode lifecycle(String id, String token, String nodeKey) throws Exception {
        return data(getJson(API + "/" + id + "/lifecycle", token, "nodeKey", nodeKey));
    }

    private void approve(JsonNode lifecycle, String token, String key) throws Exception {
        var task = lifecycle.path("task");
        assertFalse(task.isNull(), key);
        data(postJson("/workflow/instances/" + lifecycle.path("flowInstanceId").asString() + "/actions/submit", token,
                map("requestKey", key, "version", task.path("version").asLong(), "todoId", task.path("todoId").asLong(), "fields", Map.of())));
    }

    private void assertPrice(String productId, String token, String amount) throws Exception {
        var skus = data(getJson(API + "/" + productId + "/skus", token));
        var price = skus.get(0).path("prices").valueStream().findFirst().orElseThrow();
        assertEquals(0, new BigDecimal(amount).compareTo(new BigDecimal(price.path("amount").asString())));
    }
}
