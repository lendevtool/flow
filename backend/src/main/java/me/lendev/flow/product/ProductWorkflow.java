package me.lendev.flow.product;

import static me.lendev.flow.product.ProductConfigurations.*;
import static me.lendev.flow.product.ProductData.id;
import static me.lendev.flow.product.ProductModels.*;

import java.util.List;
import java.util.Map;
import java.util.Set;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import me.lendev.flow.audit.AuditParticipants;
import me.lendev.flow.product.entity.ProductOperationRow;
import me.lendev.flow.product.entity.ProductRow;
import me.lendev.flow.workbench.flow.WorkflowBusinessService.Event;
import me.lendev.flow.workbench.flow.WorkflowBusinessService.EventType;
import me.lendev.flow.workbench.flow.WorkflowBusinessSource;
import me.lendev.flow.workbench.todo.TodoModels.Source;
import me.lendev.flow.workbench.todo.TodoNotFoundException;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

/**
 * 首发和运维以不同业务单据为来源，固定各自的配置修订与回写范围。
 *
 * <p>首发来源绑定商品，字段和步骤取商品绑定的配置修订；运维来源绑定申请，字段和步骤取申请绑定的运维节点。
 * 流程读写权限通过 {@link ProductAccess} 判定，流程动作的业务校验和结果回写委托给
 * {@link ProductService}。
 */
@Component
@RequiredArgsConstructor
@Slf4j
class ProductWorkflow implements WorkflowBusinessSource {

    /**
     * 商品中心流程模块编码。
     */
    static final String MODULE = "product-center";
    /**
     * 首发业务来源类型。
     */
    static final String LAUNCH = "PRODUCT_LAUNCH";
    /**
     * 运维业务来源类型。
     */
    static final String OPERATION = "PRODUCT_OPERATION";
    /**
     * 商品中心前端路由前缀。
     */
    static final String PRODUCT_PATH = "/workbench/products";

    private final ProductRepository repository;
    private final ProductAccess access;
    private final ObjectProvider<ProductConfigurations> configurations;
    private final ObjectProvider<ProductService> service;

    /**
     * 构造首发业务来源。
     *
     * @param product 商品 ID
     * @param actor   发起人用户 ID，可为 {@code null}
     * @return 业务来源
     */
    static Source launchSource(long product, Integer actor) {
        return new Source(MODULE, LAUNCH, Long.toString(product), actor);
    }

    /**
     * 构造运维业务来源。
     *
     * @param operation 运维申请 ID
     * @param actor     发起人用户 ID，可为 {@code null}
     * @return 业务来源
     */
    static Source operationSource(long operation, Integer actor) {
        return new Source(MODULE, OPERATION, Long.toString(operation), actor);
    }

    /**
     * @return 流程模块编码
     */
    @Override
    public String module() {
        return MODULE;
    }

    /**
     * @return 模块显示名称
     */
    @Override
    public String displayName() {
        return "商品中心";
    }

    /**
     * @return 始终为 {@code true}，流程实例只允许通过商品业务来源读取
     */
    @Override
    public boolean restrictInstanceRead() {
        return true;
    }

    /**
     * 判断业务来源能否以指定模板发起流程，拒绝时记录原因便于排查。
     *
     * @param source       业务来源
     * @param templateCode 流程模板编码
     * @return 允许发起时返回 {@code true}
     */
    @Override
    public boolean mayStart(Source source, String templateCode) {
        boolean allowed = startable(source, templateCode);
        if (!allowed) {
            log.info("商品流程发起被拒绝，requestId={} type={} sourceId={} templateCode={} ownerId={}",
                    AuditParticipants.currentRequestId(), source.type(), source.id(), templateCode, source.ownerId());
        }
        return allowed;
    }

    /**
     * 发起资格判定：首发要求模板匹配、商品尚未发起首发流程且发起人具备创建权限；
     * 运维要求申请尚未绑定流程、模板与运维类型匹配，且发起人具备查看权限和首个步骤的办理角色。
     *
     * @param source       业务来源
     * @param templateCode 流程模板编码
     * @return 允许发起时返回 {@code true}
     */
    private boolean startable(Source source, String templateCode) {
        if (source.ownerId() == null) return false;
        if (LAUNCH.equals(source.type())) {
            var product = product(source);
            return LAUNCH_TEMPLATE.equals(templateCode) && product != null && product.getLaunchFlowInstanceId() == null
                    && access.has(source.ownerId(), ProductAccess.CREATE);
        }
        var op = operationRow(source);
        if (op == null || op.getFlowInstanceId() != null || !templateCode(op.getActionKind()).equals(templateCode))
            return false;
        var definition = action(op);
        return definition != null && access.has(source.ownerId(), ProductAccess.VIEW)
                && access.hasRole(source.ownerId(), definition.steps().getFirst().roleCode());
    }

