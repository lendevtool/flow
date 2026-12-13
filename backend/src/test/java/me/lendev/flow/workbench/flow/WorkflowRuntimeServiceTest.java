package me.lendev.flow.workbench.flow;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import me.lendev.flow.audit.AuditSnapshots;
import me.lendev.flow.common.exception.BadRequestException;
import me.lendev.flow.field.FieldValidator;
import me.lendev.flow.workbench.flow.FlowModels.DefinitionStatus;
import me.lendev.flow.workbench.flow.FlowModels.RunStatus;
import me.lendev.flow.workbench.flow.WorkflowDefinitionModels.Mode;
import me.lendev.flow.workbench.flow.WorkflowDefinitionModels.Node;
import me.lendev.flow.workbench.flow.WorkflowDefinitionModels.View;
import me.lendev.flow.workbench.flow.WorkflowRuntimeModels.Action;
import me.lendev.flow.workbench.flow.WorkflowRuntimeModels.Operation;
import me.lendev.flow.workbench.flow.entity.FlowInstance;
import me.lendev.flow.workbench.flow.entity.WorkflowAttempt;
import me.lendev.flow.workbench.flow.entity.WorkflowEvent;
import me.lendev.flow.workbench.flow.entity.WorkflowTask;
import me.lendev.flow.workbench.todo.TodoAccess;
import me.lendev.flow.workbench.todo.TodoAuditHandler;
import me.lendev.flow.workbench.todo.TodoConflictException;
import me.lendev.flow.workbench.todo.TodoModels.Source;
import me.lendev.flow.workbench.todo.TodoNotFoundException;
import me.lendev.flow.workbench.todo.TodoSchedule;
import me.lendev.flow.workbench.todo.TodoService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.MockedStatic;
import tools.jackson.databind.json.JsonMapper;

/**
 * 通过运行服务和真实的任务、轮次、实例逻辑验证并行会签和来源回调。
 */
class WorkflowRuntimeServiceTest {
    private static final LocalDateTime NOW = LocalDateTime.of(2026, 12, 13, 9, 0);
    private static final Source SOURCE = new Source("orders", "order", "17", 7);
    private static final JsonMapper JSON = new JsonMapper();
    private final WorkflowRuntimeRepository repository = mock(WorkflowRuntimeRepository.class);
    private final WorkflowDefinitionRepository definitions = mock(WorkflowDefinitionRepository.class);
    private final WorkflowBusinessRegistry modules = mock(WorkflowBusinessRegistry.class);
    private final WorkflowBusinessSource module = mock(WorkflowBusinessSource.class);
    private final WorkflowRuntimeNotices notices = mock(WorkflowRuntimeNotices.class);
    private final WorkflowBusinessDelivery delivery = mock(WorkflowBusinessDelivery.class);
    private final WorkflowPeople people = mock(WorkflowPeople.class);
    private final WorkflowAttachments attachments = mock(WorkflowAttachments.class);
    private final TodoService todos = mock(TodoService.class);
    private final WorkflowRuns runs = new WorkflowRuns(repository, definitions, delivery, notices, modules,
            mock(AuditSnapshots.class));
    private final WorkflowTasks tasks = new WorkflowTasks(repository, people, runs, attachments,
            mock(TodoSchedule.class), todos, mock(TodoAuditHandler.class), notices);
    private final WorkflowStages stages = new WorkflowStages(repository, people, modules, runs, tasks);
    private final WorkflowRuntimeService service = new WorkflowRuntimeService(repository, runs, stages, tasks,
            mock(WorkflowQueries.class), people, attachments, mock(FieldValidator.class), notices, modules);
    private final FlowInstance row = new FlowInstance();
    private final WorkflowAttempt root = attempt(10L, "review", null);
    private final WorkflowAttempt joint = attempt(11L, "joint", 10L);
    private final WorkflowAttempt other = attempt(12L, "other", 10L);
    private final WorkflowTask first = task(1, 11L, 7);
    private final WorkflowTask last = task(2, 11L, 8);
    private final WorkflowTask parallel = task(3, 12L, 9);
    private MockedStatic<TodoAccess> access;

