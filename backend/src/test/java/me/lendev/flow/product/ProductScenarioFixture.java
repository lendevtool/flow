package me.lendev.flow.product;

import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.jdbc.Sql;

/** 在存量商品之外，按正常办理顺序生成待办、操作记录和审批历史。 */
@Sql({"/db/fixture/product/configuration.sql", "/db/fixture/product/scenarios.sql"})
public abstract class ProductScenarioFixture extends ProductConfigurationFixture {
    private static final String PRODUCTS = "/workbench/products";

    @Autowired
    private JdbcTemplate jdbc;

    @BeforeEach
    void startScenarios() throws Exception {
        String operator = login("pcl_operator", PASSWORD);
        String qa = login("pcl_qa", PASSWORD);
        launch(operator, "UAT-PCL-NEW");
        String path = launch(operator, "UAT-PCL-QA");
        advance(path, operator, "basic", "basic-fill", map("pcl_name", "包装待审商品"));
        advance(path, qa, "basic", "basic-review", Map.of());
        advance(path, operator, "pack", "pack-fill", map("pcl_package_type", "纸箱", "pcl_transport_conditions", "常温"));

        var productId = jdbc.queryForObject("SELECT id FROM wb_product WHERE code='UAT-PCL-PRICE'", Long.class);
        var skuId = jdbc.queryForObject("SELECT id FROM wb_product_sku WHERE product_id=?", String.class, productId);
        data(postJson(PRODUCTS + "/" + productId + "/operations", operator, map("requestKey", "fixture-reprice",
                "actionCode", "reprice", "skuId", skuId, "reason", "调整零售价", "fields", map("pcl_next_price", "75.00"))));
    }

    private String launch(String operator, String code) throws Exception {
        var product = data(postJson(PRODUCTS, operator, map("requestKey", code, "name", code, "unit", "件")));
        long id = product.path("id").asLong();
        jdbc.update("UPDATE wb_product SET code=? WHERE id=?", code, id);
        return PRODUCTS + "/" + id + "/lifecycle";
    }

    private void advance(String path, String actor, String node, String key, Map<String, Object> fields) throws Exception {
        var task = data(getJson(path, actor, "nodeKey", node)).path("task");
        data(postJson(path + "/actions/submit", actor, map("requestKey", "fixture-" + key,
                "version", task.path("version").asLong(), "todoId", task.path("todoId").asString(), "fields", fields)));
    }
}
