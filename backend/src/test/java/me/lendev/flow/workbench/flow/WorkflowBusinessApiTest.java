package me.lendev.flow.workbench.flow;

import static org.junit.jupiter.api.Assertions.*;

import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import me.lendev.flow.support.ApiTestBase;
import me.lendev.flow.workbench.flow.WorkflowBusinessService.Event;
import me.lendev.flow.workbench.flow.WorkflowBusinessService.EventType;
import me.lendev.flow.workbench.todo.TodoModels.Source;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;

@Transactional(propagation = Propagation.NOT_SUPPORTED)
@Sql("/db/seed/workflow-examples.sql")
@Import(WorkflowBusinessApiTest.Modules.class)
@TestPropertySource(properties = {
        "spring.datasource.url=jdbc:h2:mem:workflow_business;MODE=MySQL;DATABASE_TO_LOWER=TRUE",
        "workflow.business.delivery.poll-ms=600000"
})
class WorkflowBusinessApiTest extends ApiTestBase {

    private static final String ORDER = "/workflow/business/purchase/PURCHASE_ORDER/PO-01/instances";
    private static final String TEMPLATE = "BUSINESS_APPROVAL";
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private JdbcClient jdbcClient;
    @Autowired
    private WorkflowBusinessService service;
    @Autowired
    private WorkflowBusinessDeliveryWorker worker;
    @Autowired
    private WorkflowBusinessDelivery delivery;
    @Autowired
    private PlatformTransactionManager transactions;
    @Autowired
    private Adapter purchase;

    @BeforeEach
    void setup() {
        jdbc.update("DELETE FROM wf_business_delivery");
        purchase.received.clear();
        purchase.fail = false;
        purchase.allowReceivers = true;
        purchase.allowStart = true;
        purchase.limitTargets = false;
        purchase.limitVisible = false;
        purchase.submitted.clear();
    }

    @Test
    void forwardingRespectsSourceReadAndReceiverPermissions() throws Exception {
        String token = loginAsAdmin();
        installRoles();
        publish(token, "BUSINESS_FORWARD");
        var started = data(postJson(ORDER.replace("PO-01", "PO-FORWARD"), token,
                map("requestKey", "business-forward", "templateCode", "BUSINESS_FORWARD", "title", "Forward")));
        var task = activeTask(data(getJson(instance(started), token)));
        var request = map("todoIds", List.of(task.path("todoId").asLong()));
        data(postJson("/user", token, map("username", "purchase_delegate", "roleIds", List.of(2))));
        int delegate = jdbcClient.sql("SELECT id FROM `user` WHERE username = ?").param("purchase_delegate").query(Integer.class).single();
        var now = LocalDateTime.now(ZoneId.of("Asia/Shanghai"));
        var delegation = data(postJson("/workflow/delegations", token, map("delegateUserId", delegate,
                "startsAt", now.plusHours(1), "endsAt", now.plusHours(2))));
        long id = delegation.path("id").asLong();
        String api = "/workflow/delegations/" + id;
        try {
            var denied = data(postJson(api + "/forward", token, request));
            assertEquals("DENIED", denied.get(0).path("status").asString());
            purchase.hideInstance = true;
            body(postJson(api + "/forward", token, request), 404);
            assertEquals(0, jdbcClient.sql("SELECT COUNT(*) FROM wf_node_task WHERE delegationId = ?")
                    .param(id).query(Integer.class).single());
        } finally {
            purchase.hideInstance = false;
            data(postJson(api + "/cancel", token, null));
        }
    }

