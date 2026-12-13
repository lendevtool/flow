package me.lendev.flow.workbench.flow;

import static org.junit.jupiter.api.Assertions.*;

import java.sql.SQLException;

import jakarta.servlet.ServletException;
import me.lendev.flow.support.MysqlSandbox;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.core.NestedExceptionUtils;
import org.springframework.test.context.ContextConfiguration;

/**
 * 在一次性 MySQL 库中重跑与 H2 相同的业务及持久化断言。
 */
@EnabledIfEnvironmentVariable(named = "RUN_FLOW_OPTIMIZATION_IT", matches = "true")
@ContextConfiguration(initializers = MysqlSandbox.class)
class MysqlForwardIT extends WorkflowForwardConcurrencyTest {
    @Override
    int overlapRounds() {
        return MysqlSandbox.rounds();
    }

    /**
     * Connector/J 将 CHECK 违规作为 HY000 传出，不能套用 H2 的完整性约束映射。
     */
    @Override
    void rejectMailWrite(String path, String token, Object input) {
        var failure = assertThrows(ServletException.class,
                () -> postJson(path, token, input));
        var cause = NestedExceptionUtils.getMostSpecificCause(failure);
        var sql = assertInstanceOf(SQLException.class, cause);
        assertEquals(3819, sql.getErrorCode());
    }
}
