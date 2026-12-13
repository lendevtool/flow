package me.lendev.flow.product;

import static me.lendev.flow.product.ProductData.*;
import static me.lendev.flow.product.ProductModels.*;
import static me.lendev.flow.product.ProductRules.*;

import java.util.Comparator;
import java.util.List;

import me.lendev.flow.product.entity.ProductOperationRow;
import me.lendev.flow.product.entity.ProductRow;
import me.lendev.flow.workbench.flow.WorkflowBusinessService.Progress;
import me.lendev.flow.workbench.flow.WorkflowBusinessService.Snapshot;
import me.lendev.flow.workbench.flow.WorkflowBusinessService.Stage;
import me.lendev.flow.workbench.flow.WorkflowBusinessService;

/**
 * 根据已读取的流程进度计算首发节点、当前步骤与可见字段，不访问数据库。
 */
final class ProductLifecycleView {
    private ProductLifecycleView() {
    }

    /**
     * 运维分组节点的固定编码。
     */
    static final String GROUP_KEY = "operation_group";
    /**
     * 节点或步骤状态：未开始。
     */
    static final String NOT_STARTED = "NOT_STARTED";
    /**
     * 节点或步骤状态：办理中。
     */
    static final String ACTIVE = "ACTIVE";
    /**
     * 节点或步骤状态：已完成。
     */
    static final String DONE = "DONE";
    /**
     * 节点或步骤状态：等待指派办理人。
     */
    static final String WAITING_ASSIGNMENT = "WAITING_ASSIGNMENT";
    /**
     * 运维申请状态：审批通过，等待业务结果生效。
     */
    static final String PENDING_EFFECT = "PENDING_EFFECT";
    /**
     * 运维节点状态：可发起。
     */
    static final String AVAILABLE = "AVAILABLE";
    /**
     * 运维申请状态：已被驳回。
     */
    static final String RETURNED = "RETURNED";

    /**
     * 计算首发办理进度文案。
     *
     * @param configuration 商品绑定的配置
     * @param flow          首发流程快照，可为 {@code null}
     * @return 进度文案
     */
    static String launchProgress(Config configuration, Progress flow) {
        if (state(flow, CANCELLED)) return "首发已取消";
        if (state(flow, DONE)) return "待上架生效";
        var stage = flow == null ? null : activeStage(flow.nodes());
        if (stage == null) return "待开始";
        return configuration.nodes().stream().flatMap(node -> node.steps().stream()
                .filter(step -> step.key().equals(stage.nodeKey())).map(step -> node.title() + " · " + step.title()
                        + " · " + roleName(stage, step))).findFirst().orElse("首发办理中");
    }

    /**
     * 构造首发节点视图，分组节点的状态由子节点汇总。
     *
     * @param configuration 商品绑定的配置
     * @param flow          首发流程快照，可为 {@code null}
     * @return 节点视图列表
     */
    static List<NodeView> launchNodes(Config configuration, Progress flow) {
        return configuration.nodes().stream().map(node -> {
            if (!node.steps().isEmpty())
                return new NodeView(node.key(), node.parentKey(), node.title(), segmentStatus(node.steps(), flow), "LAUNCH", null,
                        activeRoles(flow, node.steps()));
            var children = configuration.nodes().stream().filter(child -> node.key().equals(child.parentKey())).toList();
            var statuses = children.stream().map(child -> segmentStatus(child.steps(), flow)).toList();
            String fallback = statuses.contains(DONE) ? ACTIVE : NOT_STARTED;
            String status = statuses.stream().allMatch(DONE::equals) ? DONE
                    : statuses.stream().filter(value -> !DONE.equals(value) && !NOT_STARTED.equals(value)).findFirst()
                    .orElse(fallback);
            var roles = children.stream().flatMap(child -> activeRoles(flow, child.steps()).stream()).distinct().toList();
            return new NodeView(node.key(), null, node.title(), status, "GROUP", null, roles);
        }).toList();
    }

