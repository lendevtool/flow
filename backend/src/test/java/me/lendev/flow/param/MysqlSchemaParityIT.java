package me.lendev.flow.param;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.*;

import java.sql.Connection;
import java.sql.DriverManager;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import me.lendev.flow.support.MysqlSandbox;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.jdbc.datasource.init.ScriptStatementFailedException;
import org.springframework.jdbc.datasource.init.ScriptUtils;

/**
 * 将评审版本迁移到候选版本，对照完整 MySQL 建库和 H2 测试库的编辑版本语义。
 */
@EnabledIfEnvironmentVariable(named = "RUN_FLOW_OPTIMIZATION_IT", matches = "true")
class MysqlSchemaParityIT {
    private static final String TABLES = " AND table_name IN ('sys_param_group','sys_param_item','sys_field_definition')";
    private static final List<String> METADATA = List.of(
            "SELECT table_name,column_name,column_type,is_nullable,column_default,extra,column_comment,collation_name"
                    + " FROM information_schema.columns WHERE table_schema=DATABASE()" + TABLES
                    + " ORDER BY table_name,ordinal_position",
            "SELECT table_name,index_name,non_unique,seq_in_index,column_name,sub_part,index_type,collation"
                    + " FROM information_schema.statistics WHERE table_schema=DATABASE()" + TABLES
                    + " ORDER BY table_name,index_name,seq_in_index",
            "SELECT table_name,constraint_name,constraint_type FROM information_schema.table_constraints"
                    + " WHERE table_schema=DATABASE()" + TABLES + " ORDER BY table_name,constraint_name");

    @Test
    void freshScriptsCreateMatchingColumnsAndPermissionTrees() throws Exception {
        try (var mysql = MysqlSandbox.open();
             var h2 = DriverManager.getConnection("jdbc:h2:mem:;MODE=MySQL;DATABASE_TO_LOWER=TRUE")) {
            MysqlSandbox.schema(mysql, false);
            ScriptUtils.executeSqlScript(h2, new ClassPathResource("db/h2.sql"));
            String columns = """
                    SELECT LOWER(table_name), LOWER(column_name), is_nullable
                    FROM information_schema.columns WHERE table_schema =
                    """;
            assertThat(rows(h2, columns + "'public'")).containsExactlyInAnyOrderElementsOf(rows(mysql, columns + "DATABASE()"));
            String permissions = """
                    SELECT p.code, parent.code, p.name, p.nameEn, p.type, p.path, p.redirect, p.icon, p.component,
                           p.layout, p.keepAlive, p.method, p.description, p.`show`, p.enable, p.`order`
                    FROM permission p LEFT JOIN permission parent ON parent.id = p.parentId
                    """;
            assertThat(rows(h2, permissions)).containsExactlyInAnyOrderElementsOf(rows(mysql, permissions));
        }
    }

    @Test
    void rerunningMysqlScriptStopsBeforeChangingExistingData() throws Exception {
        try (var mysql = MysqlSandbox.open()) {
            MysqlSandbox.schema(mysql, false);
            var db = jdbc(mysql);
            db.update("UPDATE permission SET name = '自定义菜单' WHERE code = 'SysMgt'");
            assertThrows(ScriptStatementFailedException.class, () -> MysqlSandbox.schema(mysql, false));
            assertEquals("自定义菜单", db.queryForObject("SELECT name FROM permission WHERE code = 'SysMgt'", String.class));
        }
    }

    private static List<List<String>> rows(Connection db, String sql) {
        return jdbc(db).query(sql, (rs, row) -> {
            List<String> values = new ArrayList<>();
            for (int i = 1; i <= rs.getMetaData().getColumnCount(); i++) {
                values.add(rs.getString(i));
            }
            return values;
        });
    }

    @Test
    void upgradePreservesChineseJsonNullsTimestampsAndCacheGeneration() throws Exception {
        try (var fresh = MysqlSandbox.open(); var old = MysqlSandbox.open();
             var h2 = DriverManager.getConnection("jdbc:h2:mem:parity;MODE=MySQL;DATABASE_TO_LOWER=TRUE")) {
            MysqlSandbox.schema(fresh, false);
            MysqlSandbox.schema(old, true);
            ScriptUtils.executeSqlScript(h2, new ClassPathResource("db/h2.sql"));
            var upgraded = jdbc(old);
            upgraded.update("""
                    INSERT INTO sys_param_group (code,name,nameEn,version,fieldConfig)
                    VALUES ('opt_group','旧分类',NULL,42,'{"label":"中文"}')
                    """);
            upgraded.update("""
                    INSERT INTO sys_param_item(groupId,code,name,nameEn,extra)
                    SELECT id,'opt_item','旧明细','Item','{"key":null}' FROM sys_param_group WHERE code='opt_group'
                    """);
            upgraded.update("""
                    INSERT INTO sys_field_definition(code,name,nameEn,dataType,defaultValue)
                    VALUES ('opt_field','旧字段','Field','TEXT',JSON_QUOTE('中文'))
                    """);
            var prior = snapshot(upgraded);
            long start = System.nanoTime();
            MysqlSandbox.migrate(old);
            System.out.printf("MYSQL_MIGRATION elapsedMs=%d%n", (System.nanoTime() - start) / 1_000_000);
            assertEquals(prior, snapshot(upgraded));
            for (String sql : METADATA) {
                var expected = jdbc(fresh).queryForList(sql);
                assertFalse(expected.isEmpty());
                assertEquals(expected, upgraded.queryForList(sql));
            }
            for (String table : List.of("sys_param_group", "sys_param_item", "sys_field_definition")) {
                assertEquals(0, upgraded.queryForObject("SELECT COUNT(*) FROM " + table
                        + " WHERE editRevision IS NULL OR editRevision<>0", Integer.class));
                var mysql = upgraded.queryForMap("""
                        SELECT UPPER(data_type) AS kind,is_nullable,column_default,column_comment AS note
                        FROM information_schema.columns WHERE table_schema=DATABASE()
                        AND table_name=? AND column_name='editRevision'
                        """, table);
                var test = jdbc(h2).queryForMap("""
                        SELECT UPPER(data_type) AS kind,is_nullable,column_default,remarks AS note
                        FROM information_schema.columns WHERE table_name=? AND column_name='editrevision'
                        """, table);
                for (String key : List.of("kind", "is_nullable", "column_default", "note")) {
                    assertEquals(test.get(key), mysql.get(key), table + "." + key);
                }
            }
        }
    }

    private static JdbcTemplate jdbc(Connection connection) {
        return new JdbcTemplate(new SingleConnectionDataSource(connection, true));
    }

    private static List<Map<String, Object>> snapshot(JdbcTemplate db) {
        return List.of(
                db.queryForMap("SELECT name,nameEn,version,fieldConfig,createdAt,updatedAt FROM sys_param_group WHERE code='opt_group'"),
                db.queryForMap("SELECT name,nameEn,extra,createdAt,updatedAt FROM sys_param_item WHERE code='opt_item'"),
                db.queryForMap("SELECT name,nameEn,defaultValue,createdAt,updatedAt FROM sys_field_definition WHERE code='opt_field'"));
    }
}