    @Test
    void appliesBusinessRejectTargetsToTheTaskAndTheDefaultAction() throws Exception {
        String token = loginAsAdmin();
        installRoles();
        purchase.limitTargets = true;
        var steps = new ArrayList<Map<String, Object>>();
        for (String node : List.of("prior", "fill", "review", "decision")) {
            steps.add(map("key", node, "order", steps.size() + 1, "title", node,
                    "roleCode", "WF_DEMO_REQUESTER", "mode", "PRIMARY", "editableFields", List.of("wf_demo_subject")));
        }
        var template = data(postJson("/workflow/definitions", token, map("code", "BUSINESS_RETURN", "name", "Business return",
                "fields", List.of("wf_demo_subject"), "nodes", steps)));
        data(postJson("/workflow/definitions/" + template.path("id").asString() + "/publish", token,
                map("version", template.path("version").asLong())));
        var started = data(postJson(ORDER.replace("PO-01", "PO-REJECT"), token,
                map("requestKey", "return-targets", "templateCode", "BUSINESS_RETURN", "title", "Return targets")));
        String flow = instance(started);
        var detail = data(getJson(flow, token));
        for (String node : List.of("prior", "fill", "review")) {
            detail = submit(token, flow, detail, "advance-" + node, node);
        }
        var active = activeTask(detail);
        assertEquals(1, active.path("rejectTargets").size());
        assertEquals("fill", active.path("rejectTargets").get(0).asString());
        var request = map("requestKey", "reject-cross-stage", "version", detail.path("instance").path("version").asLong(),
                "todoId", active.path("todoId").asLong(), "targetNodeKey", "prior", "reason", "Needs correction");
        body(postJson(flow + "/actions/reject", token, request), 409);
        request.remove("targetNodeKey");
        request.put("requestKey", "reject-default");
        var rejected = data(postJson(flow + "/actions/reject", token, request));
        assertEquals(2, rejected.path("instance").path("currentStepNo").asInt());
        assertEquals("fill", rejected.path("instance").path("currentNodes").get(0).path("nodeKey").asString());
    }

    @Test
    void validatesMergedFieldsDuringSubmitAndFiltersGenericResponses() throws Exception {
        String token = loginAsAdmin();
        installRoles();
        publish(token, "BUSINESS_FIELDS");
        purchase.limitVisible = true;
        var started = data(postJson(ORDER.replace("PO-01", "PO-FIELDS"), token, map("requestKey", "filter-fields", "templateCode", "BUSINESS_FIELDS",
                "title", "Field access", "fields", map("wf_demo_subject", "Before", "wf_demo_decision", "Restricted"))));
        String flow = instance(started);
        var detail = data(getJson(flow, token));
        assertFalse(detail.path("values").has("wf_demo_decision"));
        var complete = submit(token, flow, detail, "merge-fields", "After");
        assertFalse(complete.path("values").has("wf_demo_decision"));
        assertEquals(1, purchase.submitted.size());
        assertEquals("Restricted", purchase.submitted.getFirst().get("wf_demo_decision").asString());
        assertEquals("After", purchase.submitted.getFirst().get("wf_demo_subject").asString());
        assertEquals(complete, submit(token, flow, detail, "merge-fields", "After"));
        assertEquals(1, purchase.submitted.size());
    }

