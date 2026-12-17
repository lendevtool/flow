package me.lendev.flow.param;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.*;

import java.sql.Connection;
import java.sql.DriverManager;
import java.util.ArrayList;
import java.util.List;

import me.lendev.flow.support.MysqlSandbox;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.jdbc.datasource.init.ScriptStatementFailedException;
import org.springframework.jdbc.datasource.init.ScriptUtils;

/**
 * 对照 MySQL 和 H2 全量建库脚本，校验表结构与权限树。
 */
@EnabledIfEnvironmentVariable(named = "RUN_FLOW_OPTIMIZATION_IT", matches = "true")
class MysqlSchemaParityIT {
    @Test
    void freshScriptsCreateMatchingColumnsAndPermissionTrees() throws Exception {
        try (var mysql = MysqlSandbox.open();
             var h2 = DriverManager.getConnection("jdbc:h2:mem:;MODE=MySQL;DATABASE_TO_LOWER=TRUE")) {
            MysqlSandbox.schema(mysql);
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
            MysqlSandbox.schema(mysql);
            var db = jdbc(mysql);
            db.update("UPDATE permission SET name = '自定义菜单' WHERE code = 'SysMgt'");
            assertThrows(ScriptStatementFailedException.class, () -> MysqlSandbox.schema(mysql));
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

    private static JdbcTemplate jdbc(Connection connection) {
        return new JdbcTemplate(new SingleConnectionDataSource(connection, true));
    }
}