    /**
     * 读取当前办理步骤对应的角色名称。
     *
     * @param flow  流程快照，可为 {@code null}
     * @param steps 步骤配置列表
     * @return 角色名称列表；无在办步骤时为空列表
     */
    static List<String> activeRoles(Progress flow, List<Step> steps) {
        var stage = flow == null ? null : activeStage(flow.nodes());
        if (stage == null) return List.of();
        return steps.stream().filter(step -> step.key().equals(stage.nodeKey())).map(step -> roleName(stage, step)).toList();
    }

    /**
     * 取流程记录的角色名称，缺失时回退为配置的角色编码。
     *
     * @param stage 流程节点记录
     * @param step  步骤配置
     * @return 角色名称或角色编码
     */
    static String roleName(Stage stage, Step step) {
        return stage.roleName() == null || stage.roleName().isBlank() ? step.roleCode() : stage.roleName();
    }

    /**
     * 汇总一组步骤的状态。
     *
     * @param steps 步骤配置列表
     * @param flow  流程快照，可为 {@code null}
     * @return 汇总状态
     */
    static String segmentStatus(List<Step> steps, Progress flow) {
        var statuses = steps.stream().map(step -> stageStatus(flow == null ? List.of() : flow.nodes(), step.key())).toList();
        if (statuses.stream().allMatch(DONE::equals)) return DONE;
        if (statuses.contains(ACTIVE)) return ACTIVE;
        if (statuses.contains(WAITING_ASSIGNMENT)) return WAITING_ASSIGNMENT;
        if (statuses.contains(CANCELLED)) return CANCELLED;
        return NOT_STARTED;
    }

    /**
     * 读取单个步骤的状态；驳回后并行保留的历史轮次不计入当前轮。
     *
     * @param nodes 流程节点轮次
     * @param key   步骤编码
     * @return 步骤状态
     */
    static String stageStatus(List<Stage> nodes, String key) {
        var stage = nodes.stream().filter(item -> item.nodeKey().equals(key)).max(Comparator.comparingInt(Stage::attemptNo)).orElse(null);
        if (stage == null) return NOT_STARTED;
        int current = nodes.stream().filter(ProductLifecycleView::currentStage).findFirst().map(Stage::stageNo).orElse(Integer.MAX_VALUE);
        // 驳回后并行保留历史轮次。仅当前游标之前的已完成步骤计入这一轮。
        if (stage.stageNo() > current) return NOT_STARTED;
        return stage.status();
    }

    /**
     * 判断节点记录是否为当前游标所在步骤。
     *
     * @param step 节点记录
     * @return 处于办理中或等待指派时返回 {@code true}
     */
    static boolean currentStage(Stage step) {
        return ACTIVE.equals(step.status()) || WAITING_ASSIGNMENT.equals(step.status());
    }

    /**
     * 读取当前办理中的节点记录。
     *
     * @param nodes 流程节点轮次
     * @return 当前节点记录；无在办步骤时返回 {@code null}
     */
    static Stage activeStage(List<Stage> nodes) {
        return nodes.stream().filter(ProductLifecycleView::currentStage).findFirst().orElse(null);
    }

    /**
     * 读取当前办理步骤编码。
     *
     * @param flow 流程快照，可为 {@code null}
     * @return 步骤编码；无在办步骤时返回 {@code null}
     */
    static String stepKey(Snapshot flow) {
        var stage = flow == null ? null : activeStage(flow.nodes());
        return stage == null ? null : stage.nodeKey();
    }

    /**
     * 判断流程实例是否处于指定状态。
     *
     * @param flow   流程快照，可为 {@code null}
     * @param status 状态名
     * @return 状态一致时返回 {@code true}
     */
    static boolean state(Progress flow, String status) {
        return flow != null && status.equals(flow.status().name());
    }

