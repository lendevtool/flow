package me.lendev.flow.product;

import static me.lendev.flow.product.ProductConfigurations.mapped;
import static me.lendev.flow.product.ProductConfigurations.operation;
import static me.lendev.flow.product.ProductData.*;
import static me.lendev.flow.product.ProductModels.*;
import static me.lendev.flow.product.ProductRules.*;
import static me.lendev.flow.product.ProductService.operationView;
import static me.lendev.flow.product.ProductService.summary;
import static me.lendev.flow.product.ProductWorkflow.launchSource;
import static me.lendev.flow.product.ProductWorkflow.operationSource;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import me.lendev.flow.audit.AuditParticipants;
import me.lendev.flow.common.response.Page;
import me.lendev.flow.product.entity.ProductOperationRow;
import me.lendev.flow.product.entity.ProductRow;
import me.lendev.flow.workbench.flow.WorkflowBusinessService;
import me.lendev.flow.workbench.flow.WorkflowBusinessService.Snapshot;
import me.lendev.flow.workbench.flow.WorkflowBusinessService.Stage;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;

/**
 * 将有权限的流程快照投影成商品节点、字段和审批历史。
 *
 * <p>视图按商品绑定的配置修订还原首发节点，按当前发布版本判断运维节点是否可发起；
 * 字段取值和权限来自流程快照，未启动流程时按配置推导。不可见的字段、步骤和历史不返回给前端。
 */
@Service
@RequiredArgsConstructor
@Slf4j
class ProductViews {

    /**
     * 运维分组节点的固定编码。
     */
    private static final String GROUP_KEY = "operation_group";
    /**
     * 节点或步骤状态：未开始。
     */
    private static final String NOT_STARTED = "NOT_STARTED";
    /**
     * 节点或步骤状态：办理中。
     */
    private static final String ACTIVE = "ACTIVE";
    /**
     * 节点或步骤状态：已完成。
     */
    private static final String DONE = "DONE";
    /**
     * 节点或步骤状态：等待指派办理人。
     */
    private static final String WAITING_ASSIGNMENT = "WAITING_ASSIGNMENT";
    /**
     * 运维申请状态：审批通过，等待业务结果生效。
     */
    private static final String PENDING_EFFECT = "PENDING_EFFECT";
    /**
     * 运维节点状态：可发起。
     */
    private static final String AVAILABLE = "AVAILABLE";
    /**
     * 运维申请状态：已被驳回。
     */
    private static final String RETURNED = "RETURNED";

    private final ProductRepository repository;
    private final ProductConfigurations configurations;
    private final ProductData data;
    private final ProductAccess access;
    private final ProductService products;
    private final WorkflowBusinessService workflows;

    /**
     * 分页查询商品列表及办理进度。
     *
     * @param page  页码，从 1 开始
     * @param size  每页条数
     * @param actor 当前用户 ID，用于读取有权限的流程快照
     * @return 商品摘要分页数据
     */
    @Transactional(readOnly = true)
    public Page<Summary> list(int page, int size, int actor) {
        var rows = repository.products(page, size);
        return mapped(rows, rows.getPageData().stream().map(row -> listSummary(row, actor)).toList());
    }

