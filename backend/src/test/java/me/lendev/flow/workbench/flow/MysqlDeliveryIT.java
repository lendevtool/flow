package me.lendev.flow.workbench.flow;

import static org.junit.jupiter.api.Assertions.*;

import java.util.concurrent.Callable;

import me.lendev.flow.support.ConcurrentPair;
import me.lendev.flow.support.MysqlSandbox;
import me.lendev.flow.workbench.flow.WorkflowBusinessDelivery.Claim;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ContextConfiguration;

/**
 * 复验流程业务投递领取和回执。旧租约的失败回执不能把新租约已完成的事件改回待重试。
 */
@EnabledIfEnvironmentVariable(named = "RUN_FLOW_OPTIMIZATION_IT", matches = "true")
@ContextConfiguration(initializers = MysqlSandbox.class)
class MysqlDeliveryIT extends WorkflowBusinessApiTest {
    private static final String TEMPLATE = "DELIVERY_RACE";
    @Autowired
    private WorkflowBusinessDelivery delivery;
    @Autowired
    private JdbcTemplate jdbc;

    @Test
    void oneLeaseWinsAndOnlyItsReplacementCanFinish() throws Exception {
        String token = prepareLeaseOrders(TEMPLATE);
        int rounds = MysqlSandbox.rounds();
        for (int i = 0; i <= rounds; i++) {
            try {
                var order = startLeaseOrder(token, TEMPLATE, "PO-RACE-" + i);
                var candidates = delivery.eligible();
                assertEquals(1, candidates.size());
                long id = candidates.getFirst();
                assertEquals(order.path("flowInstanceId").asLong(), jdbc.queryForObject(
                        "SELECT flowInstanceId FROM wf_flow_event WHERE id=?", Long.class, id));
                checkLeases(id, i == 0);
            } catch (Exception | AssertionError failure) {
                throw new AssertionError("流程业务投递轮次=" + i, failure);
            }
        }
        System.out.printf("DELIVERY_RACE rounds=%d controls=1%n", rounds);
    }

    private void checkLeases(long event, boolean serial) throws Exception {
        Callable<Claim> claim = () -> delivery.claim(event);
        var contenders = serial ? new ConcurrentPair<>(claim.call(), claim.call()) : ConcurrentPair.run(claim, claim);
        assertNotEquals(contenders.left() == null, contenders.right() == null);
        if (serial) assertNotNull(contenders.left());
        Claim old = contenders.left() == null ? contenders.right() : contenders.left();
        assertEquals(1, jdbc.update("""
                UPDATE wf_business_delivery SET leaseExpiresAt='2000-01-01 00:00:00'
                WHERE eventId=? AND leaseToken=? AND status='PROCESSING' AND attemptCount=1
                """, event, old.token()));
        var current = delivery.claim(event);
        assertNotNull(current);
        assertNotEquals(old.token(), current.token());
        assertEquals(old.payload(), current.payload());
        Callable<Void> late = () -> {
            delivery.acknowledge(old, false, "DELIVERY_FAILED");
            return null;
        };
        Callable<Void> finish = () -> {
            delivery.acknowledge(current, true, null);
            return null;
        };
        if (serial) {
            finish.call();
            late.call();
        } else {
            ConcurrentPair.run(late, finish);
        }
        assertNull(delivery.claim(event));
        assertEquals(1, jdbc.queryForObject("""
                SELECT COUNT(*) FROM wf_business_delivery WHERE eventId=? AND status='DELIVERED'
                AND attemptCount=2 AND deliveredAt IS NOT NULL AND lastError IS NULL
                AND leaseToken IS NULL AND leaseExpiresAt IS NULL AND nextAttemptAt IS NULL
                """, Integer.class, event));
    }
}
