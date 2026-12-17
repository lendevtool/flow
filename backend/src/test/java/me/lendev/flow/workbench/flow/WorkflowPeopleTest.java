package me.lendev.flow.workbench.flow;

import static me.lendev.flow.workbench.flow.WorkflowPrimaryHandlerReport.Reason.*;
import static me.lendev.flow.workbench.flow.WorkflowRuntimeModels.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;

import me.lendev.flow.calendar.TradingCalendarService;
import me.lendev.flow.common.exception.BadRequestException;
import me.lendev.flow.pms.mapper.RoleMapper;
import me.lendev.flow.pms.mapper.UserMapper;
import me.lendev.flow.support.ApiTestBase;
import me.lendev.flow.workbench.flow.WorkflowDefinitionModels.Mode;
import me.lendev.flow.workbench.flow.WorkflowDefinitionModels.Node;
import me.lendev.flow.workbench.flow.WorkflowPrimaryHandlerReport.Issue;
import me.lendev.flow.workbench.flow.mapper.WorkflowDelegationMapper;
import me.lendev.flow.workbench.flow.mapper.WorkflowHandlerMapper;
import me.lendev.flow.workbench.todo.TodoNotFoundException;
import me.lendev.flow.workbench.todo.TodoSchedule;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.ResultActions;

/**
 * 在回滚事务中使用真实角色、用户和委托表，固定上海时间检查区间边界。
 */
class WorkflowPeopleTest extends ApiTestBase {
    private static final LocalDateTime NOW = LocalDateTime.of(2026, 12, 13, 9, 0);
    private static final String ROLE = "WF_BRANCH";
    @Autowired
    private JdbcTemplate jdbc;
    private WorkflowPeople people;
    private int role;
    private int ordinary;
    private int backup;

    @BeforeEach
    void setupPeople(@Autowired RoleMapper roles, @Autowired UserMapper users,
                     @Autowired WorkflowHandlerMapper handlers, @Autowired WorkflowDelegationMapper delegations,
                     @Autowired WorkflowDefinitionRepository definitions) {
        var clock = Clock.fixed(NOW.toInstant(ZoneOffset.ofHours(8)), ZoneOffset.UTC);
        people = new WorkflowPeople(roles, users, handlers, delegations, definitions,
                new TodoSchedule(mock(TradingCalendarService.class), clock));
        jdbc.update("INSERT INTO role (code,name,enable) VALUES (?, ?, TRUE)", ROLE, "回归角色");
        role = jdbc.queryForObject("SELECT id FROM role WHERE code=?", Integer.class, ROLE);
        ordinary = user("branch_ordinary", null);
        backup = user("branch_backup", "  ");
        jdbc.update("INSERT INTO user_roles_role (userId,roleId) VALUES (1, ?), (?, ?)", role, backup, role);
    }

    private int user(String name, String display) {
        jdbc.update("INSERT INTO `user` (username,password,nameCn,enable) VALUES (?, 'fixture', ?, TRUE)", name, display);
        return jdbc.queryForObject("SELECT id FROM `user` WHERE username=?", Integer.class, name);
    }

    private ResultActions write(String admin, int id, Integer primary, List<Integer> backups) throws Exception {
        return mockMvc.perform(put("/workflow/roles/" + id + "/handlers")
                .header(HttpHeaders.AUTHORIZATION, bearer(admin)).contentType(MediaType.APPLICATION_JSON)
                .content(writeJson(map("primaryUserId", primary, "backupUserIds", backups))));
    }

    @Test
    void invalidAssignmentsPreserveTheExistingHandlerSet() throws Exception {
        var admin = loginAsAdmin();
        var path = "/workflow/roles/" + role + "/handlers";
        var original = data(write(admin, role, 1, List.of(backup)));
        body(write(admin, role, 1, List.of(backup, backup)), 400);
        body(write(admin, role, 1, List.of(1)), 400);
        body(write(admin, role, ordinary, List.of(backup)), 400);
        assertEquals(original, data(getJson(path, admin)));
        var cleared = data(write(admin, role, null, List.of()));
        assertTrue(cleared.path("primaryUserId").isNull() || !cleared.has("primaryUserId"));
        assertTrue(cleared.path("backupUserIds").isEmpty());
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM wf_role_handler WHERE roleId=?", Integer.class, role));
    }

    @Test
    void missingRoleIsNotFoundOnReadSummaryAndWrite() throws Exception {
        var admin = loginAsAdmin();
        int missing = Integer.MAX_VALUE;
        var path = "/workflow/roles/" + missing + "/handlers";
        body(getJson(path, admin), 404);
        body(getJson(path + "/summary", admin), 404);
        body(write(admin, missing, 1, List.of()), 404);
    }

    @Test
    void candidatesPreferBackupsButStillApplySearchAndEnabledFilters() throws Exception {
        assertEquals(List.of(ordinary, backup), people.candidates(1, " branch_ ").stream().map(Member::id).toList());
        data(write(loginAsAdmin(), role, 1, List.of(backup)));
        assertEquals(List.of(backup, ordinary), people.candidates(1, "branch_").stream().map(Member::id).toList());
        assertEquals(backup, people.candidates(1, " ").getFirst().id());
        assertEquals("branch_backup", people.name(backup));
        assertEquals("branch_ordinary", people.name(ordinary));
        assertNull(people.name(null));
        assertNull(people.name(Integer.MAX_VALUE));
        jdbc.update("UPDATE `user` SET enable=FALSE WHERE id=?", backup);
        assertEquals(List.of(ordinary), people.candidates(1, "branch_").stream().map(Member::id).toList());
        assertTrue(people.candidates(ordinary, "branch_").isEmpty());
    }

