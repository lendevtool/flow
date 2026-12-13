package me.lendev.flow.product;

import static me.lendev.flow.product.ProductConfigurations.*;
import static me.lendev.flow.product.ProductData.*;
import static me.lendev.flow.product.ProductModels.*;
import static me.lendev.flow.product.ProductRules.*;
import static me.lendev.flow.product.ProductService.*;
import static me.lendev.flow.product.ProductWorkflow.*;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import me.lendev.flow.audit.AuditParticipants;
import me.lendev.flow.product.entity.ProductOperationRow;
import me.lendev.flow.product.entity.ProductRow;
import me.lendev.flow.product.entity.ProductSkuRow;
import me.lendev.flow.workbench.flow.WorkflowBusinessService.Start;
import me.lendev.flow.workbench.flow.WorkflowBusinessService.Submission;
import me.lendev.flow.workbench.flow.WorkflowBusinessService;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

/**
 * 商品运维发起、同一商品下的申请互斥及首步提交。
 */
@Component
@RequiredArgsConstructor
@Slf4j
class ProductOperationService {
    private final ProductRepository repository;
    private final ProductConfigurations configurations;
    private final ProductData data;
    private final ProductAccess access;
    private final WorkflowBusinessService workflows;
    private final ProductRecords records;
    private final ProductTime time;

    /**
     * 发起运维申请并自动提交首个填报步骤。
     *
     * <p>同一商品、同一发起人的相同请求键返回首次申请；申请与在途申请互斥（下架与任何申请互斥，
     * 调价与同 SKU 申请互斥）。
     *
     * @param productId 商品 ID
     * @param request   发起请求
     * @param actor     发起人用户 ID
     * @return 运维申请视图
     * @throws TodoNotFoundException 商品或已有申请的绑定配置不存在，或发起人不能办理首个待办
     * @throws TodoConflictException 请求键内容不一致、商品不可运维、发起人无办理角色、存在互斥申请或模板版本不匹配
     * @throws BadRequestException   运维节点未启用、流程模板不可发起、下架未正确确认、SKU 无效或表单字段不合法
     */
    OperationView startOperation(long productId, StartOperation request, int actor) {
        var reason = required(request.reason(), 500, "申请原因");
        var submittedFields = request.fields() == null ? Map.<String, JsonNode>of() : new TreeMap<>(request.fields());
        var hash = data.hash(List.of(request.actionCode(), request.skuId() == null ? "" : request.skuId(), reason,
                Boolean.TRUE.equals(request.confirmed()), submittedFields));
        var product = records.product(productId, true);
        var found = repository.operationRequest(productId, actor, request.requestKey());
        if (found != null) {
            if (!hash.equals(found.getRequestHash())) {
                log.info("运维申请幂等请求内容不一致，requestId={} productId={} operationId={} requestKey={}",
                        AuditParticipants.currentRequestId(), productId, found.getId(), request.requestKey());
                throw conflict("error.todo.request-key");
            }
            log.info("运维申请命中幂等记录，requestId={} productId={} operationId={} requestKey={}",
                    AuditParticipants.currentRequestId(), productId, found.getId(), request.requestKey());
            return operationView(found, records.actionFor(found).title(), found.getStatus(), null);
        }
        if (!LISTED.equals(product.getStatus())) {
            log.info("运维申请被拒绝：商品当前状态不可运维，requestId={} productId={} productStatus={} actionCode={}",
                    AuditParticipants.currentRequestId(), productId, product.getStatus(), request.actionCode());
            throw conflict("error.product.operation.unavailable");
        }
        var config = configurations.currentFor(repository.definition(product.getLifecycleDefinitionId(), false), true);
        var node = ProductConfigurations.operation(config, request.actionCode());
        if (node == null || !node.enabled() || node.templateId() == null || node.templateRevision() == null) {
            log.info("运维申请被拒绝：当前配置版本未启用该运维节点，requestId={} productId={} actionCode={}",
                    AuditParticipants.currentRequestId(), productId, request.actionCode());
            throw bad("当前版本未启用该运维节点");
        }
        var first = node.steps().getFirst();
        if (!access.hasRole(actor, first.roleCode())) {
            log.info("运维申请被拒绝：发起人缺少办理角色，requestId={} productId={} actionCode={} roleCode={} actor={}",
                    AuditParticipants.currentRequestId(), productId, request.actionCode(), first.roleCode(), actor);
            throw conflict("error.product.operation.not-allowed");
        }
        var sku = selectedSku(product, node, request);
        Long skuId = sku == null ? null : sku.getId();
        if (repository.pending(productId, true).stream().anyMatch(item -> conflicts(item.getActionKind(), item.getSkuId(), node.kind(), skuId))) {
            log.info("运维申请被拒绝：存在互斥的在途申请，requestId={} productId={} actionCode={} kind={} skuId={}",
                    AuditParticipants.currentRequestId(), productId, request.actionCode(), node.kind(), skuId);
            throw conflict("error.product.operation.conflict");
        }
        var initial = operationFields(submittedFields, first, node, sku, reason);
        var row = new ProductOperationRow();
        row.setProductId(productId);
        row.setSkuId(skuId);
        row.setActionCode(node.key());
        row.setActionKind(node.kind());
        row.setLifecycleDefinitionId(id(config.id()));
        row.setStatus(WAITING);
        row.setReason(reason);
        row.setInputJson(data.write(initial));
        row.setRequestKey(request.requestKey());
        row.setRequestHash(hash);
        row.setCreatedBy(actor);
        row.setVersion(0L);
        row.setCreatedAt(time.current());
        row.setUpdatedAt(row.getCreatedAt());
        repository.insert(row);
        var source = operationSource(row.getId(), actor);
        var flow = workflows.startFromBusiness(source, new Start("product-operation:" + row.getId(),
                templateCode(node.kind()), node.templateRevision(), (product.getCode() + " · " + node.title()),
                retain(initial, codes(node.steps())), Map.of()));
        if (flow.definitionId() != node.templateId()) throw conflict("error.product.operation.template-conflict");
        row.setFlowInstanceId(flow.flowInstanceId());
        repository.update(row);
        log.info("运维申请已发起，requestId={} productId={} operationId={} actionCode={} kind={} skuId={} flowInstanceId={} actor={}",
                AuditParticipants.currentRequestId(), productId, row.getId(), node.key(), node.kind(), skuId,
                flow.flowInstanceId(), actor);
        var snapshot = workflows.readForBusiness(source, flow.flowInstanceId(), actor);
        snapshot.tasks().stream().filter(task -> first.key().equals(task.nodeKey())).findFirst().ifPresent(task ->
                workflows.submitForBusiness(source, flow.flowInstanceId(), actor, new Submission(
                        "operation-fill:" + row.getId(), snapshot.instance().version(), task.todoId(), null, Map.of(), null)));
        return operationView(row, node.title(), WAITING, null);
    }

