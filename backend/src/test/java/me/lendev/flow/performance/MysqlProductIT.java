package me.lendev.flow.performance;

import me.lendev.flow.support.MysqlSandbox;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.test.context.ContextConfiguration;

/**
 * 在一次性 MySQL 库中重跑与 H2 相同的业务及持久化断言。
 */
@EnabledIfEnvironmentVariable(named = "RUN_FLOW_OPTIMIZATION_IT", matches = "true")
@ContextConfiguration(initializers = MysqlSandbox.class)
class MysqlProductIT extends ProductCreateConcurrencyTest {
}
