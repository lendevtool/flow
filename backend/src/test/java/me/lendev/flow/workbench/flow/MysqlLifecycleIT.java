package me.lendev.flow.workbench.flow;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import java.util.stream.Stream;

import me.lendev.flow.support.ConcurrentPair;
import me.lendev.flow.support.MysqlSandbox;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ContextConfiguration;

/**
 * 在一次性 MySQL 库中重跑与 H2 相同的业务及持久化断言。
 */
@EnabledIfEnvironmentVariable(named = "RUN_FLOW_OPTIMIZATION_IT", matches = "true")
@ContextConfiguration(initializers = MysqlSandbox.class)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
class MysqlLifecycleIT extends ProductLifecycleUatTest {
    @Autowired
    private JdbcTemplate jdbc;

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void sameSkuCannotStartTwoPriceChanges(boolean concurrent) throws Exception {
        compete(false, concurrent);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void delistingAndPriceChangeAreExclusive(boolean concurrent) throws Exception {
        compete(true, concurrent);
    }

    private void compete(boolean delist, boolean concurrent) throws Exception {
        String token = login("pcl_operator", "PclUat!2026");
        String root = "/workbench/products/";
        long id = jdbc.queryForObject("SELECT id FROM wb_product WHERE code='UAT-PCL-SALE'", Long.class);
        String sku = data(getJson(root + id + "/skus", token)).get(0).path("id").asString();
        String url = root + id + "/operations";
        var a = map("requestKey", "price-left", "actionCode", "reprice", "skuId", sku,
                "reason", "调价", "fields", map("pcl_next_price", "95.00"));
        var b = delist ? map("requestKey", "price-right", "actionCode", "delist", "reason", "下架", "confirmed", true)
                : map("requestKey", "price-right", "actionCode", "reprice", "skuId", sku,
                "reason", "调价", "fields", map("pcl_next_price", "96.00"));
        var result = concurrent
                ? ConcurrentPair.run(() -> postJson(url, token, a), () -> postJson(url, token, b))
                : new ConcurrentPair<>(postJson(url, token, a), postJson(url, token, b));
        int left = result.left().andReturn().getResponse().getStatus();
        int right = result.right().andReturn().getResponse().getStatus();
        if (!concurrent) assertEquals(200, left);
        assertEquals(List.of(200, 409), Stream.of(left, right).sorted().toList());
        data(left == 200 ? result.left() : result.right());
        assertEquals(1, jdbc.queryForObject("""
                SELECT COUNT(*) FROM wb_product_operation
                WHERE product_id=? AND request_key IN ('price-left','price-right')
                """, Integer.class, id));
    }
}
