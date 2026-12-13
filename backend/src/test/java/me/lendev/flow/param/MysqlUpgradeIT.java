package me.lendev.flow.param;

import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.test.context.TestPropertySource;

/**
 * 从旧库增量升级后执行与全量建库相同的编辑、排序和缓存断言。
 */
@EnabledIfEnvironmentVariable(named = "RUN_FLOW_OPTIMIZATION_IT", matches = "true")
@TestPropertySource(properties = "flow.it.upgrade=true")
class MysqlUpgradeIT extends MysqlOptimizationIT {
}
