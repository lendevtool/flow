package me.lendev.flow.product;

import static me.lendev.flow.product.ProductConfigurations.*;
import static me.lendev.flow.product.ProductData.*;
import static me.lendev.flow.product.ProductModels.*;
import static me.lendev.flow.product.ProductRules.*;
import static me.lendev.flow.product.ProductService.*;
import static me.lendev.flow.product.ProductWorkflow.*;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import me.lendev.flow.audit.AuditParticipants;
import me.lendev.flow.product.entity.ProductOperationRow;
import me.lendev.flow.product.entity.ProductPriceRow;
import me.lendev.flow.product.entity.ProductRow;
import me.lendev.flow.product.entity.ProductSkuRow;
import me.lendev.flow.workbench.flow.WorkflowBusinessService.Event;
import me.lendev.flow.workbench.flow.WorkflowBusinessService.EventType;
import me.lendev.flow.workbench.todo.TodoModels.Source;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

/**
 * 处理提交前准备和流程回执。复用调用者的事务，先锁商品再锁申请。
 */
@Component
@RequiredArgsConstructor
@Slf4j
class ProductWorkflowService {
    private final ProductRepository repository;
    private final ProductData data;
    private final ProductRecords productRecords;
    private final ProductTime time;

    /**
     * 工作流动作事务内验证业务字段及写入结构化草稿。
     *
     * <p>首发流程按当前步骤权限合并结构化资料并保存草稿，提交完成时校验基础字段和明细完整性；
     * 运维流程不接受结构化资料，提交完成时校验申请原因和价格。
     *
     * @param source        业务来源
     * @param step          当前步骤
     * @param merged        合并后的字段值
     * @param recordChanges 本次提交的结构化资料变更，可为 {@code null}
     * @param completing    本次提交是否办结当前步骤
     * @throws TodoNotFoundException 首发对应的商品不存在
     * @throws TodoConflictException 商品已不处于待上架状态，或办结时运维申请不存在或已结束
     * @throws BadRequestException   字段或明细不合法，或运维流程提交了结构化资料
     */
    void prepare(Source source, Step step, Map<String, JsonNode> merged, JsonNode recordChanges, boolean completing) {
        if (LAUNCH.equals(source.type())) {
            var row = productRecords.product(id(source.id()), true);
            if (!PENDING_LIST.equals(row.getStatus())) throw conflict("error.product.launch.closed");
            var initial = data.read(row.getLaunchDraftJson());
            var records = data.mergeRecords(initial, recordChanges, recordPermissions(step.editableFields()));
            if (completing) {
                required(value(merged, NAME, row.getName()), 200, "商品名称");
                optionalField(merged, CATEGORY, row.getCategoryCode(), 100, "商品分类");
                optionalField(merged, BRAND, row.getBrand(), 100, "品牌");
                var unit = optionalField(merged, UNIT, row.getUnit(), 32, "计量单位");
                data.details(records, merged, unit, true);
            }
            if (!initial.equals(records)) {
                row.setLaunchDraftJson(data.write(records));
                touch(row);
                repository.update(row);
                log.info("首发结构化资料草稿已保存，requestId={} productId={} stepKey={} completing={}",
                        AuditParticipants.currentRequestId(), row.getId(), step.key(), completing);
            }
            return;
        }
        if (recordChanges != null && !recordChanges.isNull()) throw bad("运维不接受首发结构化资料");
        if (!completing) return;
        var row = repository.operation(id(source.id()), false);
        if (row == null || !WAITING.equals(row.getStatus())) throw conflict("error.product.operation.closed");
        var initial = data.map(row.getInputJson());
        required(value(merged, REASON, row.getReason()), 500, "申请原因");
        if (REPRICE.equals(row.getActionKind())) amount(value(merged, PRICE, value(initial, PRICE, null)));
    }

    /**
     * 回写按商品、申请加锁，在同事务消费事件并应用结果。
     *
     * @param event 流程事件；来源类型不是首发或运维时忽略
     * @throws TodoNotFoundException 关联商品或运维申请所绑定的节点配置不存在
     * @throws TodoConflictException 运维审批办结时商品已不处于已上架状态
     * @throws BadRequestException   流程事件中的记录 ID 或回写资料不合法
     */
    void apply(Event event) {
        if (LAUNCH.equals(event.source().type())) {
            applyLaunch(event);
        } else if (OPERATION.equals(event.source().type())) {
            applyOperation(event);
        }
    }