    private static WorkflowAttempt attempt(long id, String key, Long parent) {
        var item = new WorkflowAttempt();
        item.setId(id);
        item.setFlowInstanceId(21L);
        item.setNodeKey(key);
        item.setParentNodeInstanceId(parent);
        item.setStageNo(1);
        item.setStatus("ACTIVE");
        return item;
    }

    private static WorkflowTask task(long id, long attempt, int actor) {
        var task = new WorkflowTask();
        task.setId(id);
        task.setNodeInstanceId(attempt);
        task.setTodoId(90L + id);
        task.setAssigneeUserId(actor);
        return task;
    }

    /**
     * 末阶段有两个并行子节点，一个双角色会签，另一个单办。
     */
    @BeforeEach
    void prepareStage() {
        access = mockStatic(TodoAccess.class);
        var nodes = List.of(
                new Node("review", null, 1, "汇总", null, null, null, null, null, null, null, null),
                new Node("joint", "review", 1, "会签", null, List.of("A", "B"), Mode.MULTI_ALL,
                        null, null, null, null, null),
                new Node("other", "review", 2, "复核", "C", null, Mode.BROADCAST, null, null, null, null, null));
        var definition = new View(1, "review", 1, "审批", DefinitionStatus.PUBLISHED, 1, List.of(), nodes, NOW);
        row.setId(21L);
        row.setDefinitionId(1L);
        row.setOwnerUserId(7);
        row.setSourceModule(SOURCE.module());
        row.setBusinessType(SOURCE.type());
        row.setBusinessId(SOURCE.id());
        row.setStatus(RunStatus.RUNNING);
        row.setCurrentStepNo(1);
        row.setVersion(1L);
        row.setFieldValuesJson("{}");
        when(definitions.find(1, false)).thenReturn(Optional.of(definition));
        when(repository.find(21, true)).thenReturn(Optional.of(row));
        when(repository.attempts(21)).thenReturn(List.of(root, joint, other));
        when(repository.tasks(List.of(10L, 11L, 12L))).thenReturn(List.of(first, last, parallel));
        when(repository.json(any())).thenAnswer(call -> JSON.writeValueAsString(call.getArgument(0, Object.class)));
        when(people.now()).thenReturn(NOW);
        when(modules.mayReadInstance(any(), anyInt())).thenReturn(true);
        when(modules.require("orders")).thenReturn(module);
        when(module.mayCreate(eq(SOURCE), anyInt())).thenReturn(true);
    }

    @AfterEach
    void releasePermissions() {
        access.close();
    }

    private static Action submit(WorkflowTask task, long version) {
        return new Action("submit-" + task.getId(), version, task.getTodoId(), null, null, "同意", Map.of());
    }

    @Test
    void onlyFinalCountersignerAfterParallelApprovalCompletesBusinessAndParent() {
        service.submitFromBusiness(SOURCE, 21, 7, submit(first, 1), null);
        assertEquals("APPROVE", first.getResult());
        assertEquals("ACTIVE", joint.getStatus());
        assertEquals(RunStatus.RUNNING, row.getStatus());
        verify(module).beforeSubmit(SOURCE, "joint", 7, Map.of(), null, false);

        service.submitFromBusiness(SOURCE, 21, 9, submit(parallel, 2), JSON.nullNode());
        assertEquals("SUBMIT", parallel.getResult());
        assertEquals("DONE", other.getStatus());
        assertEquals("ACTIVE", root.getStatus());
        assertNull(row.getClosedAt());
        verify(module).beforeSubmit(SOURCE, "other", 9, Map.of(), null, false);

        var records = JSON.createObjectNode().put("quantity", 2);
        service.submitFromBusiness(SOURCE, 21, 8, submit(last, 3), records);
        verify(module).beforeSubmit(SOURCE, "joint", 8, Map.of(), records, true);
        assertEquals("DONE", joint.getStatus());
        assertEquals("DONE", root.getStatus());
        assertEquals(RunStatus.DONE, row.getStatus());
        assertEquals(NOW, row.getClosedAt());
        assertEquals(4L, row.getVersion());

        var captured = ArgumentCaptor.forClass(WorkflowEvent.class);
        verify(repository, times(3)).insert(captured.capture());
        var events = captured.getAllValues();
        assertEquals(List.of("APPROVED", "APPROVED", "COMPLETED"),
                events.stream().map(WorkflowEvent::getEventType).toList());
        verify(notices).enqueueActions(any(), same(events.get(0)), eq(List.of()));
        verify(notices).enqueueActions(any(), same(events.get(1)), eq(List.of(other)));
        verify(notices).enqueueActions(any(), same(events.get(2)), eq(List.of(joint, root)));
        verify(delivery).enqueue(any(), same(events.get(2)));
    }