    /**
     * 决定工作页选中的节点：优先使用前端请求，其次按商品状态和流程进度推断。
     *
     * @param row        商品行
     * @param requested  前端请求的节点编码，可为 {@code null}
     * @param nodes      节点视图列表
     * @param operations 运维申请行列表
     * @param fixed      商品绑定的配置
     * @param launch     首发流程快照，可为 {@code null}
     * @return 选中的节点编码；无法推断时返回 {@code null}
     */
    static String selectedNode(ProductRow row, String requested, List<NodeView> nodes, List<ProductOperationRow> operations,
                               Config fixed, Progress launch) {
        if (requested != null && nodes.stream().anyMatch(node -> node.key().equals(requested))) return requested;
        if (DELISTED.equals(row.getStatus()))
            return operations.stream().filter(op -> DELIST.equals(op.getActionKind()) && APPLIED.equals(op.getStatus()))
                    .findFirst().map(ProductOperationRow::getActionCode).orElse(GROUP_KEY);
        if (LISTED.equals(row.getStatus()))
            return operations.stream().filter(op -> WAITING.equals(op.getStatus())).findFirst()
                    .map(ProductOperationRow::getActionCode).orElse(GROUP_KEY);
        var active = launch == null ? null : activeStage(launch.nodes());
        return fixed.nodes().stream().filter(node -> active != null && node.steps().stream().anyMatch(step -> step.key().equals(active.nodeKey()))).findFirst()
                .or(() -> fixed.nodes().stream().filter(node -> !node.steps().isEmpty()).findFirst()).map(Node::key).orElse(null);
    }

    /**
     * 计算可见字段：当前步骤办理中时仅显示该步骤的可见字段。
     *
     * @param steps  步骤配置列表
     * @param active 当前办理步骤编码，可为 {@code null}
     * @return 去重后的可见字段编码列表
     */
    static List<String> visible(List<Step> steps, String active) {
        boolean currentInNode = active != null && steps.stream().anyMatch(step -> step.key().equals(active));
        return steps.stream().filter(step -> !currentInNode || step.key().equals(active)).flatMap(step -> step.visibleFields().stream())
                .distinct().toList();
    }

    /**
     * 构造步骤视图，并取最新一轮的实际办理角色。
     *
     * @param steps 步骤配置列表
     * @param flow  流程快照，可为 {@code null}
     * @return 步骤视图列表
     */
    static List<StepView> stepViews(List<Step> steps, Snapshot flow) {
        return steps.stream().map(step -> new StepView(step.key(), step.title(), step.roleCode(), stageStatus(flow == null ? List.of() : flow.nodes(), step.key()),
                flow == null ? null : flow.nodes().stream().filter(item -> item.nodeKey().equals(step.key()))
                        .max(Comparator.comparingInt(Stage::attemptNo)).map(Stage::roleName).orElse(null))).toList();
    }

    /**
     * 读取当前用户在指定步骤上的待办任务。
     *
     * @param flow  流程快照，可为 {@code null}
     * @param steps 步骤配置列表
     * @return 待办任务；无待办时返回 {@code null}
     */
    static WorkflowBusinessService.Task activeTask(Snapshot flow, List<Step> steps) {
        return flow == null ? null : flow.tasks().stream().filter(task -> steps.stream().anyMatch(step -> step.key().equals(task.nodeKey())))
                .findFirst().orElse(null);
    }

    /**
     * 构造待办视图。
     *
     * @param flow 流程快照，提供提交所需的实例版本
     * @param task 待办任务，可为 {@code null}
     * @return 待办视图；任务为空时返回 {@code null}
     */
    static Task taskView(Snapshot flow, WorkflowBusinessService.Task task) {
        return task == null ? null : new Task(Long.toString(task.id()), Long.toString(task.todoId()), flow.instance().version(), task.rejectTargets());
    }

    /**
     * 读取流程实例 ID 的字符串形式。
     *
     * @param flow 流程快照，可为 {@code null}
     * @return 流程实例 ID；快照为空时返回 {@code null}
     */
    static String flowId(Snapshot flow) {
        return flow == null ? null : Long.toString(flow.instance().flowInstanceId());
    }

    /**
     * 读取流程实例版本。
     *
     * @param flow 流程快照，可为 {@code null}
     * @return 流程实例版本；快照为空时返回 {@code null}
     */
    static Long flowVersion(Snapshot flow) {
        return flow == null ? null : flow.instance().version();
    }
}
