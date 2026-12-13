package me.lendev.flow.product;

import static me.lendev.flow.product.ProductConfigurations.mapped;
import static me.lendev.flow.product.ProductConfigurations.operation;
import static me.lendev.flow.product.ProductData.*;
import static me.lendev.flow.product.ProductLifecycleView.*;
import static me.lendev.flow.product.ProductModels.*;
import static me.lendev.flow.product.ProductOperationView.*;
import static me.lendev.flow.product.ProductRules.*;
import static me.lendev.flow.product.ProductService.summary;
import static me.lendev.flow.product.ProductWorkflow.launchSource;
import static me.lendev.flow.product.ProductWorkflow.operationSource;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import me.lendev.flow.audit.AuditParticipants;
import me.lendev.flow.common.response.Page;
import me.lendev.flow.product.entity.ProductOperationRow;
import me.lendev.flow.product.entity.ProductRow;
import me.lendev.flow.product.entity.ProductSkuRow;
import me.lendev.flow.workbench.flow.WorkflowBusinessService.Snapshot;
import me.lendev.flow.workbench.flow.WorkflowBusinessService;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

/**
 * 按读取场景批量加载商品、配置和流程快照，组装已授权的工作页。
 */
@Component
@RequiredArgsConstructor
@Slf4j
class ProductQueryService {
    private final ProductRepository repository;
    private final ProductProgress progressReader;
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
    Page<Summary> list(int page, int size, int actor) {
        var rows = repository.products(page, size);
        var pending = progressReader.pending(rows.getPageData());
        var index = progressReader.page(rows.getPageData(), pending.values().stream().flatMap(List::stream).toList(), actor);
        return mapped(rows, rows.getPageData().stream()
                .map(row -> listSummary(row, index, pending.getOrDefault(row.getId(), List.of()))).toList());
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
    Lifecycle lifecycle(long id, String requested, Long operationId, int actor) {
        var product = products.product(id, false);
        var definition = repository.definition(product.getLifecycleDefinitionId(), false);
        var fixed = configurations.resolve(definition);
        var latest = repository.latestDefinition(definition.getCode(), true, false);
        Config current = null;
        if (latest != null) {
            current = latest.getId().equals(definition.getId()) ? fixed : configurations.resolve(latest);
        }
        var specific = operationId == null ? null : products.operation(operationId, id);
        var unique = new LinkedHashMap<Long, ProductOperationRow>();
        repository.operations(id).forEach(row -> unique.put(row.getId(), row));
        if (LISTED.equals(product.getStatus())) {
            repository.pending(id, false).forEach(row -> unique.putIfAbsent(row.getId(), row));
        }
        if (specific != null) unique.putIfAbsent(specific.getId(), specific);
        var requests = List.copyOf(unique.values());
        var index = progressReader.lifecycle(product, requests, actor, fixed, current);
        var launch = index.flow(product.getLaunchFlowInstanceId());
        var operations = requests.stream().map(row -> project(row, index)).toList();
        var nodes = new ArrayList<>(launchNodes(fixed, launch));
        appendOperationNodes(product, nodes, current, requests, operations, index);
        var progress = switch (product.getStatus()) {
            case PENDING_LIST -> launchProgress(fixed, launch);
            case DELISTED -> "运维已结束";
            default -> operationProgress(operations);
        };
        var display = new LifecycleDisplay(summary(product, progress), nodes, operations, index);
        if (specific != null) requested = specific.getActionCode();
        String selected = selectedNode(product, requested, nodes, requests, fixed, launch);
        var startable = operation(current, selected);
        if (startable != null || requests.stream().anyMatch(row -> row.getActionCode().equals(selected))) {
            return operationLifecycle(product, selected, display, requests, specific, startable, actor);
        }
        var businessNode = fixed.nodes().stream().filter(item -> item.key().equals(selected)).findFirst().orElse(null);
        return launchLifecycle(product, selected, businessNode, launch(product, actor), display);
    }

    /**
     * 读取商品 SKU 及其当前生效价格。
     *
     * @param product 商品 ID
     * @return SKU 列表；存在互斥在途申请或商品不可运维时 {@code availableForReprice} 为 {@code false}
     * @throws TodoNotFoundException 商品不存在
     */
    List<Sku> skus(long product) {
        var rowProduct = products.product(product, false);
        var pending = repository.pending(product, false);
        var skus = repository.skus(product);
        var prices = repository.currentPricesBySkuIds(skus.stream().map(ProductSkuRow::getId).toList());
        return skus.stream().map(row -> new Sku(row.getId().toString(), row.getCode(), row.getSpecification(),
                row.getUnit(), row.getStatus(), LISTED.equals(rowProduct.getStatus()) && ACTIVE.equals(row.getStatus())
                && noSkuConflict(pending, row.getId()), prices.getOrDefault(row.getId(), List.of()).stream()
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
    Page<OperationView> operations(long product, int page, int size, int actor) {
        products.product(product, false);
        var rows = repository.operations(product, page, size);
        var index = progressReader.page(List.of(), rows.getPageData(), actor);
        return mapped(rows, rows.getPageData().stream().map(row -> project(row, index)).toList());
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
     * @param index   当前页配置及流程进度
     * @param pending 本商品的在途申请
     * @return 商品摘要
     */
    private static Summary listSummary(ProductRow product, ProductProgress.Index index, List<ProductOperationRow> pending) {
        String progress = switch (product.getStatus()) {
            case PENDING_LIST ->
                    launchProgress(index.config(product.getLifecycleDefinitionId()), index.flow(product.getLaunchFlowInstanceId()));
            case DELISTED -> "运维已结束";
            default -> operationProgress(pending.stream().map(row -> project(row, index)).toList());
        };
        return summary(product, progress);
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
        var row = specific == null ? assignedOperation(matching, display.index()) : specific;
        String blocked = null;
        if (row == null) {
            var pending = requests.stream().filter(item -> WAITING.equals(item.getStatus())).toList();
            blocked = operationBlock(product, startable, pending, actor);
            if (blocked != null && !matching.isEmpty()) {
                row = matching.getFirst();
                blocked = null;
            }
        }
        var op = row == null ? startable : display.index().action(row);
        var flow = operationSnapshot(row, actor);
        var steps = op.steps();
        var task = activeTask(flow, steps);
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
     * 生命周期页中与选中节点无关的公共部分。
     *
     * @param product    商品摘要
     * @param nodes      节点视图列表
     * @param operations 运维申请视图列表
     * @param index      本次读取的历史配置及进度
     */
    private record LifecycleDisplay(Summary product, List<NodeView> nodes, List<OperationView> operations,
                                    ProductProgress.Index index) {
    }
}
