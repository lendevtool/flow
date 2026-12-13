package me.lendev.flow.workbench.flow;

import static org.junit.jupiter.api.Assertions.*;

import java.sql.Statement;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import me.lendev.flow.support.ApiTestBase;
import me.lendev.flow.support.WorkflowMailFixture;
import me.lendev.flow.workbench.flow.entity.FlowInstance;
import org.apache.ibatis.executor.statement.StatementHandler;
import org.apache.ibatis.plugin.Interceptor;
import org.apache.ibatis.plugin.Intercepts;
import org.apache.ibatis.plugin.Invocation;
import org.apache.ibatis.plugin.Signature;
import org.apache.ibatis.session.ResultHandler;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;

/**
 * 独立库中提交夹具，两个 HTTP 请求分别开启真实事务，在各自取得第一把实例锁后同步。
 */
@Sql("/db/seed/workflow-examples.sql")
@TestPropertySource(properties = {
        "spring.datasource.url=jdbc:h2:mem:forward_concurrency;MODE=MySQL;DATABASE_TO_LOWER=TRUE;LOCK_TIMEOUT=5000",
        "workflow.business.delivery.enabled=false", "document.cleanup.enabled=false"
})
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@Import(WorkflowForwardConcurrencyTest.ProbeConfiguration.class)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
class WorkflowForwardConcurrencyTest extends ApiTestBase {

    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private LockProbe probe;

    private String admin;
    private String api;
    private long id;
    private int delegate;
    private JsonNode initial;
    private long definition;
    private long first;
    private long second;

    @BeforeEach
    void createOpenTasksAndDelegation() throws Exception {
        admin = loginAsAdmin();
        jdbc.update("INSERT INTO user_roles_role (userId, roleId) SELECT 1,id FROM role WHERE code LIKE 'WF_DEMO_%'");
        jdbc.update("INSERT INTO wf_role_handler (userId, roleId, kind, primaryRoleId) SELECT 1,id,'PRIMARY',id FROM role WHERE code LIKE 'WF_DEMO_%'");
        publish("WF_DEMO_PAYMENT");
        initial = start("forward-A");
        first = todoId(initial);
        second = todoId(start("forward-B"));
        data(postJson("/user", admin, map("username", "concurrent_delegate", "roleIds", List.of(2))));
        delegate = jdbc.queryForObject("SELECT id FROM `user` WHERE username = ?", Integer.class, "concurrent_delegate");
        var now = LocalDateTime.now(ZoneId.of("Asia/Shanghai"));
        var delegation = data(postJson("/workflow/delegations", admin, map("delegateUserId", delegate,
                "startsAt", now.plusHours(1), "endsAt", now.plusHours(2))));
        id = delegation.path("id").asLong();
        api = "/workflow/delegations/" + id + "/forward";

        WorkflowMailFixture.enableTaskMail(jdbc);
    }

    @Test
    void overlappingBatchesLockInstancesFirstAndCreateEachReminderOnce() throws Exception {
        checkRollbackOnMailFailure();
        int rounds = overlapRounds();
        for (int round = 1; round <= rounds; round++) {
            if (round > 1) {
                first = todoId(start("forward-A-" + round));
                second = todoId(start("forward-B-" + round));
            }
            try {
                checkOverlappingBatches(round * 2);
            } catch (Exception | AssertionError error) {
                throw new AssertionError("并发补发失败，轮次=" + round, error);
            }
        }
        long delegated = jdbc.queryForObject("SELECT MIN(todoId) FROM wf_node_task WHERE delegationId = ?", Long.class, id);
        body(postJson(api, admin, map("todoIds", List.of(delegated))), 404);
        System.out.printf("FORWARD_RACE rounds=%d assignments=%d%n", rounds, countAssignments());
    }

    int overlapRounds() {
        return 1;
    }