    /**
     * 校验并返回申请关联的 SKU。
     *
     * @param product 商品行
     * @param node    运维节点
     * @param request 发起请求
     * @return 调价申请返回有效 SKU；下架申请返回 {@code null}
     * @throws BadRequestException 下架未确认或携带 SKU，或调价 SKU 缺失、无效、不属于该商品或已停用
     */
    private ProductSkuRow selectedSku(ProductRow product, Operation node, StartOperation request) {
        if (DELIST.equals(node.kind())) {
            if (!Boolean.TRUE.equals(request.confirmed()) || request.skuId() != null)
                throw bad("请确认商品下架后不可恢复");
            return null;
        }
        var sku = request.skuId() == null ? null : repository.sku(id(request.skuId()));
        if (sku == null || !Objects.equals(sku.getProductId(), product.getId()) || !"ACTIVE".equals(sku.getStatus())) {
            throw bad("请选择此商品的有效 SKU");
        }
        return sku;
    }

    /**
     * 校验发起表单并补全申请初始字段；SKU、价格类型和币种在发起时固定，后续步骤不可修改。
     *
     * @param fields    发起表单字段
     * @param first     首个填报步骤
     * @param operation 运维节点
     * @param sku       关联 SKU，下架申请为 {@code null}
     * @param reason    申请原因
     * @return 申请初始字段
     * @throws BadRequestException 表单包含不可填写的字段，或价格、币种、价格类型不合法
     */
    private Map<String, JsonNode> operationFields(Map<String, JsonNode> fields, Step first, Operation operation,
                                                  ProductSkuRow sku, String reason) {
        var permitted = new java.util.HashSet<>(first.editableFields());
        permitted.addAll(List.of(PRICE, TYPE, CURRENCY, REASON));
        if (!permitted.containsAll(fields.keySet())) throw bad("发起表单包含不可填写的字段");
        var initial = new LinkedHashMap<>(fields);
        initial.put(REASON, data.text(reason));
        if (REPRICE.equals(operation.kind())) {
            initial.put(SKU, data.text(sku.getCode()));
            initial.put(TYPE, data.text(priceType(value(fields, TYPE, "RETAIL"))));
            initial.put(CURRENCY, data.text(requiredCurrencyCode(value(fields, CURRENCY, "CNY"))));
            initial.put(PRICE, data.text(amount(value(fields, PRICE, null)).toPlainString()));
        }
        return initial;
    }
}