    /**
     * 读取商品生命周期工作页。
     *
     * @param id          商品 ID
     * @param requested   前端请求选中的节点编码，可为 {@code null}
     * @param operationId 指定查看的运维申请 ID，可为 {@code null}
     * @param actor       当前用户 ID
     * @return 工作页视图；未指定节点时按商品状态和流程进度自动选中
     * @throws TodoNotFoundException 商品或指定的运维申请不存在
     */
    @Transactional(readOnly = true)
    public Lifecycle lifecycle(long id, String requested, Long operationId, int actor) {
        var product = products.product(id, false);
        var definition = repository.definition(product.getLifecycleDefinitionId(), false);
        var fixed = configurations.resolve(definition);
        var current = configurations.currentFor(definition, false);
        var launch = launch(product, actor);
        var specific = operationId == null ? null : products.operation(operationId, id);
        var requests = new ArrayList<>(repository.operations(id));
        if (LISTED.equals(product.getStatus())) {
            repository.pending(id, false).stream().filter(row -> requests.stream().noneMatch(item -> item.getId().equals(row.getId())))
                    .toList().forEach(requests::add);
        }
        if (specific != null && requests.stream().noneMatch(row -> row.getId().equals(specific.getId())))
            requests.add(specific);
        var operations = requests.stream().map(row -> project(row, actor)).toList();
        var nodes = new ArrayList<>(launchNodes(fixed, launch));
        appendOperationNodes(product, nodes, current, requests, operations);
        var progress = switch (product.getStatus()) {
            case PENDING_LIST -> launchProgress(fixed, launch);
            case DELISTED -> "运维已结束";
            default -> operationProgress(operations);
        };
        var display = new LifecycleDisplay(summary(product, progress), nodes, operations);
        if (specific != null) requested = specific.getActionCode();
        String selected = selectedNode(product, requested, nodes, requests, fixed, launch);
        var startable = operation(current, selected);
        if (startable != null || requests.stream().anyMatch(row -> row.getActionCode().equals(selected))) {
            return operationLifecycle(product, selected, display, requests, specific, startable, actor);
        }
        var businessNode = fixed.nodes().stream().filter(item -> item.key().equals(selected)).findFirst().orElse(null);
        return launchLifecycle(product, selected, businessNode, launch, display);
    }

    /**
     * 追加运维分组及运维节点视图；已结束的商品仍展示历史申请对应的节点。
     *
     * @param product    商品行
     * @param nodes      待追加的节点视图列表
     * @param current    当前发布的配置，可为 {@code null}
     * @param requests   运维申请行列表
     * @param operations 运维申请视图列表
     */
    private void appendOperationNodes(ProductRow product, List<NodeView> nodes, Config current,
                                      List<ProductOperationRow> requests, List<OperationView> operations) {
        var currentActions = current == null ? List.<Operation>of() : current.operations().stream().filter(Operation::enabled).toList();
        if (!currentActions.isEmpty() || !requests.isEmpty()) {
            String operationStatus = switch (product.getStatus()) {
                case LISTED -> operationStatus(operations, ACTIVE);
                case DELISTED -> DONE;
                default -> NOT_STARTED;
            };
            nodes.add(new NodeView(GROUP_KEY, null, "运维", operationStatus, "GROUP", null, operationRoles(operations)));
            currentActions.forEach(op -> nodes.add(actionNode(product, operations, op)));
            for (var row : requests) {
                if (nodes.stream().noneMatch(node -> node.key().equals(row.getActionCode()))) {
                    nodes.add(actionNode(product, operations, products.actionFor(row)));
                }
            }
        }
    }

    /**
     * 读取商品 SKU 及其当前生效价格。
     *
     * @param product 商品 ID
     * @return SKU 列表；存在互斥在途申请或商品不可运维时 {@code availableForReprice} 为 {@code false}
     * @throws TodoNotFoundException 商品不存在
     */
    @Transactional(readOnly = true)
    public List<Sku> skus(long product) {
        var rowProduct = products.product(product, false);
        var pending = repository.pending(product, false);
        return repository.skus(product).stream().map(row -> new Sku(row.getId().toString(), row.getCode(), row.getSpecification(),
                row.getUnit(), row.getStatus(), LISTED.equals(rowProduct.getStatus()) && ACTIVE.equals(row.getStatus())
                && noSkuConflict(pending, row.getId()), repository.currentPrices(row.getId()).stream()
                .map(price -> new Price(price.getPriceType(), price.getCurrency(), price.getAmount().stripTrailingZeros().toPlainString(),
                        price.getValidFrom(), price.getValidTo())).toList())).toList();
    }

    /**
     * 分页查询商品的运维申请。
     *
     * @param product 商品 ID
     * @param page    页码，从 1 开始
     * @param size    每页条数
     * @param actor   当前用户 ID，用于读取有权限的流程快照
     * @return 运维申请分页数据
     * @throws TodoNotFoundException 商品不存在
     */
    @Transactional(readOnly = true)
    public Page<OperationView> operations(long product, int page, int size, int actor) {
        products.product(product, false);
        var rows = repository.operations(product, page, size);
        return mapped(rows, rows.getPageData().stream().map(row -> project(row, actor)).toList());
    }