    /**
     * @param source 业务来源
     * @param viewer 查看人用户 ID
     * @return 来源对应的商品存在且查看人具备查看权限时返回 {@code true}
     */
    @Override
    public boolean mayRead(Source source, int viewer) {
        return product(source) != null && access.has(viewer, ProductAccess.VIEW);
    }

    /**
     * 与 mayRead 共用商品查看权限，只检查一次用户角色并批量核对所有来源。
     */
    @Override
    public boolean mayReadAll(List<Source> sources, int viewer) {
        if (!access.has(viewer, ProductAccess.VIEW) || sources.stream().anyMatch(source ->
                !MODULE.equals(source.module()) || !(LAUNCH.equals(source.type()) || OPERATION.equals(source.type())))) {
            return false;
        }
        return repository.productsExist(sourceIds(sources, LAUNCH)) && repository.operationsExist(sourceIds(sources, OPERATION));
    }

    private static List<Long> sourceIds(List<Source> sources, String type) {
        return sources.stream().filter(source -> type.equals(source.type())).map(source -> id(source.id())).distinct().toList();
    }

    /**
     * @param source         业务来源
     * @param assigneeUserId 待办指派人用户 ID
     * @return 来源对应的商品存在且指派人具备查看权限时返回 {@code true}
     */
    @Override
    public boolean mayCreate(Source source, int assigneeUserId) {
        return product(source) != null && access.has(assigneeUserId, ProductAccess.VIEW);
    }

    /**
     * 生成待办打开的商品中心路径，运维来源附带申请 ID。
     *
     * @param source 业务来源
     * @param viewer 查看人用户 ID
     * @return 前端路径；无查看权限时返回 {@code null}
     */
    @Override
    public String openPath(Source source, int viewer) {
        if (!mayRead(source, viewer)) return null;
        var op = operationRow(source);
        return PRODUCT_PATH + "/" + product(source).getId() + (op == null ? "" : "?operationId=" + op.getId());
    }

    /**
     * @return 仅用于商品业务、不对外开放的流程模板编码集合
     */
    @Override
    public Set<String> businessOnlyTemplates() {
        return Set.of(LAUNCH_TEMPLATE, PRICE_TEMPLATE, DELIST_TEMPLATE);
    }

    /**
     * @return 由商品中心管理的流程模板编码集合
     */
    @Override
    public Set<String> managedBusinessTemplates() {
        return businessOnlyTemplates();
    }

    /**
     * @param source   业务来源
     * @param template 流程模板编码
     * @return 流程可写入的字段编码集合
     */
    @Override
    public Set<String> inputFields(Source source, String template) {
        return Set.copyOf(codes(steps(source)));
    }

    /**
     * @param source   业务来源
     * @param template 流程模板编码
     * @param type     流程事件类型
     * @return 流程办结事件返回全部可写入字段，其余事件返回空集合
     */
    @Override
    public Set<String> outputFields(Source source, String template, EventType type) {
        return type == EventType.COMPLETED ? Set.copyOf(codes(steps(source))) : Set.of();
    }

    /**
     * @param source     业务来源
     * @param actor      查看人用户 ID
     * @param nodeKey    指定步骤编码；为 {@code null} 时取全部步骤
     * @param candidates 候选字段编码集合
     * @return 步骤可见且在候选集合内的字段编码；无查看权限时返回空集合
     */
    @Override
    public Set<String> visibleFields(Source source, int actor, String nodeKey, Set<String> candidates) {
        if (!mayRead(source, actor)) return Set.of();
        var visible = steps(source).stream().filter(step -> nodeKey == null || step.key().equals(nodeKey))
                .flatMap(step -> step.visibleFields().stream()).collect(java.util.stream.Collectors.toSet());
        visible.retainAll(candidates);
        return visible;
    }

