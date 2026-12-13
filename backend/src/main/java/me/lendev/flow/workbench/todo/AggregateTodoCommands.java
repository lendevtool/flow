package me.lendev.flow.workbench.todo;

import static me.lendev.flow.workbench.todo.TodoModels.*;
import static me.lendev.flow.workbench.todo.TodoService.*;

import java.util.Map;
import java.util.Objects;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import me.lendev.flow.common.exception.BadRequestException;
import org.springframework.stereotype.Component;

/**
 * 在流程或周期规则父事务中执行子待办操作，不单独开启审计。
 */
@Component
@RequiredArgsConstructor
@Slf4j
class AggregateTodoCommands {
    private final TodoRepository repository;
    private final TodoMutations mutations;
    private final TodoSchedule schedule;
    private final TodoQueries queries;
    private final TodoRequestIdentity identity;

    /**
     * 为已锁定的周期规则写入一个期次，复用调用方的业务及审计事务。
     * 同一规则、修订号与锚点已存在实例时幂等返回。
     */
    Todo createSeriesOccurrence(SeriesOccurrence period, int ownerId, String ownerName,
                                Write input, Dates dates) {
        var prior = repository.occurrence(period.seriesId(), period.revision(), period.anchor());
        if (prior.isPresent()) {
            return prior.get();
        }
        Write request = normalize(withKey(input, null), null);
        Long market = request.marketCode() == null ? null : repository.marketId(request.marketCode());
        var creation = new TodoRepository.Creation(Origin.SERIES, ownerId, ownerName, null,
                null, null, new TodoRepository.Period(period.seriesId(), period.revision(), period.anchor(),
                period.occurrence()), Map.of());
        Todo todo = mutations.insert(request, creation, new TodoSchedule.Resolved(dates, market), true);
        log.info("周期待办实例生成，规则 ID={}，修订号={}，锚点={}，待办 ID={}", period.seriesId(), period.revision(),
                period.anchor(), todo.id());
        return todo;
    }

    /**
     * 为流程节点创建待办，当前事务必须由流程服务开启。
     * 激活标识已存在且内容摘要一致时幂等返回原待办。
     *
     * @param flowId        流程实例 ID
     * @param activationKey 节点激活标识，作为幂等请求键
     * @throws TodoConflictException 激活标识重复但内容不一致
     */
    Todo createFlowNode(long flowId, String activationKey, Integer ownerId, String ownerName, Write input) {
        requireKey(activationKey);
        Write request = normalize(withKey(input, activationKey), null);
        var source = new Source(WORKFLOW, PROCESS_INSTANCE, Long.toString(flowId), ownerId);
        String hash = identity.hash(request, source);
        var prior = repository.byRequest(WORKFLOW_SCOPE, activationKey);
        if (prior.isPresent()) {
            return replay(prior.get(), hash);
        }
        var creation = new TodoRepository.Creation(Origin.FLOW, ownerId, ownerName, source, WORKFLOW_SCOPE, hash,
                null, Map.of());
        Todo todo = mutations.insert(request, creation, schedule.resolve(request), true);
        log.info("流程节点待办创建，流程实例 ID={}，激活标识={}，待办 ID={}", flowId, activationKey, todo.id());
        return todo;
    }

    /**
     * 关闭指定流程实例和激活标识所属的待办。
     * 已处于目标状态时幂等返回，其他已关闭状态视为冲突。
     *
     * @param target 目标状态，必须为已关闭状态（DONE/CANCELLED）
     * @throws TodoConflictException 待办已关闭且与目标状态不同
     * @throws TodoNotFoundException 待办不存在或与流程实例、激活标识不匹配
     */
    Todo closeFlowNode(long flowId, String activationKey, long todoId, Status target, int actor, String reason) {
        if (target == null || !target.closed()) {
            throw BadRequestException.localized(INVALID_REQUEST);
        }
        var before = lockFlow(flowId, activationKey, todoId);
        if (before.status() == target) {
            return before;
        }
        if (before.status().closed()) {
            throw new TodoConflictException("error.todo.status");
        }
        boolean cancelled = target == Status.CANCELLED;
        repository.transition(before, target, actor, cancelled ? "FLOW_CANCEL" : null,
                cancelled ? TodoMutations.reason(reason) : null, schedule.now());
        log.info("流程节点待办关闭，流程实例 ID={}，待办 ID={}，目标状态={}", flowId, todoId, target);
        return mutations.get(todoId);
    }

    /**
     * 在流程事务中锁定并读取节点待办，供聚合审计取得变更前快照。
     */
    Todo readFlowNode(long flowId, String activationKey, long todoId) {
        return lockFlow(flowId, activationKey, todoId);
    }

    /**
     * 由流程服务同步节点的当前负责人，负责人未变化时不产生写入。
     *
     * @throws TodoConflictException 待办已关闭
     * @throws TodoAssigneeException 新负责人不存在或已停用
     */
    Todo assignFlowNode(long flowId, String activationKey, long todoId, int assigneeId) {
        var before = lockFlow(flowId, activationKey, todoId);
        if (before.status().closed()) {
            throw new TodoConflictException("error.todo.status");
        }
        var person = queries.requireActiveUser(assigneeId);
        if (before.assigneeUserId() != person.id()) {
            repository.assign(before, person, schedule.now());
            log.info("流程节点待办负责人同步，待办 ID={}，新负责人 ID={}", todoId, person.id());
        }
        return mutations.get(todoId);
    }

    private Todo lockFlow(long flowId, String activationKey, long todoId) {
        var row = repository.lock(todoId).orElseThrow(TodoNotFoundException::new);
        if (row.origin() != Origin.FLOW || !WORKFLOW.equals(row.sourceModule())
                || !PROCESS_INSTANCE.equals(row.businessType()) || !Long.toString(flowId).equals(row.businessId())
                || !Objects.equals(activationKey, row.requestKey())) {
            throw new TodoNotFoundException();
        }
        return row;
    }

    private static Write withKey(Write request, String key) {
        return new Write(key, request.title(), request.description(), request.assigneeUserId(), request.priority(),
                request.scheduleMode(), request.startDate(), request.endDate(), request.dueDate(), request.marketCode(),
                request.tradeBaseDate(), request.startTradeOffset(), request.endTradeOffset(), request.dueTradeOffset(),
                request.dimensions(), request.preview(), request.version());
    }
}