    private void checkOverlappingBatches(int expected) throws Exception {
        var barrier = new CyclicBarrier(2);
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var a = pool.submit(() -> forward(List.of(second, first, second), new Trace(barrier), 200));
            var b = pool.submit(() -> forward(List.of(second), new Trace(barrier), 200));
            var both = a.get(20, TimeUnit.SECONDS);
            var single = b.get(20, TimeUnit.SECONDS);
            assertEquals(List.of("instance", "instance", "delegation"), both.locks());
            assertEquals(List.of("instance", "delegation"), single.locks());
            assertEquals(first, both.data().get(0).path("todoId").asLong());
            assertEquals("FORWARDED", both.status(0));
            assertEquals(Set.of("FORWARDED", "ALREADY_FORWARDED"), Set.of(both.status(1), single.status(0)));
        }
        assertForwardEffects(expected);
    }

    private void assertForwardEffects(int expected) {
        assertEquals(expected, countAssignments());
        assertEquals(expected, jdbc.queryForObject("""
                SELECT COUNT(DISTINCT t.id) FROM wf_node_task t JOIN wb_todo w ON w.id = t.todoId
                JOIN sys_in_app_message m ON m.target_id = t.id AND m.target_type = 'WORKFLOW_TASK'
                JOIN wf_notification_delivery d ON d.task_id = t.id
                JOIN wf_notification_recipient r ON r.delivery_id = d.id AND r.message_id = m.id
                WHERE t.delegationId = ? AND m.recipient_user_id = ? AND r.recipient_user_id = m.recipient_user_id
                """, Integer.class, id, delegate));
        assertEquals(expected, jdbc.queryForObject("SELECT COUNT(*) FROM sys_in_app_message WHERE recipient_user_id = ?",
                Integer.class, delegate));
        assertEquals(expected, jdbc.queryForObject("SELECT COUNT(*) FROM wf_notification_recipient WHERE recipient_user_id = ?",
                Integer.class, delegate));
    }

    @Test
    void locksOneInstanceForTwoParallelNodesAndPreservesTheirInputOrder() throws Exception {
        var nodes = List.of(
                map("key", "parallel", "order", 1, "title", "Parallel"),
                map("key", "budget", "parentKey", "parallel", "order", 1, "title", "Budget",
                        "roleCode", "WF_DEMO_BUDGET", "mode", "PRIMARY"),
                map("key", "policy", "parentKey", "parallel", "order", 2, "title", "Policy",
                        "roleCode", "WF_DEMO_SECURITY", "mode", "PRIMARY"));
        var draft = data(postJson("/workflow/definitions", admin, map("code", "FORWARD_PARALLEL",
                "name", "Parallel", "fields", List.of(), "nodes", nodes)));
        publish(draft.path("code").asString());
        var parallel = start("forward-parallel");
        var ids = parallel.path("tasks").valueStream().filter(task -> task.path("canSubmit").asBoolean())
                .map(task -> task.path("todoId").asLong()).sorted().toList().reversed();
        assertEquals(2, ids.size());
        var result = forward(ids, new Trace(null), 200);
        assertEquals(List.of("instance", "delegation"), result.locks());
        assertEquals(ids, result.data().valueStream().map(row -> row.path("todoId").asLong()).toList());
        assertEquals("FORWARDED", result.status(0));
        assertEquals("FORWARDED", result.status(1));
        assertEquals(2, jdbc.queryForObject("SELECT COUNT(*) FROM wf_notification_recipient WHERE recipient_user_id = ?",
                Integer.class, delegate));
    }

    @Test
    void rechecksFlowAndDelegationAfterConcurrentChanges() throws Exception {
        var instance = initial.path("instance");
        var closed = interleave(first, true, 200, () -> data(postJson(
                "/workflow/instances/" + instance.path("id").asLong() + "/actions/cancel", admin,
                map("requestKey", "stop-forward", "version", instance.path("version").asLong(), "reason", "Ended"))));
        assertEquals("CLOSED", closed.status(0));
        var cancelled = interleave(second, false, 409, () ->
                data(postJson("/workflow/delegations/" + id + "/cancel", admin, null)));
        assertEquals(List.of("instance", "delegation"), cancelled.locks());
        assertEquals(0, countAssignments());
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM sys_in_app_message WHERE recipient_user_id = ?",
                Integer.class, delegate));
    }

    /**
     * 查询后、或持有首把实例锁时暂停补发，等另一个请求提交后继续。
     */
    private Result interleave(long todo, boolean afterLookup, int expected, ConcurrentChange change) throws Exception {
        var barrier = new CyclicBarrier(2);
        var trace = new Trace(barrier);
        trace.afterLookup = afterLookup;
        trace.waitForCommit = true;
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var pending = pool.submit(() -> forward(List.of(todo), trace, expected));
            barrier.await(10, TimeUnit.SECONDS);
            try {
                change.commit();
            } finally {
                barrier.await(10, TimeUnit.SECONDS);
            }
            return pending.get(20, TimeUnit.SECONDS);
        }
    }

    @FunctionalInterface
    private interface ConcurrentChange {
        void commit() throws Exception;
    }

    private void checkRollbackOnMailFailure() throws Exception {
        int before = jdbc.queryForObject("SELECT COUNT(*) FROM wb_todo", Integer.class);
        jdbc.execute("ALTER TABLE wf_notification_recipient ADD CONSTRAINT reject_forward CHECK (recipient_user_id = 1)");
        try {
            rejectMailWrite(api, admin, map("todoIds", List.of(first, second)));
            assertEquals(0, countAssignments());
            assertEquals(before, jdbc.queryForObject("SELECT COUNT(*) FROM wb_todo", Integer.class));
            assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM sys_in_app_message WHERE recipient_user_id = ?",
                    Integer.class, delegate));
            assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM wf_notification_delivery WHERE task_id IS NOT NULL", Integer.class));
        } finally {
            jdbc.execute("ALTER TABLE wf_notification_recipient DROP CONSTRAINT reject_forward");
        }
    }

    void rejectMailWrite(String path, String token, Object input) throws Exception {
        body(postJson(path, token, input), 400);
    }

    private int countAssignments() {
        return jdbc.queryForObject("SELECT COUNT(*) FROM wf_node_task WHERE delegationId = ?", Integer.class, id);
    }

    private void publish(String code) throws Exception {
        var draft = data(getJson("/workflow/definitions", admin)).path("pageData").valueStream()
                .filter(row -> code.equals(row.path("code").asString())).findFirst().orElseThrow();
        definition = draft.path("id").asLong();
        data(postJson("/workflow/definitions/" + definition + "/publish", admin, map("version", draft.path("version").asLong())));
    }

    private JsonNode start(String key) throws Exception {
        return data(postJson("/workflow/instances", admin, map("requestKey", key, "title", "Forward",
                "definitionId", definition)));
    }

    private static long todoId(JsonNode detail) {
        return detail.path("tasks").get(0).path("todoId").asLong();
    }

    @Test
    void locatesAllSelectedTasksInOneQueryAtTheBatchLimit() throws Exception {
        var ids = new ArrayList<>(List.of(first, second));
        while (ids.size() < 100) {
            ids.add(todoId(start("budget-" + ids.size())));
        }
        assertTrue(forward(List.of(), new Trace(null), 200).locks().isEmpty());
        assertTrue(forward(List.of(first, Long.MAX_VALUE), new Trace(null), 404).locks().isEmpty());
        int previous = 0;
        for (int size : List.of(1, 20, 100)) {
            var result = forward(ids.subList(0, size).reversed(), new Trace(null), 200);
            assertEquals(size, result.data().size());
            assertEquals(size + 1, result.locks().size());
            assertEquals("delegation", result.locks().getLast());
            for (int i = 0; i < size; i++) {
                assertEquals("instance", result.locks().get(i));
                assertEquals(ids.get(i), result.data().get(i).path("todoId").asLong());
                assertEquals(i < previous ? "ALREADY_FORWARDED" : "FORWARDED", result.status(i));
            }
            assertForwardEffects(size);
            previous = size;
        }
        ids.add(Long.MAX_VALUE);
        code(postJson(api, admin, map("todoIds", ids)), 400);
    }

    private Result forward(List<Long> ids, Trace trace, int expected) throws Exception {
        probe.current.set(trace);
        try {
            var response = postJson(api, admin, map("todoIds", ids));
            var result = expected == 200 ? data(response) : body(response, expected).path("data");
            assertEquals(ids.isEmpty() ? 0 : 1, trace.lookups);
            assertEquals(trace.instanceIds.stream().distinct().sorted().toList(), trace.instanceIds);
            return new Result(result, trace.locks);
        } finally {
            probe.current.remove();
        }
    }

    private record Result(JsonNode data, List<String> locks) {
        String status(int index) {
            return data.get(index).path("status").asString();
        }
    }

    private static final class Trace {
        private final CyclicBarrier barrier;
        private final List<String> locks = new ArrayList<>();
        private final List<Long> instanceIds = new ArrayList<>();
        private int lookups;
        private boolean afterLookup;
        private boolean waitForCommit;

        private void pause() throws Exception {
            if (barrier == null) return;
            barrier.await(10, TimeUnit.SECONDS);
            if (waitForCommit) barrier.await(10, TimeUnit.SECONDS);
        }

        Trace(CyclicBarrier barrier) {
            this.barrier = barrier;
        }
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class ProbeConfiguration {
        @Bean
        LockProbe lockProbe() {
            return new LockProbe();
        }
    }

    @Intercepts(@Signature(type = StatementHandler.class, method = "query", args = {Statement.class, ResultHandler.class}))
    static class LockProbe implements Interceptor {
        private final ThreadLocal<Trace> current = new ThreadLocal<>();

        @Override
        public Object intercept(Invocation invocation) throws Throwable {
            Object result = invocation.proceed();
            var trace = current.get();
            if (trace == null) return result;
            String sql = ((StatementHandler) invocation.getTarget()).getBoundSql().getSql()
                    .toLowerCase(Locale.ROOT).replace("`", "").replace("\"", "");
            if (trace.locks.isEmpty() && (sql.contains("from wf_node_task") || sql.contains("from wf_node_instance"))) {
                trace.lookups++;
                if (trace.afterLookup) trace.pause();
            }
            if (sql.contains("for update")) {
                if (sql.contains("from wf_instance")) {
                    var row = (FlowInstance) ((List<?>) result).getFirst();
                    trace.instanceIds.add(row.getId());
                    trace.locks.add("instance");
                    if (trace.locks.size() == 1 && !trace.afterLookup) trace.pause();
                } else if (sql.contains("from wf_user_delegation")) {
                    trace.locks.add("delegation");
                }
            }
            return result;
        }
    }
}
