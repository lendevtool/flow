package me.lendev.flow.workbench.flow;

import static me.lendev.flow.common.auth.PermissionCode.*;
import static me.lendev.flow.workbench.flow.FlowModels.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;

import jakarta.validation.Validator;
import me.lendev.flow.audit.AuditParticipants;
import me.lendev.flow.common.exception.BadRequestException;
import me.lendev.flow.workbench.todo.TodoAccess;
import me.lendev.flow.workbench.todo.TodoBusinessSource;
import me.lendev.flow.workbench.todo.TodoConflictException;
import me.lendev.flow.workbench.todo.TodoModels.Source;
import me.lendev.flow.workbench.todo.TodoSchedule;
import me.lendev.flow.workbench.todo.TodoService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import tools.jackson.databind.json.JsonMapper;

/**
 * 固定步骤流程的发起重放、权限投影与写入前置条件。
 */
class FlowServiceTest {
    private static final Source SOURCE = new Source("orders", "order", "17", 7);
    private static final Start START = new Start("request", 11, "审批", null, null);
    private static final Step STEP = new Step(1, "审核", 7, 1);
    private final FlowRepository repository = mock(FlowRepository.class);
    private final FlowStarter starter = mock(FlowStarter.class);
    private final TodoService todos = mock(TodoService.class);
    private final TodoSchedule schedule = mock(TodoSchedule.class);
    private final TodoBusinessSource module = mock(TodoBusinessSource.class);
    private final FlowService service = new FlowService(repository, starter, todos, schedule,
            new JsonMapper(), mock(Validator.class), List.of(module));

    private static Run running(StepStatus first) {
        var previous = new Node(1, "申请", 7, "甲", 1, "first", 91L, first, null);
        var current = new Node(2, "审核", 8, "乙", 2, "second", 92L, StepStatus.ACTIVE, null);
        return new Run(21, 11, "审批", 7, "甲", SOURCE, Map.of(), List.of(previous, current),
                2, RunStatus.RUNNING, 3, null);
    }

    private void allowLaunch() {
        var published = new Definition(11, "review", 1, "审批", DefinitionStatus.PUBLISHED,
                List.of(STEP, new Step(2, "复核", 8, 2)), 1);
        when(repository.definition(11, false)).thenReturn(Optional.of(published));
        when(module.module()).thenReturn("orders");
        when(module.mayCreate(SOURCE, 7)).thenReturn(true);
        when(module.mayCreate(SOURCE, 8)).thenReturn(true);
    }

    @Test
    void unchangedDraftIsReplayedAndOnlyContiguousChangedStepsAreWritten() {
        var now = LocalDateTime.of(2026, 12, 13, 9, 0);
        when(schedule.now()).thenReturn(now);
        var draft = new Definition(11, "review", 1, "审批", DefinitionStatus.DRAFT, List.of(STEP), 3);
        when(repository.definition(11, true)).thenReturn(Optional.of(draft));
        var gap = new EditDefinition("审批", List.of(new Step(2, "审核", 7, 1)), 3L);
        var same = new EditDefinition(" 审批 ", List.of(new Step(1, " 审核 ", 7, 1)), 3L);
        var edit = new EditDefinition("审批", List.of(new Step(1, "审核", 7, 2)), 3L);
        try (var access = mockStatic(TodoAccess.class)) {
            var failure = assertThrows(BadRequestException.class, () -> service.editDefinition(11, gap));
            assertEquals("error.flow.steps", failure.getMessage());
            assertSame(draft, service.editDefinition(11, same).after());
            verify(repository, never()).updateDefinition(any(), anyLong(), any());
            var updated = service.editDefinition(11, edit).after();
            assertEquals(4L, updated.version());
            assertEquals(edit.steps(), updated.steps());
            verify(repository).updateDefinition(updated, 3L, now);
            access.verify(() -> TodoAccess.permit(WORKBENCH_TODO_FLOW_MANAGE), times(3));
        }
    }

    @Test
    void aggregateLaunchNormalizesSourceAndDropsOnlyUnselectedDimensions() {
        allowLaunch();
        var dimensions = new HashMap<Integer, Long>();
        dimensions.put(3, null);
        dimensions.put(1, 42L);
        var input = new Start("request", 11, " 审批 ", null, dimensions);
        var source = new Source("orders", " order ", " 17 ", 7);
        var row = running(StepStatus.DONE);
        when(starter.startInAggregate(any())).thenReturn(FlowAuditHandler.RunChange.replay(row));
        try (var audit = mockStatic(AuditParticipants.class)) {
            audit.when(AuditParticipants::active).thenReturn(true);
            assertEquals(new Started(21, RunStatus.RUNNING, 3), service.startFromBusiness(source, input));
        }
        var launch = ArgumentCaptor.forClass(Launch.class);
        verify(starter).startInAggregate(launch.capture());
        verifyNoMoreInteractions(starter);
        assertEquals(SOURCE, launch.getValue().source());
        assertEquals("MODULE:orders", launch.getValue().scope());
        assertEquals(new Start("request", 11, "审批", Map.of(), Map.of(1, 42L)), launch.getValue().request());
        verify(module).mayCreate(SOURCE, 7);
        verify(module).mayCreate(SOURCE, 8);
    }