    /**
     * 应用首发流程事件：流程办结时写入 SKU、价格并上架。
     *
     * @param event 流程事件
     */
    private void applyLaunch(Event event) {
        var row = productRecords.product(id(event.source().id()), true);
        if (!matches(row.getLaunchFlowInstanceId(), event) || !PENDING_LIST.equals(row.getStatus())
                || row.getLastLaunchEventId() != null && row.getLastLaunchEventId() >= id(event.eventId())) {
            log.info("首发流程事件未应用，requestId={} productId={} eventId={} eventType={} productStatus={} flowInstanceId={}",
                    AuditParticipants.currentRequestId(), row.getId(), event.eventId(), event.eventType(), row.getStatus(),
                    row.getLaunchFlowInstanceId());
            return;
        }
        var config = repository.definition(row.getLifecycleDefinitionId(), false);
        if (config == null || !Objects.equals(config.getLaunchDefinitionId(), id(event.definitionId()))) {
            log.info("首发流程事件与商品配置不匹配，已忽略，requestId={} productId={} eventId={} eventDefinitionId={}",
                    AuditParticipants.currentRequestId(), row.getId(), event.eventId(), event.definitionId());
            return;
        }
        row.setLastLaunchEventId(id(event.eventId()));
        if (event.eventType() == EventType.COMPLETED) {
            var values = event.fields() == null ? Map.<String, JsonNode>of() : event.fields();
            row.setName(required(value(values, NAME, row.getName()), 200, "商品名称"));
            row.setCategoryCode(optionalField(values, CATEGORY, row.getCategoryCode(), 100, "商品分类"));
            row.setBrand(optionalField(values, BRAND, row.getBrand(), 100, "品牌"));
            row.setUnit(optionalField(values, UNIT, row.getUnit(), 32, "计量单位"));
            var records = data.read(row.getLaunchDraftJson());
            var details = data.details(records, values, row.getUnit(), true);
            var activeAt = time.current();
            var skuIds = new LinkedHashMap<String, Long>();
            for (var item : details.skus()) {
                var sku = new ProductSkuRow();
                sku.setProductId(row.getId());
                sku.setCode(item.code());
                sku.setSpecification(item.specification());
                sku.setUnit(item.unit());
                sku.setStatus("ACTIVE");
                sku.setVersion(0L);
                sku.setCreatedAt(activeAt);
                sku.setUpdatedAt(activeAt);
                repository.insert(sku);
                skuIds.put(item.key(), sku.getId());
            }
            details.prices().forEach(price -> insertPrice(skuIds.get(price.skuKey()), price.type(), price.currency(), price.amount(), activeAt, null));
            var profile = new LinkedHashMap<String, Object>(values);
            profile.put("records", records);
            row.setProfileJson(data.write(profile));
            row.setStatus(LISTED);
            row.setListedAt(activeAt);
            log.info("首发流程已完成并上架，requestId={} productId={} flowInstanceId={} eventId={} skuCount={} priceCount={}",
                    AuditParticipants.currentRequestId(), row.getId(), row.getLaunchFlowInstanceId(), event.eventId(),
                    details.skus().size(), details.prices().size());
        }
        touch(row);
        repository.update(row);
    }

    /**
     * 应用运维流程事件：取消时仅结案，办结时生效调价或下架结果。
     *
     * @param event 流程事件
     */
    private void applyOperation(Event event) {
        var prior = repository.operation(id(event.source().id()), false);
        if (prior == null) return;
        var product = productRecords.product(prior.getProductId(), true);
        var row = repository.operation(prior.getId(), true);
        if (!matches(row.getFlowInstanceId(), event) || !WAITING.equals(row.getStatus())
                || row.getLastWorkflowEventId() != null && row.getLastWorkflowEventId() >= id(event.eventId())) {
            log.info("运维申请事件未应用，requestId={} operationId={} productId={} eventId={} eventType={} operationStatus={}",
                    AuditParticipants.currentRequestId(), row.getId(), row.getProductId(), event.eventId(), event.eventType(),
                    row.getStatus());
            return;
        }
        if (!Objects.equals(productRecords.actionFor(row).templateId(), id(event.definitionId()))) {
            log.info("运维申请事件与流程模板不匹配，已忽略，requestId={} operationId={} eventId={} eventDefinitionId={}",
                    AuditParticipants.currentRequestId(), row.getId(), event.eventId(), event.definitionId());
            return;
        }
        row.setLastWorkflowEventId(id(event.eventId()));
        var at = time.current();
        if (event.eventType() == EventType.CANCELLED) {
            row.setStatus(CANCELLED);
            log.info("运维申请已取消，requestId={} operationId={} productId={} kind={} eventId={}",
                    AuditParticipants.currentRequestId(), row.getId(), row.getProductId(), row.getActionKind(), event.eventId());
        } else if (event.eventType() == EventType.COMPLETED) {
            at = completeOperation(product, row, event.fields(), at);
            log.info("运维申请已生效，requestId={} operationId={} productId={} kind={} skuId={} eventId={}",
                    AuditParticipants.currentRequestId(), row.getId(), row.getProductId(), row.getActionKind(), row.getSkuId(),
                    event.eventId());
        }
        row.setClosedAt(at);
        row.setUpdatedAt(at);
        row.setVersion(row.getVersion() + 1);
        repository.update(row);
    }

