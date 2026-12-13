package me.lendev.flow.security;

import java.util.List;

import me.lendev.flow.support.MysqlSandbox;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 在隔离 MySQL 实例上复验登录、改密与重置之间的并发约束。
 */
@EnabledIfEnvironmentVariable(named = "RUN_FLOW_OPTIMIZATION_IT", matches = "true")
@ContextConfiguration(initializers = MysqlSandbox.class)
class MysqlCredentialRaceIT extends CredentialRaceTest {
    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    void serialPasswordChangeAllowsLoginWithNewPassword() throws Exception {
        String username = "serial_password";
        var registration = data(postJson("/user", loginAsAdmin(), map("username", username, "roleIds", List.of(2))));
        var temporary = registration.path("temporaryPassword").asString();
        var token = login(username, temporary);
        code(getJson("/user/detail", token), 10005);
        data(postJson("/auth/password", token, map("oldPassword", temporary, "newPassword", "OtherTest1234!")));
        body(getJson("/user/detail", token), 401);
        data(getJson("/user/detail", login(username, "OtherTest1234!")));
    }
}
