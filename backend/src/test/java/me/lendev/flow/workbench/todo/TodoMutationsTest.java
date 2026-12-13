package me.lendev.flow.workbench.todo;

import static me.lendev.flow.common.auth.PermissionCode.WORKBENCH_TODO_ASSIGN;
import static me.lendev.flow.common.auth.PermissionCode.WORKBENCH_TODO_MANAGE;
import static me.lendev.flow.workbench.todo.TodoModels.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import me.lendev.flow.calendar.TradingCalendarService;
import me.lendev.flow.common.exception.BadRequestException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.json.JsonMapper;

/**
 * 待办写入使用锁后快照重新判权，冲突与重放都不能重复写入。
 */
class TodoMutationsTest {
    private static final JsonMapper JSON = new JsonMapper();
    private static final Action ACTION = new Action(3L, null, 9);
    private static final LocalDate BASE = LocalDate.of(2026, 12, 11);
    private final TodoRepository repository = mock(TodoRepository.class);
    private final TodoPublicDimensions dimensions = mock(TodoPublicDimensions.class);
    private final TradingCalendarService calendar = mock(TradingCalendarService.class);
    private final TodoSchedule schedule = new TodoSchedule(calendar, Clock.fixed(Instant.EPOCH, ZoneOffset.UTC));
    private final TodoAuditHandler audit = mock(TodoAuditHandler.class);
    private final TodoMutations mutations = new TodoMutations(repository, dimensions, mock(TodoPersonalDimensions.class),
            schedule, JSON, audit);

    private static Todo todo(Origin origin, Status status, int assignee, String key, ScheduleMode mode) {
        boolean trading = mode == ScheduleMode.TRADING;
        return new Todo(1, "待办", null, origin, Priority.NORMAL, status, 7, "发起人", null, assignee,
                "负责人", null, null, null, key, mode, trading ? BASE : null, trading ? BASE : null,
                trading ? BASE : null, trading ? "SH" : null, trading ? BASE.minusDays(1) : null, trading ? 1 : null,
                trading ? 1 : null, trading ? 1 : null, Map.of(), Map.of(), origin == Origin.SERIES ? 11L : null,
                3, LocalDateTime.ofInstant(Instant.EPOCH, ZoneOffset.UTC), null, List.of(), null, null);
    }

    private void snapshot(Todo row) {
        when(repository.find(1L)).thenReturn(Optional.of(row));
        when(repository.lock(1L)).thenReturn(Optional.of(row));
    }

    @Test
    void ownerAssigneeAndLegacyWorkflowHaveDifferentActions() {
        var manual = todo(Origin.MANUAL, Status.OPEN, 8, "manual", ScheduleMode.NONE);
        try (var access = mockStatic(TodoAccess.class)) {
            assertEquals(List.of("edit", "cancel"), TodoService.allowed(manual, 7));
            assertEquals(List.of("start", "complete"), TodoService.allowed(manual, 8));
            assertThrows(TodoNotFoundException.class, () -> TodoService.requireVisible(manual, 9));
            access.when(() -> TodoAccess.can(WORKBENCH_TODO_ASSIGN)).thenReturn(true);
            assertEquals(List.of("edit", "cancel", "assign"), TodoService.allowed(manual, 7));
        }
        for (var key : new String[]{null, "legacy", "v2:step"}) {
            var flow = todo(Origin.FLOW, Status.OPEN, 8, key, ScheduleMode.NONE);
            assertEquals("v2:step".equals(key) ? List.of() : List.of("complete"), TodoService.allowed(flow, 8));
            assertTrue(TodoService.allowed(flow, 7).isEmpty());
        }
    }

    @Test
    void losesVisibilityDuringSeriesLockAndCannotCompleteForNewAssignee() {
        var old = todo(Origin.SERIES, Status.OPEN, 8, "series", ScheduleMode.NONE);
        var changed = todo(Origin.SERIES, Status.OPEN, 9, "series", ScheduleMode.NONE);
        when(repository.find(1L)).thenReturn(Optional.of(old));
        when(repository.lock(1L)).thenReturn(Optional.of(changed));
        assertThrows(TodoNotFoundException.class, () -> mutations.complete(1, ACTION, 8));
        var order = inOrder(repository);
        order.verify(repository).find(1L);
        order.verify(repository).lockSeries(11L);
        order.verify(repository).lock(1L);
        verifyNoMoreInteractions(repository);
    }

    @Test
    void manualCompletionRespectsTheLockedStatusAndWorkflowOwnership() {
        snapshot(todo(Origin.MANUAL, Status.CANCELLED, 8, "manual", ScheduleMode.NONE));
        var closed = assertThrows(TodoConflictException.class, () -> mutations.complete(1, ACTION, 8));
        assertEquals("error.todo.status", closed.getMessage());
        snapshot(todo(Origin.FLOW, Status.OPEN, 8, "legacy", ScheduleMode.NONE));
        assertThrows(TodoNotFoundException.class, () -> mutations.complete(1, ACTION, 8));
        verify(repository, never()).transition(any(), any(), any(), any(), any(), any());
    }

    @Test
    void managerStillCannotReassignClosedOrWorkflowTasks() {
        try (var access = mockStatic(TodoAccess.class)) {
            for (var row : List.of(todo(Origin.FLOW, Status.OPEN, 8, "v2:step", ScheduleMode.NONE),
                    todo(Origin.MANUAL, Status.DONE, 8, "done", ScheduleMode.NONE))) {
                snapshot(row);
                var error = assertThrows(TodoConflictException.class, () -> mutations.manageAssign(1, ACTION));
                assertEquals("error.todo.status", error.getMessage());
            }
            access.verify(() -> TodoAccess.permit(WORKBENCH_TODO_MANAGE), times(2));
            verify(repository, never()).assign(any(), any(), any());
        }
    }