    /**
     * 驳回只允许回到所在节点分段的第一个步骤。
     *
     * @param source     业务来源
     * @param nodeKey    当前步骤编码
     * @param candidates 候选步骤编码
     * @return 允许驳回的步骤编码；不在候选集合内时返回空列表
     */
    @Override
    public List<String> rejectTargets(Source source, String nodeKey, List<String> candidates) {
        var segment = segment(source, nodeKey);
        if (segment.isEmpty()) return List.of();
        var first = segment.getFirst().key();
        return candidates.contains(first) ? List.of(first) : List.of();
    }

    /**
     * @param source      业务来源
     * @param fromNodeKey 当前步骤编码
     * @param toNodeKey   撤回目标步骤编码
     * @return 目标步骤与当前步骤位于同一节点分段时返回 {@code true}
     */
    @Override
    public boolean mayRecall(Source source, String fromNodeKey, String toNodeKey) {
        return segment(source, fromNodeKey).stream().anyMatch(step -> step.key().equals(toNodeKey));
    }

    /**
     * 提交前校验业务字段并保存结构化草稿。
     *
     * @param source        业务来源
     * @param nodeKey       当前步骤编码
     * @param actor         办理人用户 ID
     * @param merged        合并后的字段值
     * @param recordChanges 本次提交的结构化资料变更
     * @param completing    本次提交是否办结当前步骤
     * @throws TodoNotFoundException 步骤不属于该业务来源
     */
    @Override
    public void beforeSubmit(Source source, String nodeKey, int actor, Map<String, JsonNode> merged,
                             JsonNode recordChanges, boolean completing) {
        var step = segment(source, nodeKey).stream().filter(item -> item.key().equals(nodeKey)).findFirst()
                .orElseThrow(TodoNotFoundException::new);
        service.getObject().prepare(source, step, merged, recordChanges, completing);
    }

    /**
     * 将流程事件交由商品服务回写业务结果。
     *
     * @param event 流程事件
     */
    @Override
    public void onEvent(Event event) {
        service.getObject().apply(event);
    }

    /**
     * 读取业务来源对应的步骤配置。
     *
     * @param source 业务来源
     * @return 步骤配置列表；来源不存在时为空列表
     */
    private List<Step> steps(Source source) {
        if (OPERATION.equals(source.type())) {
            var op = operationRow(source);
            var action = action(op);
            return action == null ? List.of() : action.steps();
        }
        var product = product(source);
        return product == null ? List.of() : launchSteps(configurations.getObject().detail(product.getLifecycleDefinitionId()));
    }

    /**
     * 读取指定步骤所在的节点分段，用于驳回和撤回范围判定。
     *
     * @param source  业务来源
     * @param nodeKey 步骤编码
     * @return 该步骤所属节点的步骤列表；来源不存在时为空列表
     */
    private List<Step> segment(Source source, String nodeKey) {
        if (OPERATION.equals(source.type())) return steps(source);
        var product = product(source);
        if (product == null) return List.of();
        return configurations.getObject().detail(product.getLifecycleDefinitionId()).nodes().stream().map(Node::steps)
                .filter(steps -> steps.stream().anyMatch(item -> item.key().equals(nodeKey))).findFirst().orElse(List.of());
    }

    /**
     * 解析业务来源对应的商品。
     *
     * @param source 业务来源，可为 {@code null}
     * @return 商品行；来源不属于商品中心或记录不存在时返回 {@code null}
     */
    private ProductRow product(Source source) {
        if (source == null || !MODULE.equals(source.module())) return null;
        if (LAUNCH.equals(source.type())) return repository.product(id(source.id()), false);
        var operation = operationRow(source);
        return operation == null ? null : repository.product(operation.getProductId(), false);
    }

    /**
     * 解析运维来源对应的申请。
     *
     * @param source 业务来源，可为 {@code null}
     * @return 申请行；来源不是运维类型或记录不存在时返回 {@code null}
     */
    private ProductOperationRow operationRow(Source source) {
        return source != null && MODULE.equals(source.module()) && OPERATION.equals(source.type())
                ? repository.operation(id(source.id()), false) : null;
    }

    /**
     * 读取申请绑定的运维节点配置。
     *
     * @param row 申请行，可为 {@code null}
     * @return 运维节点配置；申请为空或节点不存在时返回 {@code null}
     */
    private Operation action(ProductOperationRow row) {
        return row == null ? null : operation(configurations.getObject().detail(row.getLifecycleDefinitionId()), row.getActionCode());
    }
}
