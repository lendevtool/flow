package me.lendev.flow.param;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.sql.Connection;

import me.lendev.flow.support.MysqlSandbox;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 在一次性 MySQL 库中重跑与 H2 相同的业务及持久化断言。
 */
@EnabledIfEnvironmentVariable(named = "RUN_FLOW_OPTIMIZATION_IT", matches = "true")
@ContextConfiguration(initializers = MysqlSandbox.class)
class MysqlOptimizationIT extends EditRevisionApiTest {
    @Autowired
    private PlatformTransactionManager manager;
    @Autowired
    private JdbcTemplate jdbc;

    @Override
    int editRounds() {
        return MysqlSandbox.rounds();
    }

    /**
     * 通过 Flex 实际数据源核对新事务、加入事务和挂起后恢复的连接隔离级别。
     */
    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    void isolationIsAppliedOnlyOnNewConnections() {
        var outer = new TransactionTemplate(manager);
        outer.setIsolationLevel(Connection.TRANSACTION_READ_COMMITTED);
        var nested = new TransactionTemplate(manager);
        nested.setIsolationLevel(Connection.TRANSACTION_REPEATABLE_READ);
        var standalone = new TransactionTemplate(manager);
        standalone.setPropagationBehavior(Propagation.REQUIRES_NEW.value());
        standalone.setIsolationLevel(Connection.TRANSACTION_REPEATABLE_READ);
        outer.executeWithoutResult(status -> {
            assertIsolation("READ-COMMITTED");
            nested.executeWithoutResult(child -> assertIsolation("READ-COMMITTED"));
            standalone.executeWithoutResult(child -> assertIsolation("REPEATABLE-READ"));
            assertIsolation("READ-COMMITTED");
        });
        new TransactionTemplate(manager).executeWithoutResult(status -> assertIsolation("REPEATABLE-READ"));
    }

    private void assertIsolation(String level) {
        assertEquals(level, jdbc.queryForObject("SELECT @@session.transaction_isolation", String.class));
    }

    @Override
    String freshRevisionMetadata(String h2Query) {
        return """
                SELECT UPPER(data_type), is_nullable, column_default, column_comment FROM information_schema.columns
                WHERE table_schema=DATABASE() AND table_name=? AND column_name='editRevision'
                """;
    }
}