    @Test
    void startsAndReplaysAcrossRevisionsAndAuthorizesSourceCancellation() throws Exception {
        String token = loginAsAdmin();
        installRoles();
        long revision1 = publish(token, TEMPLATE);
        var input = map("requestKey", "stable", "templateCode", TEMPLATE, "title", "Order", "fields",
                map("wf_demo_subject", "Initial"));
        var first = data(postJson(ORDER, token, input));
        assertEquals(revision1, first.path("definitionId").asLong());
        assertEquals("Initial", data(getJson(instance(first), token)).path("values").path("wf_demo_subject").asString());
        assertEquals("/purchases/PO-01", data(getJson(instance(first), token)).path("sourceUrl").asString());
        assertEquals(1L, data(getJson(ORDER, token)).path("total").asLong());

        assertNotEquals(revision1, publish(token, TEMPLATE));
        purchase.allowStart = false;
        assertEquals(first, data(postJson(ORDER, token, input)));
        purchase.allowStart = true;
        var otherModule = data(postJson(ORDER.replace("/purchase/", "/warehouse/"), token, input));
        assertNotEquals(first.path("flowInstanceId"), otherModule.path("flowInstanceId"));
        input.put("title", "Different");
        body(postJson(ORDER, token, input), 409);

        String id = first.path("flowInstanceId").asString();
        var cancel = map("requestKey", "cancel", "version", first.path("version").asLong(), "reason", "Withdraw order");
        body(postJson(ORDER.replace("PO-01", "PO-02") + "/" + id + "/cancel", token, cancel), 404);
        var cancelled = data(postJson(ORDER + "/" + id + "/cancel", token, cancel));
        assertEquals("CANCELLED", cancelled.path("status").asString());
        assertEquals(cancelled, data(postJson(ORDER + "/" + id + "/cancel", token, cancel)));
        assertEquals(1, countDeliveries(id));
        body(getJson(ORDER.replace("PO-01", "PRIVATE"), token), 404);
        body(postJson(ORDER.replace("/purchase/", "/unknown/"), token, input), 400);

        var unauthorizedField = map("requestKey", "unknown-field", "templateCode", TEMPLATE, "title", "Order",
                "fields", map("wf_demo_description", "Hidden"));
        body(postJson(ORDER, token, unauthorizedField), 400);
        var badType = map("requestKey", "bad-type", "templateCode", TEMPLATE, "title", "Order",
                "fields", map("wf_demo_subject", 100));
        body(postJson(ORDER, token, badType), 400);
    }

