package me.lendev.flow.support;

import static org.junit.jupiter.api.Assertions.*;

import java.sql.DriverManager;

import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.jdbc.datasource.init.ScriptUtils;

/**
 * 验证单个 H2 脚本即可支持审计启动校验和首次管理员引导。
 */
class FreshSchemaTest {

    @Test
    void initializesAuditAndBootstrapResourcesWithoutTestFixtures() throws Exception {
        try (var connection = DriverManager.getConnection("jdbc:h2:mem:;MODE=MySQL;DATABASE_TO_LOWER=TRUE")) {
            ScriptUtils.executeSqlScript(connection, new ClassPathResource("db/h2.sql"));
            var db = new JdbcTemplate(new SingleConnectionDataSource(connection, true));
            assertTrue(db.queryForList("""
                    SELECT id FROM sys_audit_outbox WHERE 1 = 0
                    UNION ALL SELECT id FROM sys_operation_log WHERE 1 = 0
                    UNION ALL SELECT id FROM sys_operation_change WHERE 1 = 0
                    """).isEmpty());
            assertEquals(4, db.queryForObject("""
                    SELECT COUNT(*) FROM permission WHERE enable = 1
                    AND code IN ('AuditView', 'AuditDetail', 'AuditExport', 'AuditRetry')
                    """, Integer.class));
            assertEquals(1, db.queryForObject(
                    "SELECT COUNT(*) FROM role WHERE code = 'SUPER_ADMIN' AND enable = 1", Integer.class));
            assertEquals(0, db.queryForObject("SELECT COUNT(*) FROM `user`", Integer.class));
        }
    }
}
