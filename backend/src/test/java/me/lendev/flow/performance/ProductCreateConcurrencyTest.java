package me.lendev.flow.performance;

import static org.junit.jupiter.api.Assertions.*;

import java.sql.Statement;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import me.lendev.flow.support.ApiTestBase;
import org.apache.ibatis.executor.statement.StatementHandler;
import org.apache.ibatis.plugin.Interceptor;
import org.apache.ibatis.plugin.Intercepts;
import org.apache.ibatis.plugin.Invocation;
import org.apache.ibatis.plugin.Signature;
import org.apache.ibatis.session.ResultHandler;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 在独立数据库并发提交创建、重放及配置发布，逐一核对商品和首发流程所绑定的修订。
 */
@Import(ProductCreateConcurrencyTest.LockTimings.class)
@TestPropertySource(properties = {
        "spring.datasource.url=jdbc:h2:mem:product_create_budget;MODE=MySQL;DATABASE_TO_LOWER=TRUE;LOCK_TIMEOUT=5000",
        "workflow.business.delivery.enabled=false", "document.cleanup.enabled=false"
})
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@Sql("/db/seed/product-lifecycle-uat-01-configuration.sql")
@DirtiesContext
class ProductCreateConcurrencyTest extends ApiTestBase {
    private static final String PRODUCTS = "/workbench/products";
    private static final String CONFIGS = "/workbench/product-lifecycle-definitions";

    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private SqlProbe probe;
    @Autowired
    private LockTimings timings;

    @Test
    void concurrentCreationKeepsOneFlowPerKeyAndReadsProgressInBatches() throws Exception {
        String manager = login("pcl_config", "PclUat!2026");
        String operator = login("pcl_operator", "PclUat!2026");
        var original = data(getJson(CONFIGS, manager)).path("pageData").get(0);
        var draft = data(postJson(CONFIGS, manager, map("code", original.path("code").asString(),
                "name", "并发发布", "nodes", original.path("nodes"), "operations", original.path("operations"))));
        long revision = draft.path("id").asLong();
        var gate = new CyclicBarrier(4);
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var first = pool.submit(() -> createAfter(gate, operator, "shared"));
            var replay = pool.submit(() -> createAfter(gate, operator, "shared"));
            var second = pool.submit(() -> createAfter(gate, operator, "other"));
            var publish = pool.submit(() -> {
                gate.await(10, TimeUnit.SECONDS);
                return data(postJson(CONFIGS + "/" + revision + "/publish", manager,
                        map("version", draft.path("version").asLong())));
            });
            long id = first.get(30, TimeUnit.SECONDS);
            assertEquals(id, replay.get(30, TimeUnit.SECONDS));
            assertNotEquals(id, second.get(30, TimeUnit.SECONDS));
            assertEquals("PUBLISHED", publish.get(30, TimeUnit.SECONDS).path("status").asString());
        }
        assertEquals(2, jdbc.queryForObject("SELECT COUNT(*) FROM wb_product", Integer.class));
        assertEquals(2, jdbc.queryForObject("SELECT COUNT(*) FROM wf_instance", Integer.class));
        assertFalse(timings.micros.isEmpty());
        System.out.println("Product configuration locking SELECT durations (us) " + timings.micros);
        body(postJson(PRODUCTS, operator, map("requestKey", "shared", "name", "不同请求")), 409);
        long latest = create(operator, "latest");
        assertEquals(latest, create(operator, "latest"));
        body(postJson(PRODUCTS, operator, map("requestKey", "latest", "name", "不同请求")), 409);
        assertEquals(revision, jdbc.queryForObject("SELECT lifecycle_definition_id FROM wb_product WHERE id=?", Long.class, latest));
        for (int i = 3; i < 100; i++) create(operator, "batch-" + i);
        assertEquals(100, jdbc.queryForObject("""
                SELECT COUNT(*) FROM wb_product p
                JOIN wb_product_lifecycle_definition d ON p.lifecycle_definition_id=d.id
                JOIN wf_instance f ON f.id=p.launch_flow_instance_id AND f.definitionId=d.launch_definition_id
                WHERE f.businessId=CONCAT('',p.id) AND f.businessType='PRODUCT_LAUNCH'
                """, Integer.class));
        String admin = loginAsAdmin();
        data(getJson(PRODUCTS, admin));
        for (int size : List.of(1, 20, 100)) {
            try (var sample = probe.start()) {
                var page = data(getJson(PRODUCTS, admin, "pageSize", size));
                assertEquals(100, page.path("total").asInt());
                assertEquals(size, page.path("pageData").size());
                assertEquals(4, sample.reads("wb_product").size());
                assertEquals(2, sample.reads("wf_").size());
                assertEquals(2, sample.reads("role ").size());
            }
        }
    }

    private long createAfter(CyclicBarrier gate, String operator, String key) throws Exception {
        gate.await(10, TimeUnit.SECONDS);
        return create(operator, key);
    }

    private long create(String operator, String key) throws Exception {
        return data(postJson(PRODUCTS, operator, map("requestKey", key, "name", "并发创建", "category", "验收分类",
                "unit", "件"))).path("id").asLong();
    }

    /**
     * 只记录锁定最新配置的语句执行时间，含数据库执行与等待。
     */
    @Intercepts(@Signature(type = StatementHandler.class, method = "query", args = {Statement.class, ResultHandler.class}))
    static class LockTimings implements Interceptor {
        private final ConcurrentLinkedQueue<Long> micros = new ConcurrentLinkedQueue<>();

        @Override
        public Object intercept(Invocation invocation) throws Throwable {
            var sql = ((StatementHandler) invocation.getTarget()).getBoundSql().getSql().toLowerCase(Locale.ROOT);
            if (!sql.contains("wb_product_lifecycle_definition") || !sql.contains("for update") || !sql.contains("order by")) {
                return invocation.proceed();
            }
            var connection = ((Statement) invocation.getArgs()[0]).getConnection();
            if (sql.contains("published_at") && sql.substring(sql.indexOf("order by")).contains("published_at")
                    && connection.getMetaData().getDatabaseProductName().equals("MySQL")) {
                assertEquals(java.sql.Connection.TRANSACTION_READ_COMMITTED, connection.getTransactionIsolation());
                assertFalse(connection.getAutoCommit());
            }
            if (micros.size() < 3) {
                System.out.printf("PRODUCT_LOCK isolation=%d autoCommit=%s%n",
                        connection.getTransactionIsolation(), connection.getAutoCommit());
            }
            long start = System.nanoTime();
            Object result = invocation.proceed();
            micros.add(TimeUnit.NANOSECONDS.toMicros(System.nanoTime() - start));
            return result;
        }
    }
}
