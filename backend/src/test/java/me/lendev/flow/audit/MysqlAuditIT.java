package me.lendev.flow.audit;

import static org.junit.jupiter.api.Assertions.*;

import me.lendev.flow.audit.store.AuditStore;
import me.lendev.flow.support.ConcurrentPair;
import me.lendev.flow.support.MysqlSandbox;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.test.context.ContextConfiguration;

/**
 * 两个独立 worker 身份竞争同一版本，过期回执不得修改已完成记录。
 */
@EnabledIfEnvironmentVariable(named = "RUN_FLOW_OPTIMIZATION_IT", matches = "true")
@ContextConfiguration(initializers = MysqlSandbox.class)
class MysqlAuditIT extends AuditOutboxTest {
    @Test
    void losingAndExpiredWorkersCannotOverwriteDelivery() throws Exception {
        var other = new AuditStore(mapper, logs, sqlSessions, objectMapper, manager, properties, clock);
        int rounds = MysqlSandbox.rounds();
        for (int i = 0; i < rounds; i++) {
            long id = enqueue(event());
            var candidate = store.find(id);
            var claims = ConcurrentPair.run(() -> store.claim(candidate), () -> other.claim(candidate));
            assertNotEquals(claims.left() == null, claims.right() == null, "轮次 " + i);
            var expired = claims.left() == null ? claims.right() : claims.left();
            clock.advance(61);
            other.recoverExpired();
            clock.advance(6);
            var next = other.claim(other.find(id));
            assertNotNull(next);
            store.failed(expired, "DELIVERY_FAILED", true);
            other.consume(next);
            assertThrows(IllegalStateException.class, () -> store.consume(expired));
            assertEquals("DONE", store.find(id).status());
        }
        assertEquals(rounds, jdbc.queryForObject("SELECT COUNT(*) FROM sys_operation_log", Integer.class));
        System.out.printf("AUDIT_RACE rounds=%d%n", rounds);
    }
}