    @Test
    void completedCountersignWaitsForOtherBranchBeforeClosing() {
        service.submitFromBusiness(SOURCE, 21, 7, submit(first, 1), null);
        service.submitFromBusiness(SOURCE, 21, 8, submit(last, 2), null);
        verify(module).beforeSubmit(SOURCE, "joint", 8, Map.of(), null, false);
        assertEquals("DONE", joint.getStatus());
        assertEquals("ACTIVE", root.getStatus());
        assertEquals(RunStatus.RUNNING, row.getStatus());
        service.submitFromBusiness(SOURCE, 21, 9, submit(parallel, 3), null);
        verify(module).beforeSubmit(SOURCE, "other", 9, Map.of(), null, true);
        assertEquals(RunStatus.DONE, row.getStatus());
    }

    @Test
    void explicitNullRecordsReplayButChangedRecordsConflictWithoutSecondWrite() {
        var action = submit(first, 1);
        service.submitFromBusiness(SOURCE, 21, 7, action, null);
        var event = ArgumentCaptor.forClass(WorkflowEvent.class);
        verify(repository).insert(event.capture());
        when(repository.request(21, action.requestKey())).thenReturn(Optional.of(event.getValue()));
        service.submitFromBusiness(SOURCE, 21, 7, action, JSON.nullNode());
        var changed = JSON.createObjectNode().put("quantity", 3);
        var conflict = assertThrows(TodoConflictException.class,
                () -> service.submitFromBusiness(SOURCE, 21, 7, action, changed));
        assertEquals("error.todo.request-key", conflict.getMessage());
        assertEquals(2L, row.getVersion());
        verify(repository).update(first);
        verify(repository).insert(any(WorkflowEvent.class));
        verify(module).beforeSubmit(SOURCE, "joint", 7, Map.of(), null, false);
    }

    @Test
    void mismatchedSourceCannotSubmitEvenAsTaskOwner() {
        var source = new Source("orders", "order", "18", 7);
        var action = submit(first, 1);
        assertThrows(TodoNotFoundException.class, () -> service.submitFromBusiness(source, 21, 7, action, null));
        verify(repository, never()).request(anyLong(), anyString());
        assertNoChanges();
    }

    @Test
    void cannotRejectWhenNoPreviousTargetIsAllowed() {
        var action = new Action("reject", 1L, 91L, null, "补充材料", null, null);
        var failure = assertThrows(TodoConflictException.class, () -> service.act(21, 7, Operation.REJECT, action));
        assertEquals("error.flow.state", failure.getMessage());
        assertNoChanges();
    }

    @Test
    void assignedParticipantCannotCancelAnotherUsersInstance() {
        var action = new Action("cancel", 1L, null, null, "撤回", null, null);
        assertThrows(TodoNotFoundException.class, () -> service.act(21, 8, Operation.CANCEL, action));
        assertNoChanges();
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = "  ")
    void cancellationRequiresReasonEvenForOwner(String reason) {
        var action = new Action("cancel", 1L, null, null, reason, null, null);
        var failure = assertThrows(BadRequestException.class, () -> service.act(21, 7, Operation.CANCEL, action));
        assertEquals("error.workflow.reason", failure.getMessage());
        assertNoChanges();
    }

    private void assertNoChanges() {
        assertEquals(1L, row.getVersion());
        assertEquals(RunStatus.RUNNING, row.getStatus());
        assertNull(first.getProcessedAt());
        verify(repository, never()).update(any(FlowInstance.class));
        verify(repository, never()).update(any(WorkflowAttempt.class));
        verify(repository, never()).update(any(WorkflowTask.class));
        verify(repository, never()).insert(any(WorkflowEvent.class));
        verifyNoInteractions(delivery, notices, todos);
    }
}
