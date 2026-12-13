package me.lendev.flow.workbench.todo;

import static me.lendev.flow.common.auth.PermissionCode.WORKBENCH_TODO_ASSIGN;
import static me.lendev.flow.workbench.todo.TodoModels.*;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import me.lendev.flow.common.exception.BadRequestException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 待办查询、命令分发及业务模块接入。
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class TodoService {
    static final String WORKFLOW = "workflow";
    static final String PROCESS_INSTANCE = "PROCESS_INSTANCE";
    static final String WORKFLOW_SCOPE = "MODULE:" + WORKFLOW;
    static final String INVALID_SOURCE = "error.todo.source";
    static final String INVALID_REQUEST = "error.todo.request";

    private final TodoQueries todoQueries;
    private final BusinessTodoCommands businessTodoCommands;
    private final AggregateTodoCommands aggregateTodoCommands;

    /**
     * 分页查询待办并附带各范围计数与个人标记。
     *
     * @param query  筛选与分页条件
     * @param viewer 当前登录人 ID，用于可见性与个人标记
     * @return 当前页记录、当前范围总数及全部范围计数
     */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public TodoPage list(TodoQuery query, int viewer) {
        return todoQueries.list(query, viewer);
    }

    /**
     * 日历视图查询，日期区间必须完整且跨度小于 42 天。
     *
     * @throws BadRequestException 区间缺失或跨度超限
     */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public List<CalendarTodo> calendar(TodoQuery query, int viewer) {
        return todoQueries.calendar(query, viewer);
    }

    /**
     * 按公共或个人维度槽位分组统计，按总数倒序返回。
     *
     * @param groupBy 形如 public:1 或 personal:2 的分组标识
     * @throws BadRequestException 分组标识不合法
     */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public List<Statistic> statistics(TodoQuery query, String groupBy, int viewer) {
        return todoQueries.statistics(query, groupBy, viewer);
    }

    /**
     * 批量筛选当前用户可见的待办 ID，供关联业务按权限展示。
     */
    public Set<Long> visibleIds(List<Long> ids, int viewer) {
        return todoQueries.visibleIds(ids, viewer);
    }

    /**
     * 查询待办详情，附带个人标记、可用操作与业务跳转链接。
     *
     * @throws TodoNotFoundException 待办不存在或当前人不是负责人/发起人
     */
    public Todo detail(long id, int viewer) {
        return todoQueries.detail(id, viewer);
    }

    /**
     * 手动创建待办，以请求键幂等；改派他人需待办改派权限。
     */
    Todo create(Write input, int viewer) {
        return businessTodoCommands.create(input, viewer);
    }

    /**
     * 由登记的同应用业务模块创建待办，重试须沿用原请求键。
     * 请求键已存在且内容摘要一致时幂等返回原待办。
     *
     * @param source 业务来源标识，module 必须已登记且不能为 workflow
     * @param input  待办内容，必须携带请求键
     * @return 新建或幂等命中的待办
     * @throws BadRequestException   来源未登记、无权创建或参数不合法
     * @throws TodoConflictException 请求键重复但内容不一致
     */
    public Todo createFromBusiness(Source source, Write input) {
        return businessTodoCommands.createFromBusiness(source, input);
    }

    /**
     * 周期规则期次，以规则、修订号和基准日作为幂等标识。
     */
    public record SeriesOccurrence(long seriesId, int revision, LocalDate anchor, LocalDate occurrence) {
    }

    /**
     * 为已锁定的周期规则写入一个期次，复用调用方的业务及审计事务。
     * 同一规则、修订号与锚点已存在实例时幂等返回。
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public Todo createSeriesOccurrence(SeriesOccurrence period, int ownerId, String ownerName,
                                       Write input, Dates dates) {
        return aggregateTodoCommands.createSeriesOccurrence(period, ownerId, ownerName, input, dates);
    }

    /**
     * 为流程节点创建待办，当前事务必须由流程服务开启。
     * 激活标识已存在且内容摘要一致时幂等返回原待办。
     *
     * @param flowId        流程实例 ID
     * @param activationKey 节点激活标识，作为幂等请求键
     * @throws TodoConflictException 激活标识重复但内容不一致
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public Todo createFlowNode(long flowId, String activationKey, Integer ownerId, String ownerName, Write input) {
        return aggregateTodoCommands.createFlowNode(flowId, activationKey, ownerId, ownerName, input);
    }

    /**
     * 关闭指定流程实例和激活标识所属的待办。
     * 已处于目标状态时幂等返回，其他已关闭状态视为冲突。
     *
     * @param target 目标状态，必须为已关闭状态（DONE/CANCELLED）
     * @throws TodoConflictException 待办已关闭且与目标状态不同
     * @throws TodoNotFoundException 待办不存在或与流程实例、激活标识不匹配
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public Todo closeFlowNode(long flowId, String activationKey, long todoId, Status target, int actor, String reason) {
        return aggregateTodoCommands.closeFlowNode(flowId, activationKey, todoId, target, actor, reason);
    }

    /**
     * 在流程事务中锁定并读取节点待办，供聚合审计取得变更前快照。
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public Todo readFlowNode(long flowId, String activationKey, long todoId) {
        return aggregateTodoCommands.readFlowNode(flowId, activationKey, todoId);
    }

    /**
     * 由流程服务同步节点的当前负责人，负责人未变化时不产生写入。
     *
     * @throws TodoConflictException 待办已关闭
     * @throws TodoAssigneeException 新负责人不存在或已停用
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public Todo assignFlowNode(long flowId, String activationKey, long todoId, int assigneeId) {
        return aggregateTodoCommands.assignFlowNode(flowId, activationKey, todoId, assigneeId);
    }

    /**
     * 校验负责人仍为有效账号并取得姓名快照。
     */
    public Person requireActiveUser(int id) {
        return todoQueries.requireActiveUser(id);
    }

    /**
     * 取得已存在账号的姓名快照。
     */
    public Person requireUser(int id) {
        return todoQueries.requireUser(id);
    }

    List<Person> assignees() {
        return todoQueries.assignees();
    }

    Todo withCurrentViewer(Todo todo, int viewer) {
        return todoQueries.withCurrentViewer(todo, viewer);
    }

    static void requireVisible(Todo todo, int viewer) {
        if (todo.assigneeUserId() != viewer && !Objects.equals(todo.ownerUserId(), viewer)) {
            throw new TodoNotFoundException();
        }
    }

    static boolean isRoleWorkflow(Todo todo) {
        return todo.origin() == Origin.FLOW && todo.requestKey() != null && todo.requestKey().startsWith("v2:");
    }

    static List<String> allowed(Todo todo, int viewer) {
        if (todo.status().closed()) {
            return List.of();
        }
        boolean assigned = todo.assigneeUserId() == viewer;
        if (todo.origin() == Origin.FLOW) {
            return assigned && !isRoleWorkflow(todo) ? List.of("complete") : List.of();
        }
        List<String> actions = new ArrayList<>(5);
        if (assigned) {
            if (todo.status() == Status.OPEN) {
                actions.add("start");
            }
            actions.add("complete");
        }
        if (Objects.equals(todo.ownerUserId(), viewer)) {
            actions.add("edit");
            actions.add("cancel");
            if (TodoAccess.can(WORKBENCH_TODO_ASSIGN)) {
                actions.add("assign");
            }
        }
        return List.copyOf(actions);
    }

    /**
     * 幂等回放：请求键命中且内容摘要一致时返回原待办，不一致视为冲突。
     *
     * @throws TodoConflictException 相同请求键携带了不同内容
     */
    static Todo replay(TodoRepository.Existing existing, String hash) {
        if (!Objects.equals(existing.hash(), hash)) {
            log.info("待办幂等回放失败，请求键相同但内容不一致，待办 ID={}", existing.todo().id());
            throw new TodoConflictException("error.todo.request-key");
        }
        return existing.todo();
    }

    static Write content(Write request) {
        return new Write(null, request.title(), request.description(), request.assigneeUserId(), request.priority(),
                request.scheduleMode(), request.startDate(), request.endDate(), request.dueDate(), request.marketCode(),
                request.tradeBaseDate(), request.startTradeOffset(), request.endTradeOffset(), request.dueTradeOffset(),
                request.dimensions(), null, null);
    }

    static Write normalize(Write input, Integer fallbackAssignee) {
        if (invalidText(input.title(), 200) || input.description() != null && input.description().length() > 10000) {
            throw BadRequestException.localized(INVALID_REQUEST);
        }
        Integer assignee = input.assigneeUserId() == null ? fallbackAssignee : input.assigneeUserId();
        if (assignee == null || assignee < 1) {
            throw new TodoAssigneeException();
        }
        String priority = input.priority() == null ? Priority.NORMAL.name() : input.priority();
        try {
            Priority.valueOf(priority);
        } catch (IllegalArgumentException invalid) {
            throw BadRequestException.localized(INVALID_REQUEST);
        }
        var dimensions = normalizeDimensions(input.dimensions());
        String market = input.marketCode();
        market = market == null || market.isBlank() ? null : market.strip().toUpperCase(Locale.ROOT);
        String description = input.description() == null || input.description().isBlank() ? null : input.description();
        return new Write(input.requestKey(), input.title().strip(), description, assignee, priority,
                TodoSchedule.mode(input).name(), input.startDate(), input.endDate(), input.dueDate(), market,
                input.tradeBaseDate(), input.startTradeOffset(), input.endTradeOffset(), input.dueTradeOffset(),
                dimensions, input.preview(), input.version());
    }

    private static Map<Integer, Long> normalizeDimensions(Map<Integer, Long> values) {
        Map<Integer, Long> dimensions = new TreeMap<>();
        if (values != null) {
            values.forEach((slot, value) -> {
                if (slot == null || slot < 1 || slot > 5 || value != null && value < 1) {
                    throw BadRequestException.localized(INVALID_REQUEST);
                }
                if (value != null) {
                    dimensions.put(slot, value);
                }
            });
        }
        return dimensions;
    }

    static void requireKey(String key) {
        if (key == null || !key.matches("[!-~]{1,128}")) {
            throw BadRequestException.localized("error.todo.request-key-required");
        }
    }

    static boolean invalidText(String value, int limit) {
        return value == null || value.isBlank() || value.strip().length() > limit;
    }
}