    @Test
    void independentInsertCollisionReplaysMatchingWinnerOnlyAfterSecondLookup() {
        allowLaunch();
        var winner = new AtomicReference<RequestMatch>();
        when(repository.byRequest("MODULE:orders", "request")).thenAnswer(call -> Optional.ofNullable(winner.get()));
        when(starter.start(any())).thenAnswer(call -> {
            var launch = call.getArgument(0, Launch.class);
            winner.set(new RequestMatch(running(StepStatus.DONE), launch.hash()));
            throw new DuplicateKeyException("request");
        });
        assertEquals(new Started(21, RunStatus.RUNNING, 3), service.startFromBusiness(SOURCE, START));
        verify(repository, times(2)).byRequest("MODULE:orders", "request");
        verify(starter).start(any());
    }

    @Test
    void collisionWithoutWinnerPreservesOriginalStorageFailure() {
        allowLaunch();
        var duplicate = new DuplicateKeyException("request");
        when(starter.start(any())).thenThrow(duplicate);
        assertSame(duplicate, assertThrows(DuplicateKeyException.class, () -> service.startFromBusiness(SOURCE, START)));
        verify(repository, times(2)).byRequest("MODULE:orders", "request");
    }

    @Test
    void collisionInsideOuterTransactionIsNotReplayedFromItsSnapshot() {
        allowLaunch();
        when(starter.start(any())).thenThrow(new DuplicateKeyException("request"));
        try (var tx = mockStatic(TransactionSynchronizationManager.class)) {
            tx.when(TransactionSynchronizationManager::isActualTransactionActive).thenReturn(true);
            var conflict = assertThrows(TodoConflictException.class, () -> service.startFromBusiness(SOURCE, START));
            assertEquals("error.todo.request-key", conflict.getMessage());
        }
        verify(repository).byRequest("MODULE:orders", "request");
    }

    @ParameterizedTest
    @ValueSource(strings = {"WAITING", "CANCELLED", "ACTIVE"})
    void completionRequiresCurrentActiveNode(StepStatus first) {
        when(repository.run(21, true)).thenReturn(Optional.of(running(first)));
        var request = new Complete(91, 3L);
        try (var access = mockStatic(TodoAccess.class)) {
            access.when(TodoAccess::viewer).thenReturn(7);
            var conflict = assertThrows(TodoConflictException.class, () -> service.complete(21, request));
            assertEquals("error.flow.state", conflict.getMessage());
            access.verify(() -> TodoAccess.permit(WORKBENCH_TODO_CALENDAR));
        }
        verifyNoInteractions(todos, starter);
        verify(repository, never()).writeRun(any(), anyLong(), any());
    }

    @Test
    void assignmentRejectsMissingVersionPastAndNonexistentStepsBeforeTodoLookup() {
        when(repository.run(21, true)).thenReturn(Optional.of(running(StepStatus.DONE)));
        try (var access = mockStatic(TodoAccess.class)) {
            access.when(TodoAccess::viewer).thenReturn(7);
            access.when(() -> TodoAccess.can(WORKBENCH_TODO)).thenReturn(true);
            var missing = new Assign(2, 8, null);
            assertEquals("error.todo.version", assertThrows(TodoConflictException.class,
                    () -> service.assign(21, missing)).getMessage());
            for (int step : List.of(1, 3)) {
                var invalid = new Assign(step, 8, 3L);
                assertEquals("error.flow.state", assertThrows(TodoConflictException.class,
                        () -> service.assign(21, invalid)).getMessage());
            }
            access.verify(() -> TodoAccess.permit(WORKBENCH_TODO_ASSIGN), times(3));
        }
        verifyNoInteractions(todos);
        verify(repository, never()).writeRun(any(), anyLong(), any());
    }

    @Test
    void assignmentActionRequiresOwnerWithPermissionOrManager() {
        var row = running(StepStatus.DONE);
        try (var access = mockStatic(TodoAccess.class)) {
            access.when(TodoAccess::viewer).thenReturn(7);
            assertEquals(List.of("cancel"), service.currentViewerProgress(row).allowedActions());
            access.when(() -> TodoAccess.can(WORKBENCH_TODO_ASSIGN)).thenReturn(true);
            assertEquals(List.of("cancel", "assign"), service.currentViewerProgress(row).allowedActions());
            access.when(TodoAccess::viewer).thenReturn(8);
            var assignee = service.currentViewerProgress(row);
            assertEquals(List.of("complete"), assignee.allowedActions());
            assertNull(assignee.steps().getFirst().todoId());
            assertNull(assignee.steps().getFirst().dueOffsetDays());
            access.when(TodoAccess::viewer).thenReturn(9);
            access.when(() -> TodoAccess.can(WORKBENCH_TODO_ASSIGN)).thenReturn(false);
            access.when(() -> TodoAccess.can(WORKBENCH_TODO_FLOW_MANAGE)).thenReturn(true);
            var manager = service.currentViewerProgress(row);
            assertEquals(List.of("cancel", "assign"), manager.allowedActions());
            assertEquals(91L, manager.steps().getFirst().todoId());
        }
    }
}