    /**
     * 读取首发流程快照。
     *
     * @param product 商品行
     * @param actor   当前用户 ID
     * @return 流程快照；未发起首发流程时返回 {@code null}
     */
    private Snapshot launch(ProductRow product, int actor) {
        return product.getLaunchFlowInstanceId() == null ? null : workflows.readForBusiness(launchSource(product.getId(), null),
                product.getLaunchFlowInstanceId(), actor);
    }

    /**
     * 读取运维申请流程快照。
     *
     * @param row   运维申请行，可为 {@code null}
     * @param actor 当前用户 ID
     * @return 流程快照；申请为空或未绑定流程实例时返回 {@code null}
     */
    private Snapshot operationSnapshot(ProductOperationRow row, int actor) {
        return row == null || row.getFlowInstanceId() == null ? null :
                workflows.readForBusiness(operationSource(row.getId(), null), row.getFlowInstanceId(), actor);
    }

    /**
     * 构造列表项摘要及办理进度文案。
     *
     * @param product 商品行
     * @param actor   当前用户 ID
     * @return 商品摘要
     */
    private Summary listSummary(ProductRow product, int actor) {
        String progress = switch (product.getStatus()) {
            case PENDING_LIST ->
                    launchProgress(configurations.detail(product.getLifecycleDefinitionId()), launch(product, actor));
            case DELISTED -> "运维已结束";
            default ->
                    operationProgress(repository.pending(product.getId(), false).stream().map(row -> project(row, actor)).toList());
        };
        return summary(product, progress);
    }

    /**
     * 计算首发办理进度文案。
     *
     * @param configuration 商品绑定的配置
     * @param flow          首发流程快照，可为 {@code null}
     * @return 进度文案
     */
    private static String launchProgress(Config configuration, Snapshot flow) {
        if (state(flow, CANCELLED)) return "首发已取消";
        if (state(flow, DONE)) return "待上架生效";
        var stage = activeStage(flow);
        if (stage == null) return "待开始";
        return configuration.nodes().stream().flatMap(node -> node.steps().stream()
                .filter(step -> step.key().equals(stage.nodeKey())).map(step -> node.title() + " · " + step.title()
                        + " · " + roleName(stage, step))).findFirst().orElse("首发办理中");
    }

    /**
     * 汇总在办运维申请的进度文案。
     *
     * @param operations 运维申请视图列表
     * @return 进度文案；无在办申请时返回待生效或默认文案
     */
    private static String operationProgress(List<OperationView> operations) {
        var rolesByAction = new LinkedHashMap<String, List<String>>();
        operations.stream().filter(ProductViews::handlingOperation).forEach(row -> {
            var roles = rolesByAction.computeIfAbsent(row.title(), title -> new ArrayList<>());
            if (row.currentRoleName() != null && !roles.contains(row.currentRoleName()))
                roles.add(row.currentRoleName());
        });
        if (rolesByAction.isEmpty()) {
            return operations.stream().filter(row -> PENDING_EFFECT.equals(row.status())).findFirst()
                    .map(row -> row.title() + " · 待生效").orElse("运维");
        }
        return String.join("；", rolesByAction.entrySet().stream().map(entry -> entry.getKey() + " · 运维中"
                + (entry.getValue().isEmpty() ? "" : " · " + String.join("、", entry.getValue()))).toList());
    }