    private static Node node(String key, String code, Mode mode) {
        return new Node(key, null, 1, key, code, List.of(), mode, List.of(), List.of(), null, null, null);
    }

    @Test
    void reportsMissingPrimaryRolesPerNodeAndBlocksIncompleteCountersign() {
        jdbc.update("INSERT INTO role (code,name,enable) VALUES ('WF_DISABLED','停用角色',FALSE)");
        var nodes = List.of(node("unset", null, Mode.PRIMARY), node("blank", " ", Mode.PRIMARY),
                node("gone", "REMOVED", Mode.PRIMARY), node("off", "WF_DISABLED", Mode.PRIMARY),
                node("empty", ROLE, Mode.PRIMARY));
        var report = people.primaryHandlerReport(nodes);
        assertFalse(report.valid());
        var issues = report.missingPrimaryHandlers();
        assertEquals(List.of(ROLE_REQUIRED, ROLE_REQUIRED, ROLE_NOT_FOUND, ROLE_DISABLED, PRIMARY_UNAVAILABLE),
                issues.stream().map(Issue::reason).toList());
        assertNull(issues.get(1).roleCode());
        assertEquals("REMOVED", issues.get(2).roleCode());
        assertNull(issues.get(2).roleName());
        assertEquals("停用角色", issues.get(3).roleName());
        assertThrows(WorkflowPrimaryHandlerException.class, () -> people.requirePrimaryHandlers(nodes));
        var missing = people.singleRoleDispatch(nodes.get(2), NOW);
        assertTrue(missing.receivers().isEmpty());
        assertNull(missing.roleId());
        var dispatch = people.multiRoleDispatch(List.of(ROLE, "REMOVED", "WF_DISABLED"), id -> true);
        assertEquals(List.of("REMOVED", "停用角色"), dispatch.missingRoles());
        assertTrue(dispatch.receivers().isEmpty());
        var multi = node("multi", ROLE, Mode.MULTI_ALL);
        assertThrows(IllegalArgumentException.class, () -> people.singleRoleDispatch(multi, NOW));
    }

    @Test
    void consecutiveDelegationsSwitchOnTheSharedBoundaryAndCancelOnlyOnce() {
        var first = people.create(1, new DelegationWrite(ordinary, NOW, NOW.plusHours(1)));
        var second = people.create(1, new DelegationWrite(backup, NOW.plusHours(1), NOW.plusHours(2)));
        assertEquals("ACTIVE", first.status());
        assertEquals("SCHEDULED", second.status());
        assertTrue(people.active(1, NOW.minusNanos(1_000_000)).isEmpty());
        assertEquals(first.id(), people.active(1, NOW).orElseThrow().getId());
        assertEquals(second.id(), people.active(1, NOW.plusHours(1)).orElseThrow().getId());
        assertTrue(people.active(1, NOW.plusHours(2)).isEmpty());
        long firstId = first.id();
        assertThrows(TodoNotFoundException.class, () -> people.owned(firstId, backup));
        assertThrows(TodoNotFoundException.class, () -> people.owned(Long.MAX_VALUE, 1));
        var cancelled = people.cancel(1, first.id());
        assertEquals("CANCELLED", cancelled.status());
        assertEquals(NOW, cancelled.cancelledAt());
        assertEquals(cancelled, people.cancel(1, first.id()));
        assertTrue(people.active(1, NOW).isEmpty());
    }

    @Test
    void rejectsInvalidWindowsAndOwnerAndLeavesExpiredRowsUnchanged() {
        jdbc.update("UPDATE `user` SET enable=FALSE WHERE id=?", backup);
        var valid = new DelegationWrite(ordinary, NOW, NOW.plusDays(1));
        assertThrows(TodoNotFoundException.class, () -> people.create(Integer.MAX_VALUE, valid));
        for (var input : List.of(new DelegationWrite(1, NOW, NOW.plusDays(1)),
                new DelegationWrite(backup, NOW, NOW.plusDays(1)), new DelegationWrite(ordinary, NOW, NOW),
                new DelegationWrite(ordinary, NOW.minusHours(1), NOW))) {
            var failure = assertThrows(BadRequestException.class, () -> people.create(1, input));
            assertEquals("error.workflow.delegation", failure.getMessage());
        }
        assertTrue(people.list(1).isEmpty());
        var created = people.create(1, valid);
        var overlap = new DelegationWrite(ordinary, NOW.plusHours(1), NOW.plusDays(2));
        assertThrows(BadRequestException.class, () -> people.create(1, overlap));
        jdbc.update("UPDATE wf_user_delegation SET startsAt=?,endsAt=? WHERE id=?", NOW.minusHours(1), NOW, created.id());
        var expired = people.cancel(1, created.id());
        assertEquals("ENDED", expired.status());
        assertNull(expired.cancelledAt());
    }
}