    /**
     * 生效运维申请结果：调价时关闭旧价格并追加新价格，下架时将商品置为已下架。
     *
     * @param product 商品行
     * @param row     运维申请行
     * @param fields  流程办结时的字段值，可为 {@code null}
     * @param at      生效时间；与旧价格生效时间相同时顺延 1 毫秒以保证区间先后
     * @return 实际生效时间
     * @throws TodoConflictException 商品已不处于已上架状态
     * @throws BadRequestException   申请原因、价格、币种或价格类型不合法
     */
    private LocalDateTime completeOperation(ProductRow product, ProductOperationRow row,
                                            Map<String, JsonNode> fields, LocalDateTime at) {
        if (!LISTED.equals(product.getStatus())) throw conflict("error.product.operation.state-changed");
        var initial = data.map(row.getInputJson());
        var result = new LinkedHashMap<>(initial);
        if (fields != null) result.putAll(fields);
        row.setReason(required(value(result, REASON, row.getReason()), 500, "申请原因"));
        if (REPRICE.equals(row.getActionKind())) {
            String type = priceType(value(initial, TYPE, null));
            String currency = requiredCurrencyCode(value(initial, CURRENCY, null));
            var amount = amount(value(result, PRICE, null));
            var old = repository.currentPrice(row.getSkuId(), type, currency);
            if (old != null) {
                at = ProductPricing.nextStart(old.getValidFrom(), at);
                old.setValidTo(at);
                repository.update(old);
            }
            insertPrice(row.getSkuId(), type, currency, amount, at, row.getId());
            log.info("商品调价已生效，requestId={} operationId={} skuId={} priceType={} currency={} amount={} validFrom={}",
                    AuditParticipants.currentRequestId(), row.getId(), row.getSkuId(), type, currency, amount, at);
        } else {
            product.setStatus(DELISTED);
            product.setDelistedAt(at);
        }
        row.setStatus(APPLIED);
        row.setAppliedAt(at);
        row.setResultJson(data.write(result));
        touch(product);
        repository.update(product);
        return at;
    }

    /**
     * 追加一条价格记录。
     *
     * @param sku       SKU ID
     * @param type      价格类型
     * @param currency  币种编码
     * @param amount    金额
     * @param at        生效开始时间
     * @param operation 来源运维申请 ID；首发初始价格为 {@code null}
     */
    private void insertPrice(long sku, String type, String currency, java.math.BigDecimal amount, LocalDateTime at, Long operation) {
        var row = new ProductPriceRow();
        row.setSkuId(sku);
        row.setPriceType(type);
        row.setCurrency(currency);
        row.setAmount(amount);
        row.setValidFrom(at);
        row.setSourceOperationId(operation);
        row.setCreatedAt(at);
        repository.insert(row);
    }

    /**
     * 判断事件是否属于指定流程实例。
     *
     * @param instance 记录的流程实例 ID
     * @param event    流程事件
     * @return 两者一致时返回 {@code true}
     */
    private static boolean matches(Long instance, Event event) {
        return instance != null && instance == id(event.flowInstanceId());
    }

    /**
     * 递增数据版本并刷新更新时间。
     *
     * @param row 商品行
     */
    private void touch(ProductRow row) {
        row.setVersion(row.getVersion() + 1);
        row.setUpdatedAt(time.current());
    }
}