    /**
     * 构造首发节点视图，分组节点的状态由子节点汇总。
     *
     * @param configuration 商品绑定的配置
     * @param flow          首发流程快照，可为 {@code null}
     * @return 节点视图列表
     */
    private static List<NodeView> launchNodes(Config configuration, Snapshot flow) {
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
     * 构造单个运维节点视图。
     *
     * @param product    商品行
     * @param operations 该节点的申请视图列表
     * @param op         运维节点配置
     * @return 节点视图
     */
    private static NodeView actionNode(ProductRow product, List<OperationView> operations, Operation op) {
        var matching = operations.stream().filter(row -> row.nodeKey().equals(op.key())).toList();
        String status = NOT_STARTED;
        if (LISTED.equals(product.getStatus())) {
            status = operationStatus(matching, WAITING);
        } else if (DELISTED.equals(product.getStatus()) && DELIST.equals(op.kind())) {
            status = DONE;
        }
        return new NodeView(op.key(), GROUP_KEY, op.title(), status, op.kind(), op.kind(), operationRoles(matching));
    }

    /**
     * 计算运维节点状态。
     *
     * @param operations   该节点的申请视图列表
     * @param activeStatus 存在在办申请时使用的状态
     * @return 节点状态
     */
    private static String operationStatus(List<OperationView> operations, String activeStatus) {
        if (operations.stream().anyMatch(ProductViews::handlingOperation)) return activeStatus;
        return operations.stream().anyMatch(row -> PENDING_EFFECT.equals(row.status())) ? PENDING_EFFECT : AVAILABLE;
    }

    /**
     * 判断申请是否仍在办理中（等待审批或已退回）。
     *
     * @param row 申请视图
     * @return 仍在办理中时返回 {@code true}
     */
    private static boolean handlingOperation(OperationView row) {
        return WAITING.equals(row.status()) || RETURNED.equals(row.status());
    }

    /**
     * 汇总申请当前办理角色名称。
     *
     * @param operations 申请视图列表
     * @return 去重后的角色名称列表
     */
    private static List<String> operationRoles(List<OperationView> operations) {
        return operations.stream().map(OperationView::currentRoleName).filter(Objects::nonNull).distinct().toList();
    }

    /**
     * 读取当前办理步骤对应的角色名称。
     *
     * @param flow  流程快照，可为 {@code null}
     * @param steps 步骤配置列表
     * @return 角色名称列表；无在办步骤时为空列表
     */
    private static List<String> activeRoles(Snapshot flow, List<Step> steps) {
        var stage = activeStage(flow);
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
    private static String roleName(Stage stage, Step step) {
        return stage.roleName() == null || stage.roleName().isBlank() ? step.roleCode() : stage.roleName();
    }

    /**
     * 汇总一组步骤的状态。
     *
     * @param steps 步骤配置列表
     * @param flow  流程快照，可为 {@code null}
     * @return 汇总状态
     */
    private static String segmentStatus(List<Step> steps, Snapshot flow) {
        var statuses = steps.stream().map(step -> stageStatus(flow, step.key())).toList();
        if (statuses.stream().allMatch(DONE::equals)) return DONE;
        if (statuses.contains(ACTIVE)) return ACTIVE;
        if (statuses.contains(WAITING_ASSIGNMENT)) return WAITING_ASSIGNMENT;
        if (statuses.contains(CANCELLED)) return CANCELLED;
        return NOT_STARTED;
    }

    /**
     * 读取单个步骤的状态；驳回后并行保留的历史轮次不计入当前轮。
     *
     * @param flow 流程快照，可为 {@code null}
     * @param key  步骤编码
     * @return 步骤状态
     */
    private static String stageStatus(Snapshot flow, String key) {
        if (flow == null) return NOT_STARTED;
        var stage = flow.nodes().stream().filter(item -> item.nodeKey().equals(key)).max(Comparator.comparingInt(Stage::attemptNo)).orElse(null);
        if (stage == null) return NOT_STARTED;
        int current = flow.nodes().stream().filter(ProductViews::currentStage).findFirst().map(Stage::stageNo).orElse(Integer.MAX_VALUE);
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
    private static boolean currentStage(Stage step) {
        return ACTIVE.equals(step.status()) || WAITING_ASSIGNMENT.equals(step.status());
    }

    /**
     * 读取当前办理中的节点记录。
     *
     * @param flow 流程快照，可为 {@code null}
     * @return 当前节点记录；无在办步骤时返回 {@code null}
     */
    private static Stage activeStage(Snapshot flow) {
        return flow == null ? null : flow.nodes().stream().filter(ProductViews::currentStage).findFirst().orElse(null);
    }

    /**
     * 读取当前办理步骤编码。
     *
     * @param flow 流程快照，可为 {@code null}
     * @return 步骤编码；无在办步骤时返回 {@code null}
     */
    private static String stepKey(Snapshot flow) {
        var stage = activeStage(flow);
        return stage == null ? null : stage.nodeKey();
    }

    /**
     * 判断流程实例是否处于指定状态。
     *
     * @param flow   流程快照，可为 {@code null}
     * @param status 状态名
     * @return 状态一致时返回 {@code true}
     */
    private static boolean state(Snapshot flow, String status) {
        return flow != null && status.equals(flow.instance().status().name());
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
    private static String selectedNode(ProductRow row, String requested, List<NodeView> nodes, List<ProductOperationRow> operations,
                                       Config fixed, Snapshot launch) {
        if (requested != null && nodes.stream().anyMatch(node -> node.key().equals(requested))) return requested;
        if (DELISTED.equals(row.getStatus()))
            return operations.stream().filter(op -> DELIST.equals(op.getActionKind()) && APPLIED.equals(op.getStatus()))
                    .findFirst().map(ProductOperationRow::getActionCode).orElse(GROUP_KEY);
        if (LISTED.equals(row.getStatus()))
            return operations.stream().filter(op -> WAITING.equals(op.getStatus())).findFirst()
                    .map(ProductOperationRow::getActionCode).orElse(GROUP_KEY);
        return fixed.nodes().stream().filter(node -> node.steps().stream().anyMatch(step -> step.key().equals(stepKey(launch)))).findFirst()
                .or(() -> fixed.nodes().stream().filter(node -> !node.steps().isEmpty()).findFirst()).map(Node::key).orElse(null);
    }

    /**
     * 构造首发节点的工作页视图。
     *
     * @param product      商品行
     * @param selected     选中的节点编码
     * @param businessNode 选中的首发节点配置，可为 {@code null}
     * @param flow         首发流程快照，可为 {@code null}
     * @param display      已计算的摘要、节点和申请列表
     * @return 工作页视图
     */
    private Lifecycle launchLifecycle(ProductRow product, String selected, Node businessNode, Snapshot flow, LifecycleDisplay display) {
        var steps = businessNode == null ? List.<Step>of() : businessNode.steps();
        var task = activeTask(flow, steps);
        var activeKey = stepKey(flow);
        List<String> editable = task == null ? List.of() : task.editableFields();
        List<String> required = task == null ? List.of() : task.requiredFields();
        var fieldValues = data.values(product.getName(), product.getCategoryCode(), product.getBrand(), product.getUnit());
        if (flow != null) fieldValues.putAll(flow.values());
        var visible = visible(steps, activeKey);
        var groups = recordPermissions(visible);
        var shownRecords = new LinkedHashMap<String, JsonNode>();
        var saved = data.read(product.getLaunchDraftJson());
        groups.forEach(key -> {
            if (saved.has(key)) shownRecords.put(key, saved.get(key));
        });
        var records = data.read(data.write(shownRecords));
        var history = flow == null ? List.<WorkflowBusinessService.HistoryItem>of() : flow.history().stream()
                .filter(item -> item.nodeKey() == null || steps.stream().anyMatch(step -> step.key().equals(item.nodeKey())
                        || step.key().equals(item.targetNodeKey()))).toList();
        return new Lifecycle(display.product(), display.nodes(), selected, stepViews(steps, flow),
                data.display(visible, fieldValues, editable, required, flow == null ? List.of() : flow.schemas()),
                taskView(flow, task), flowId(flow), flowVersion(flow),
                history, display.operations(), false,
                flow != null && flow.canCancel() && PENDING_LIST.equals(product.getStatus()),
                flow != null && flow.canRecall() && PENDING_LIST.equals(product.getStatus()), null, null, records, recordPermissions(editable));
    }

    /**
     * 构造运维节点的工作页视图。
     *
     * @param product   商品行
     * @param key       选中的运维节点编码
     * @param display   已计算的摘要、节点和申请列表
     * @param requests  运维申请行列表
     * @param specific  前端指定的申请，可为 {@code null}
     * @param startable 当前可发起的运维节点配置，可为 {@code null}
     * @param actor     当前用户 ID
     * @return 工作页视图；不可发起时 {@code blockReason} 给出原因
     */
    private Lifecycle operationLifecycle(ProductRow product, String key, LifecycleDisplay display, List<ProductOperationRow> requests,
                                         ProductOperationRow specific, Operation startable, int actor) {
        var matching = requests.stream().filter(item -> key.equals(item.getActionCode())
                && (WAITING.equals(item.getStatus()) || !LISTED.equals(product.getStatus()))).toList();
        var row = specific == null ? selectOperation(product, startable, matching, actor) : specific;
        var op = row == null ? startable : products.actionFor(row);
        var flow = operationSnapshot(row, actor);
        var steps = op.steps();
        var task = activeTask(flow, steps);
        var blocked = row == null ? operationBlock(product, startable, repository.pending(product.getId(), false), actor) : null;
        boolean isAllowed = row == null && blocked == null;
        var fields = operationFields(op, row, flow, task, isAllowed);
        if (row == null && blocked != null) {
            log.info("运维节点暂不可发起，requestId={} productId={} nodeKey={} actor={} reason={}",
                    AuditParticipants.currentRequestId(), product.getId(), key, actor, blocked);
        }
        return new Lifecycle(display.product(), display.nodes(), key, stepViews(steps, flow),
                fields, taskView(flow, task), flowId(flow), flowVersion(flow),
                flow == null ? List.of() : flow.history(), display.operations(),
                isAllowed, flow != null && flow.canCancel(), flow != null && flow.canRecall(), op.kind(), blocked,
                data.read(null), List.of());
    }

    /**
     * 计算运维节点的字段取值和权限；尚未发起时按首个填报步骤推导默认值。
     *
     * @param operation 运维节点配置
     * @param row       运维申请行，未发起时为 {@code null}
     * @param flow      流程快照，可为 {@code null}
     * @param task      当前用户可办理的任务，可为 {@code null}
     * @param canStart  是否允许发起
     * @return 页面字段列表
     */
    private List<Field> operationFields(Operation operation, ProductOperationRow row, Snapshot flow,
                                        WorkflowBusinessService.Task task, boolean canStart) {
        var schema = operationSchema(operation, flow);
        if (row == null) {
            var first = operation.steps().getFirst();
            var editable = new ArrayList<String>();
            if (canStart) {
                editable.addAll(first.editableFields());
                if (REPRICE.equals(operation.kind())) editable.addAll(List.of(TYPE, CURRENCY));
                editable.add(REASON);
            }
            return data.display(first.visibleFields(), Map.of(TYPE, data.text("RETAIL"), CURRENCY, data.text("CNY")),
                    editable, canStart ? first.requiredFields() : List.of(), schema);
        }
        var values = new LinkedHashMap<>(data.map(row.getInputJson()));
        values.putAll(data.map(row.getResultJson()));
        if (flow != null) values.putAll(flow.values());
        var editable = task == null ? List.<String>of() : task.editableFields();
        var required = task == null ? List.<String>of() : task.requiredFields();
        return data.display(visible(operation.steps(), stepKey(flow)), values, editable, required, schema);
    }

    /**
     * 读取运维节点的字段快照：优先使用流程快照，其次读取已发布模板。
     *
     * @param operation 运维节点配置
     * @param flow      流程快照，可为 {@code null}
     * @return 字段快照列表；节点未绑定模板时为空列表
     */
    private List<WorkflowBusinessService.FieldSchema> operationSchema(Operation operation, Snapshot flow) {
        if (flow != null) return flow.schemas();
        if (operation.templateId() == null) return List.of();
        return workflows.publishedBusinessSchemas(operation.templateId(), ProductConfigurations.templateCode(operation.kind()));
    }

    /**
     * 判断当前用户能否发起运维节点。
     *
     * @param product  商品行
     * @param op       运维节点配置，可为 {@code null}
     * @param requests 在途申请行列表
     * @param actor    当前用户 ID
     * @return 不可发起的原因；可发起时返回 {@code null}
     */
    private String operationBlock(ProductRow product, Operation op, List<ProductOperationRow> requests, int actor) {
        if (!LISTED.equals(product.getStatus())) return "商品当前状态不可发起运维";
        if (op == null || !op.enabled()) return "该运维节点当前未启用";
        if (!access.hasRole(actor, op.steps().getFirst().roleCode())) return "当前用户未获准发起该运维节点";
        if (requests.stream().anyMatch(row -> DELIST.equals(row.getActionKind()) || DELIST.equals(op.kind()))) {
            return "存在互斥的在途运维申请";
        }
        if (REPRICE.equals(op.kind()) && repository.skus(product.getId()).stream().noneMatch(sku ->
                ACTIVE.equals(sku.getStatus()) && noSkuConflict(requests, sku.getId()))) {
            return "暂无可调价的商品规格";
        }
        return null;
    }

    /**
     * 在同一节点的申请中选择要展示的一条：优先取有在办任务的申请。
     *
     * @param product   商品行
     * @param startable 当前可发起的运维节点配置，可为 {@code null}
     * @param matching  该节点的候选申请行列表
     * @param actor     当前用户 ID
     * @return 选中的申请行；可发起新申请或无候选时返回 {@code null}
     */
    private ProductOperationRow selectOperation(ProductRow product, Operation startable,
                                                List<ProductOperationRow> matching, int actor) {
        if (matching.isEmpty()) return null;
        for (var row : matching) {
            if (activeTask(operationSnapshot(row, actor), products.actionFor(row).steps()) != null) return row;
        }
        var pending = repository.pending(product.getId(), false);
        return operationBlock(product, startable, pending, actor) == null ? null : matching.getFirst();
    }

    /**
     * 判断 SKU 是否不存在互斥的在途调价申请。
     *
     * @param pending 在途申请行列表
     * @param sku     SKU ID
     * @return 无互斥申请时返回 {@code true}
     */
    private static boolean noSkuConflict(List<ProductOperationRow> pending, long sku) {
        return pending.stream().noneMatch(row -> conflicts(row.getActionKind(), row.getSkuId(), REPRICE, sku));
    }

    /**
     * 将申请行和流程快照投影为申请视图，展示状态优先取流程结果。
     *
     * @param row   运维申请行
     * @param actor 当前用户 ID
     * @return 申请视图
     */
    private OperationView project(ProductOperationRow row, int actor) {
        var definition = products.actionFor(row);
        var flow = WAITING.equals(row.getStatus()) ? operationSnapshot(row, actor) : null;
        String status = row.getStatus();
        if (state(flow, DONE)) status = PENDING_EFFECT;
        else if (state(flow, CANCELLED)) status = CANCELLED;
        else if (flow != null && !flow.history().isEmpty() && RETURNED.equals(flow.history().getFirst().type()))
            status = RETURNED;
        var role = activeRoles(flow, definition.steps()).stream().findFirst().orElse(null);
        return operationView(row, definition.title(), status, role);
    }

    /**
     * 计算可见字段：当前步骤办理中时仅显示该步骤的可见字段。
     *
     * @param steps  步骤配置列表
     * @param active 当前办理步骤编码，可为 {@code null}
     * @return 去重后的可见字段编码列表
     */
    private static List<String> visible(List<Step> steps, String active) {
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
    private static List<StepView> stepViews(List<Step> steps, Snapshot flow) {
        return steps.stream().map(step -> new StepView(step.key(), step.title(), step.roleCode(), stageStatus(flow, step.key()),
                flow == null ? null : flow.nodes().stream().filter(item -> item.nodeKey().equals(step.key()))
                        .max(Comparator.comparingInt(Stage::attemptNo)).map(Stage::roleName).orElse(null))).toList();
    }

    /**
     * 生命周期页中与选中节点无关的公共部分。
     *
     * @param product    商品摘要
     * @param nodes      节点视图列表
     * @param operations 运维申请视图列表
     */
    private record LifecycleDisplay(Summary product, List<NodeView> nodes, List<OperationView> operations) {
    }

    /**
     * 读取当前用户在指定步骤上的待办任务。
     *
     * @param flow  流程快照，可为 {@code null}
     * @param steps 步骤配置列表
     * @return 待办任务；无待办时返回 {@code null}
     */
    private static WorkflowBusinessService.Task activeTask(Snapshot flow, List<Step> steps) {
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
    private static Task taskView(Snapshot flow, WorkflowBusinessService.Task task) {
        return task == null ? null : new Task(Long.toString(task.id()), Long.toString(task.todoId()), flow.instance().version(), task.rejectTargets());
    }

    /**
     * 读取流程实例 ID 的字符串形式。
     *
     * @param flow 流程快照，可为 {@code null}
     * @return 流程实例 ID；快照为空时返回 {@code null}
     */
    private static String flowId(Snapshot flow) {
        return flow == null ? null : Long.toString(flow.instance().flowInstanceId());
    }

    /**
     * 读取流程实例版本。
     *
     * @param flow 流程快照，可为 {@code null}
     * @return 流程实例版本；快照为空时返回 {@code null}
     */
    private static Long flowVersion(Snapshot flow) {
        return flow == null ? null : flow.instance().version();
    }
}
