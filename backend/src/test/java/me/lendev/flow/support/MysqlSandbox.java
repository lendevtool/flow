package me.lendev.flow.support;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import org.springframework.boot.test.util.TestPropertyValues;
import org.springframework.context.ApplicationContextInitializer;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.Resource;
import org.springframework.jdbc.datasource.init.ScriptUtils;

/**
 * 只接受独立启动器的临时实例。在任何初始化 SQL 之前核验实例、库名和空库状态。
 */
public final class MysqlSandbox implements ApplicationContextInitializer<ConfigurableApplicationContext> {
    private static final AtomicInteger NEXT = new AtomicInteger();
    private static final AtomicInteger REDIS = new AtomicInteger();
    private static final String DRIVER = "com.mysql.cj.jdbc.Driver";

    /**
     * 限制显式压力轮次，避免误传参数导致空跑或无界运行。
     */
    public static int rounds() {
        int count = Integer.parseInt(System.getProperty("flow.it.rounds", "100"));
        if (count < 1 || count > 1000) throw new IllegalArgumentException("轮次必须在 1–1000 之间");
        return count;
    }

    private static String required(String name) {
        String value = System.getenv(name);
        if (value == null || value.isBlank()) throw new IllegalStateException("缺少隔离配置 " + name);
        return value;
    }

    /**
     * 分配独占数据库，进程结束后由启动器整体回收。
     */
    public static Connection open() throws SQLException {
        String base = required("FLOW_IT_DB_URL");
        if (!"true".equals(required("RUN_FLOW_OPTIMIZATION_IT"))
                || !base.matches("jdbc:mysql://127\\.0\\.0\\.1:[1-9][0-9]{3,4}/flow_opt_[0-9a-f]{12}")
                || !"flow_it".equals(required("FLOW_IT_DB_USERNAME"))) {
            throw new IllegalStateException("拒绝非临时 MySQL 目标");
        }
        String url = base + "_" + NEXT.getAndIncrement();
        String expected = url.substring(url.lastIndexOf('/') + 1);
        var connection = DriverManager.getConnection(url + "?connectTimeout=5000&socketTimeout=30000",
                "flow_it", required("FLOW_IT_DB_PASSWORD"));
        try (var statement = connection.createStatement();
             var rows = statement.executeQuery("""
                     SELECT DATABASE(), @@server_uuid, @@version, @@transaction_isolation, @@innodb_lock_wait_timeout,
                     (SELECT COUNT(*) FROM information_schema.tables WHERE table_schema=DATABASE())
                     """)) {
            if (!rows.next() || !expected.equals(rows.getString(1))
                    || !UUID.fromString(required("FLOW_IT_SERVER_UUID")).toString().equals(rows.getString(2))
                    || rows.getInt(6) != 0) {
                throw new IllegalStateException("实例不匹配或数据库非空，拒绝初始化");
            }
            System.out.printf("MYSQL_SANDBOX version=%s isolation=%s lockTimeout=%ds%n",
                    rows.getString(3), rows.getString(4), rows.getInt(5));
            return connection;
        } catch (Exception failure) {
            connection.close();
            throw failure;
        }
    }

    /**
     * 在已经核验的空库初始化全量结构或评审版本。
     */
    public static void schema(Connection connection, boolean baseline) throws IOException {
        Resource resource = baseline
                ? new ByteArrayResource(Files.readAllBytes(Path.of(required("FLOW_IT_BASELINE"))))
                : new ClassPathResource("db/mysql.sql");
        ScriptUtils.executeSqlScript(connection, resource);
    }

    /**
     * 只执行评审基线之后的编辑版本增量。
     */
    public static void migrate(Connection db) {
        ScriptUtils.executeSqlScript(db, new ClassPathResource("db/migration/2026-12-12-edit-revision.sql"));
    }

    /**
     * 覆盖继承自 H2 测试的 DataSource，禁止业务库回落及外部 Redis。
     */
    @Override
    public void initialize(ConfigurableApplicationContext context) {
        for (String key : List.of("HOST", "PORT", "DATABASE", "USERNAME", "PASSWORD")) {
            String name = "TEST_REDIS_" + key;
            if (System.getenv(name) != null || System.getProperty(name) != null) {
                throw new IllegalStateException("MySQL 验证要求内嵌 Redis");
            }
        }
        var redis = TestRedis.configuration();
        int database = REDIS.getAndIncrement();
        if (database >= TestRedis.EMBEDDED_DATABASES) throw new IllegalStateException("临时 Redis 库已用尽");
        try (var db = open()) {
            boolean upgrade = context.getEnvironment().getProperty("flow.it.upgrade", Boolean.class, false);
            schema(db, upgrade);
            if (upgrade) migrate(db);
            var fixture = new ClassPathResource("db/test-data.sql");
            String sql = fixture.getContentAsString(java.nio.charset.StandardCharsets.UTF_8)
                    .replace("RANDOM_UUID()", "UUID()");
            ScriptUtils.executeSqlScript(db, new ByteArrayResource(sql.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
            TestPropertyValues.of("spring.sql.init.mode=never", "spring.datasource.driver-class-name=" + DRIVER,
                    "spring.datasource.url=" + db.getMetaData().getURL(), "spring.datasource.username=flow_it",
                    "spring.datasource.password=" + required("FLOW_IT_DB_PASSWORD"),
                    "spring.datasource.hikari.jdbc-url=" + db.getMetaData().getURL(),
                    "spring.data.redis.url=redis://127.0.0.1:" + redis.getPort() + "/" + database,
                    "spring.data.redis.host=127.0.0.1", "spring.data.redis.port=" + redis.getPort(),
                    "spring.data.redis.database=" + database, "spring.data.redis.username=", "spring.data.redis.password=",
                    "workflow.business.delivery.poll-ms=600000", "document.cleanup.enabled=false",
                    "document.generation.samples.enabled=false", "logging.level.root=WARN").applyTo(context);
        } catch (SQLException | IOException failure) {
            throw new IllegalStateException("初始化临时 MySQL 失败", failure);
        }
    }
}
