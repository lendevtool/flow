package me.lendev.flow.pms.controller;

import me.lendev.flow.support.MysqlSandbox;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.test.context.ContextConfiguration;

/**
 * 在隔离 MySQL 实例上复验用户与个人资料的稀疏更新、角色关联及密码轮换。
 */
@EnabledIfEnvironmentVariable(named = "RUN_FLOW_OPTIMIZATION_IT", matches = "true")
@ContextConfiguration(initializers = MysqlSandbox.class)
class MysqlUserWriteIT extends UserWriteApiTest {
}
