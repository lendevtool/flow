package me.lendev.flow.workbench.flow;

import static me.lendev.flow.workbench.flow.WorkflowBusinessService.sameSource;

import java.util.Optional;

import lombok.RequiredArgsConstructor;
import me.lendev.flow.common.response.Page;
import me.lendev.flow.workbench.flow.WorkflowBusinessService.HistoryItem;
import me.lendev.flow.workbench.flow.WorkflowBusinessService.Snapshot;
import me.lendev.flow.workbench.flow.WorkflowBusinessService.Stage;
import me.lendev.flow.workbench.flow.WorkflowBusinessService.Summary;
import me.lendev.flow.workbench.flow.WorkflowBusinessService.Task;
import me.lendev.flow.workbench.flow.WorkflowBusinessService.TodoSource;
import me.lendev.flow.workbench.flow.WorkflowRuntimeModels.TaskView;
import me.lendev.flow.workbench.todo.TodoModels.Source;
import me.lendev.flow.workbench.todo.TodoNotFoundException;
import org.springframework.stereotype.Component;

/**
 * 按业务来源鉴权，读取关联流程、可办任务及审批记录。
 */
@Component
@RequiredArgsConstructor
class WorkflowBusinessInstances {

    private final WorkflowInstanceQueries queries;
    private final WorkflowQueries views;
    private final WorkflowRuns runs;
    private final WorkflowRuntimeRepository runtimeRepository;
    private final WorkflowBusinessRegistry modules;

    Snapshot read(Source reference, long id, int actor) {
        return snapshot(authorizedFlow(reference, id, actor), actor);
    }

    Page<Summary> findBySource(Source reference, int viewer, int pageNo, int pageSize) {
        if (!modules.require(reference.module()).mayRead(reference, viewer)) {
            throw new TodoNotFoundException();
        }
        return queries.businessInstances(reference, pageNo, pageSize);
    }

    Optional<TodoSource> findOwnedTodo(long todoId, int actor) {
        if (todoId < 1 || actor < 1) return Optional.empty();
        return runtimeRepository.byTodo(todoId).filter(task -> task.getAssigneeUserId() == actor)
                .flatMap(task -> runtimeRepository.find(runtimeRepository.flowId(task), false))
                .filter(row -> row.getSourceModule() != null)
                .map(row -> new TodoSource(new Source(row.getSourceModule(), row.getBusinessType(), row.getBusinessId(),
                        row.getOwnerUserId()), row.getId()))
                .filter(ref -> modules.require(ref.source().module()).mayRead(ref.source(), actor));
    }

    private WorkflowRun authorizedFlow(Source reference, long id, int actor) {
        if (id < 1 || actor < 1 || !modules.require(reference.module()).mayRead(reference, actor)) {
            throw new TodoNotFoundException();
        }
        var flow = runs.load(id, false);
        if (!sameSource(reference, flow.source())) {
            throw new TodoNotFoundException();
        }
        return flow;
    }

    private Snapshot snapshot(WorkflowRun flow, int actor) {
        var detail = views.detail(flow, actor);
        var fields = modules.visibleValues(flow, actor, null, runtimeRepository.values(flow.row().getFieldValuesJson()));
        var nodes = detail.nodes().stream().map(node -> new Stage(node.nodeKey(), node.stageNo(), node.attemptNo(), node.status(), node.roleName())).toList();
        var tasks = detail.tasks().stream().filter(TaskView::canSubmit).map(task -> new Task(task.id(), task.todoId(), task.nodeKey(),
                task.editableFields(), task.requiredFields(), task.rejectTargets())).toList();
        var history = views.history(flow, actor, 1, 100).getPageData().stream().map(event -> new HistoryItem(event.nodeKey(),
                event.targetNodeKey(), event.type(), event.actorName(), event.reason(), event.opinion(), event.createdAt(),
                event.stepTitle(), event.roleName())).toList();
        return new Snapshot(WorkflowInstanceQueries.summary(flow.row(), flow.definition()), fields, nodes, tasks,
                detail.canCancel(), detail.canRecall(), history, WorkflowBusinessTemplates.schemas(flow.definition()));
    }
}