    @Test
    void rollsBackBusinessStartAndRetriesInOrderWithTheSameEventPayload() throws Exception {
        String token = loginAsAdmin();
        installRoles();
        publish(token, "DELIVERY_ORDER");
        var source = new Source("purchase", "PURCHASE_ORDER", "PO-02", 1);
        var template = new TransactionTemplate(transactions);
        record RolledBack(long instanceId, long messageId) {
        }
        var rolledBack = template.execute(status -> {
            var run = service.startFromBusiness(source,
                    new WorkflowBusinessService.Start("rollback", "DELIVERY_ORDER", null, "Rolled back", null, null));
            long message = jdbcClient.sql("""
                    SELECT m.id FROM sys_in_app_message m
                    JOIN wf_node_task t ON t.id = m.target_id
                    JOIN wf_node_instance n ON n.id = t.nodeInstanceId
                    WHERE m.target_type = 'WORKFLOW_TASK' AND n.flowInstanceId = ?
                    """).param(run.flowInstanceId()).query(Long.class).single();
            status.setRollbackOnly();
            return new RolledBack(run.flowInstanceId(), message);
        });
        assertNotNull(rolledBack);
        assertEquals(0, countDeliveries(Long.toString(rolledBack.instanceId())));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM sys_in_app_message WHERE id = ?", Integer.class,
                rolledBack.messageId()));
        assertEquals(0L, service.findBySource(source, 1, 1, 20).getTotal());

        purchase.allowReceivers = false;
        var started = data(postJson(ORDER.replace("PO-01", "PO-02"), token,
                map("requestKey", "deliver", "templateCode", "DELIVERY_ORDER", "title", "Event delivery", "fields",
                        map("wf_demo_subject", "Before", "wf_demo_decision", "Internal"))));
        String flow = instance(started);
        String id = started.path("flowInstanceId").asString();
        assertTrue(data(getJson(flow, token)).path("tasks").isEmpty());
        purchase.allowReceivers = true;
        var assigned = data(postJson(flow + "/actions/retry-assignment", token, map("requestKey", "assign", "version", 0)));
        var submitted = submit(token, flow, assigned, "submit", "After");
        assertEquals("DONE", submitted.path("instance").path("status").asString());
        assertEquals(2, countDeliveries(id));

        purchase.fail = true;
        worker.poll();
        assertEquals(List.of(EventType.WAITING_ASSIGNMENT), purchase.received.stream().map(Event::eventType).toList());
        var first = purchase.received.getFirst();
        assertEquals("Before", first.fields().get("wf_demo_subject").asString());
        assertFalse(first.fields().containsKey("wf_demo_decision"));
        worker.poll();
        assertEquals(1, purchase.received.size());

        jdbc.update("UPDATE wf_business_delivery SET nextAttemptAt = '2000-01-01 00:00:00' WHERE eventId = ?", first.eventId());
        purchase.fail = false;
        worker.poll();
        assertEquals(first, purchase.received.get(1));
        worker.poll();
        var completed = purchase.received.get(2);
        assertEquals(EventType.COMPLETED, completed.eventType());
        assertEquals("After", completed.fields().get("wf_demo_subject").asString());
        worker.poll();
        assertEquals(3, purchase.received.size());
    }

    String prepareLeaseOrders(String template) throws Exception {
        String token = loginAsAdmin();
        installRoles();
        publish(token, template);
        purchase.allowReceivers = false;
        return token;
    }

    JsonNode startLeaseOrder(String token, String template, String order) throws Exception {
        return data(postJson(ORDER.replace("PO-01", order), token,
                map("requestKey", "lease-" + order, "templateCode", template, "title", "Lease")));
    }

    @Test
    void recoversExpiredLeaseAndAllowsManualRetryAfterExhaustion() throws Exception {
        String token = prepareLeaseOrders("LEASE_ORDER");
        var started = startLeaseOrder(token, "LEASE_ORDER", "PO-03");
        long event = delivery.eligible().getFirst();
        var abandoned = delivery.claim(event);
        assertNull(delivery.claim(event));
        jdbc.update("UPDATE wf_business_delivery SET leaseExpiresAt = '2000-01-01 00:00:00' WHERE eventId = ?", event);
        var replacement = delivery.claim(event);
        assertNotEquals(abandoned.token(), replacement.token());
        delivery.acknowledge(abandoned, true, null);
        assertEquals("PROCESSING", jdbc.queryForObject("SELECT status FROM wf_business_delivery WHERE eventId=?", String.class, event));
        jdbc.update("UPDATE wf_business_delivery SET attemptCount = ? WHERE eventId = ?", WorkflowBusinessDelivery.MAX_ATTEMPTS, event);
        delivery.acknowledge(replacement, false, "DELIVERY_FAILED");
        var failures = data(getJson("/workflow/business-deliveries", token, "status", "FAILED"));
        assertEquals(1, failures.path("total").asInt());
        data(postJson("/workflow/business-deliveries/" + event + "/retry", token, map()));
        worker.poll();
        assertEquals(Long.toString(event), purchase.received.getFirst().eventId());
        assertEquals("DELIVERED", jdbc.queryForObject("SELECT status FROM wf_business_delivery WHERE eventId=?", String.class, event));
        assertEquals(started.path("flowInstanceId").asString(), purchase.received.getFirst().flowInstanceId());
    }

    private int countDeliveries(String flow) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM wf_business_delivery d JOIN wf_flow_event e ON e.id=d.eventId WHERE e.flowInstanceId=?",
                Integer.class, flow);
    }

    private void installRoles() {
        jdbc.update("""
                INSERT INTO user_roles_role(userId, roleId)
                SELECT 1,id FROM role WHERE code='WF_DEMO_REQUESTER'
                AND NOT EXISTS (SELECT 1 FROM user_roles_role u WHERE u.roleId=role.id AND u.userId=1)
                """);
        jdbc.update("""
                INSERT INTO wf_role_handler (userId,roleId,kind,primaryRoleId)
                SELECT 1,id,'PRIMARY',id FROM role WHERE code='WF_DEMO_REQUESTER'
                AND NOT EXISTS (SELECT 1 FROM wf_role_handler h WHERE h.roleId=role.id AND h.userId=1)
                """);
    }

    private long publish(String token, String code) throws Exception {
        var template = data(postJson("/workflow/definitions", token, map("code", code, "name", code,
                "fields", List.of("wf_demo_subject", "wf_demo_decision"), "nodes", List.of(map(
                        "key", "review", "order", 1, "title", "Review", "roleCode", "WF_DEMO_REQUESTER", "mode", "PRIMARY")))));
        long id = template.path("id").asLong();
        data(postJson("/workflow/definitions/" + id + "/publish", token, map("version", template.path("version").asLong())));
        return id;
    }

    private JsonNode submit(String token, String flow, JsonNode detail, String key, String value) throws Exception {
        return data(postJson(flow + "/actions/submit", token, map("requestKey", key,
                "version", detail.path("instance").path("version").asLong(),
                "todoId", activeTask(detail).path("todoId").asLong(), "fields", map("wf_demo_subject", value))));
    }

    private static JsonNode activeTask(JsonNode detail) {
        return detail.path("tasks").valueStream().filter(task -> task.path("canSubmit").asBoolean()).findFirst().orElseThrow();
    }

    private static String instance(JsonNode summary) {
        return "/workflow/instances/" + summary.path("flowInstanceId").asString();
    }

    @TestConfiguration
    static class Modules {

        @Bean
        Adapter purchase() {
            return new Adapter("purchase");
        }

        @Bean
        WorkflowBusinessSource warehouse() {
            return new Adapter("warehouse");
        }
    }

    static class Adapter implements WorkflowBusinessSource {

        final String module;
        final List<Event> received = new ArrayList<>();
        boolean fail;
        boolean allowReceivers = true;
        boolean allowStart = true;
        boolean hideInstance;
        boolean limitTargets;
        boolean limitVisible;
        final List<Map<String, JsonNode>> submitted = new ArrayList<>();

        Adapter(String module) {
            this.module = module;
        }

        @Override
        public String module() {
            return module;
        }

        @Override
        public boolean mayStart(Source source, String code) {
            return allowStart && mayRead(source, source.ownerId() == null ? 1 : source.ownerId());
        }

        @Override
        public boolean restrictInstanceRead() {
            return hideInstance;
        }

        @Override
        public boolean mayRead(Source source, int viewer) {
            return !hideInstance && source.type().equals("PURCHASE_ORDER") && source.id().startsWith("PO-") && viewer == 1;
        }

        @Override
        public boolean mayCreate(Source source, int assignee) {
            return allowReceivers && assignee == 1;
        }

        @Override
        public boolean mayCancel(Source source, int actor) {
            return mayRead(source, actor);
        }

        @Override
        public String openPath(Source source, int viewer) {
            return mayRead(source, viewer) ? "/purchases/" + source.id() : null;
        }

        @Override
        public Set<String> inputFields(Source source, String code) {
            return Set.of("wf_demo_subject", "wf_demo_decision");
        }

        @Override
        public Set<String> outputFields(Source source, String code, EventType type) {
            return Set.of("wf_demo_subject");
        }

        @Override
        public List<String> rejectTargets(Source source, String nodeKey, List<String> candidates) {
            return limitTargets ? candidates.stream().filter("fill"::equals).toList() : candidates;
        }

        @Override
        public Set<String> visibleFields(Source source, int actor, String nodeKey, Set<String> fields) {
            return limitVisible ? Set.of("wf_demo_subject") : fields;
        }

        @Override
        public void beforeSubmit(Source source, String nodeKey, int actor, Map<String, JsonNode> values,
                                 JsonNode recordChanges, boolean completing) {
            if (completing) submitted.add(values);
        }

        @Override
        public Set<EventType> subscriptions() {
            return Set.of(EventType.WAITING_ASSIGNMENT, EventType.COMPLETED, EventType.CANCELLED);
        }

        @Override
        public void onEvent(Event event) {
            assertFalse(org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive());
            received.add(event);
            if (fail) {
                throw new IllegalStateException("Simulated failure");
            }
        }
    }
}