    @Test
    void missingVersionOrInvalidAssigneeCannotTriggerWrite() {
        var row = todo(Origin.MANUAL, Status.OPEN, 8, "manual", ScheduleMode.NONE);
        snapshot(row);
        try (var access = mockStatic(TodoAccess.class)) {
            assertThrows(TodoNotFoundException.class, () -> mutations.assign(1, ACTION, 7));
            access.when(() -> TodoAccess.can(WORKBENCH_TODO_ASSIGN)).thenReturn(true);
            var unversioned = new Action(null, null, 9);
            var error = assertThrows(TodoConflictException.class, () -> mutations.assign(1, unversioned, 7));
            assertEquals("error.todo.version", error.getMessage());
            for (Integer assignee : new Integer[]{null, 0}) {
                var invalid = new Action(3L, null, assignee);
                assertThrows(TodoAssigneeException.class, () -> mutations.assign(1, invalid, 7));
            }
            verify(repository, never()).person(anyInt(), anyBoolean(), anyBoolean());
            verify(repository, never()).assign(any(), any(), any());
        }
    }

    @Test
    void editingAssigneeChecksPermissionBeforeReadingTheNewPerson() {
        var row = todo(Origin.MANUAL, Status.OPEN, 8, "manual", ScheduleMode.NONE);
        snapshot(row);
        var patch = JSON.createObjectNode().put("assigneeUserId", 9).put("version", 3);
        try (var access = mockStatic(TodoAccess.class)) {
            access.when(() -> TodoAccess.permit(WORKBENCH_TODO_ASSIGN)).thenThrow(new SecurityException());
            assertThrows(SecurityException.class, () -> mutations.edit(1, patch, 7));
            verify(repository, never()).person(anyInt(), anyBoolean(), anyBoolean());
            verify(repository, never()).edit(any(), any(), any(), any(), any());
            access.when(() -> TodoAccess.permit(WORKBENCH_TODO_ASSIGN)).thenAnswer(invocation -> null);
            var person = new Person(9, "新负责人");
            when(repository.person(9, true, false)).thenReturn(Optional.of(person));
            var updated = todo(Origin.MANUAL, Status.OPEN, 9, "manual", ScheduleMode.NONE);
            when(repository.find(1L)).thenReturn(Optional.of(row), Optional.of(updated));
            var result = mutations.edit(1, patch, 7);
            assertTrue(result.changed());
            assertEquals(9, result.after().assigneeUserId());
            verify(repository).edit(eq(row), any(), eq(person), any(), eq(schedule.now()));
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"startDate", "endDate", "dueDate", "marketCode", "tradeBaseDate",
            "startTradeOffset", "endTradeOffset", "dueTradeOffset"})
    void anyTradingScheduleChangeRequiresNewPreview(String field) {
        snapshot(todo(Origin.MANUAL, Status.OPEN, 8, "manual", ScheduleMode.TRADING));
        var patch = JSON.createObjectNode().put("version", 3);
        if (field.endsWith("Date")) patch.put(field, "2026-12-14");
        else if (field.endsWith("Offset")) patch.put(field, 2);
        else patch.put(field, "SZ");
        try (var access = mockStatic(TodoAccess.class)) {
            var error = assertThrows(BadRequestException.class, () -> mutations.edit(1, patch, 7));
            assertEquals("error.todo.schedule-preview-required", error.getMessage());
            access.verify(() -> TodoAccess.can(WORKBENCH_TODO_ASSIGN));
        }
        verifyNoInteractions(calendar, dimensions);
        verify(repository, never()).edit(any(), any(), any(), any(), any());
    }

    @Test
    void reconfirmingSameOffsetsPersistsChangedTradingDates() {
        var row = todo(Origin.MANUAL, Status.OPEN, 8, "manual", ScheduleMode.TRADING);
        snapshot(row);
        var next = BASE.plusDays(3);
        var dates = new Dates(next, next, next);
        var patch = JSON.createObjectNode().put("version", 3);
        patch.set("preview", JSON.valueToTree(dates));
        when(calendar.scheduleOffsets("SH", row.tradeBaseDate(), Set.of(1)))
                .thenReturn(new TradingCalendarService.ScheduleOffsets(2, Map.of(1, next)));
        try (var access = mockStatic(TodoAccess.class)) {
            assertTrue(mutations.edit(1, patch, 7).changed());
            access.verify(() -> TodoAccess.can(WORKBENCH_TODO_ASSIGN));
        }
        verify(repository).edit(eq(row), any(), any(), eq(new TodoSchedule.Resolved(dates, 2L)), eq(schedule.now()));
    }

    @Test
    void aggregateReplayDoesNotRepeatInsertionOrAudit() {
        var row = todo(Origin.MANUAL, Status.OPEN, 8, "manual", ScheduleMode.NONE);
        var creation = new TodoRepository.Creation(Origin.MANUAL, 7, "发起人", null, "scope", "hash", null, Map.of());
        var write = JSON.readValue("{\"requestKey\":\"manual\"}", Write.class);
        when(repository.byRequest("scope", "manual")).thenReturn(Optional.of(new TodoRepository.Existing(row, "hash")));
        var result = mutations.createInAggregate(write, creation);
        assertFalse(result.changed());
        assertSame(row, result.after());
        verify(repository).byRequest("scope", "manual");
        verifyNoMoreInteractions(repository);
        verifyNoInteractions(audit, dimensions, calendar);
    }
}
