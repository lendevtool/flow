package me.lendev.flow.product;

import static me.lendev.flow.product.ProductConfigurations.*;
import static me.lendev.flow.product.ProductData.*;
import static me.lendev.flow.product.ProductModels.*;
import static me.lendev.flow.product.ProductRules.*;
import static me.lendev.flow.product.ProductWorkflow.*;

import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.UUID;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import me.lendev.flow.audit.AuditParticipants;
import me.lendev.flow.common.exception.BadRequestException;
import me.lendev.flow.product.entity.ProductOperationRow;
import me.lendev.flow.product.entity.ProductPriceRow;
import me.lendev.flow.product.entity.ProductRow;
import me.lendev.flow.product.entity.ProductSkuRow;
import me.lendev.flow.workbench.flow.WorkflowBusinessService;
import me.lendev.flow.workbench.flow.WorkflowBusinessService.Event;
import me.lendev.flow.workbench.flow.WorkflowBusinessService.EventType;
import me.lendev.flow.workbench.flow.WorkflowBusinessService.Start;
import me.lendev.flow.workbench.flow.WorkflowBusinessService.Submission;
import me.lendev.flow.workbench.todo.TodoConflictException;
import me.lendev.flow.workbench.todo.TodoModels.Source;
import me.lendev.flow.workbench.todo.TodoNotFoundException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;

/**
 * 商品状态、申请互斥、业务源写入和流程结果回写。
 *
 * <p>创建商品和发起运维申请都按客户端请求键幂等：相同请求键返回首次结果，内容摘要不一致时按冲突处理。
 * 流程事件回写按商品、申请加锁后消费，通过已应用事件水位忽略重复或过期事件；
 * 调价生效时关闭旧价格区间并追加新价格，下架生效时商品状态不可恢复。
 */
@Service
@RequiredArgsConstructor
@Slf4j
class ProductService {

    private final ProductRepository repository;
    private final ProductConfigurations configurations;
    private final ProductData data;
    private final ProductAccess access;
    private final WorkflowBusinessService workflows;

    /**
     * 创建商品并发起首发流程。
     *
     * <p>同一创建人重复提交相同请求键时返回首次创建的商品，请求内容与首次不一致时按冲突处理。
     *
     * @param request 创建请求
     * @param actor   创建人用户 ID
     * @return 商品摘要；命中幂等记录时进度为空
     * @throws TodoConflictException 没有已发布的配置，或请求键相同但内容不同
     * @throws BadRequestException   商品字段不合法，或绑定的首发流程模板不可发起
     */
    @Transactional(isolation = Isolation.READ_COMMITTED, rollbackFor = Exception.class)
    public Summary create(Create request, int actor) {
        var name = required(request.name(), 200, "商品名称");
        var category = clean(request.category());
        var brand = clean(request.brand());
        var unit = clean(request.unit());
        var values = data.values(name, category, brand, unit);
        var fingerprint = data.hash(values);
        var found = repository.createRequest(actor, request.requestKey(), false);
        if (found != null) return existing(found, fingerprint);
        var config = configurations.startDefinition(true);
        // 配置行串行化同版本新建；锁定读可见前次已提交的幂等请求。
        found = repository.createRequest(actor, request.requestKey(), true);
        if (found != null) return existing(found, fingerprint);
        var launch = repository.definition(id(config.id()), false);
        var template = workflows.publishedBusinessTemplate(launch.getLaunchDefinitionId(), LAUNCH_TEMPLATE);
        var row = new ProductRow();
        row.setCode("P-" + UUID.randomUUID().toString().replace("-", "").toUpperCase(java.util.Locale.ROOT));
        row.setName(name);
        row.setCategoryCode(category);
        row.setBrand(brand);
        row.setUnit(unit);
        row.setStatus(PENDING_LIST);
        row.setLifecycleDefinitionId(launch.getId());
        row.setLaunchDraftJson("{}");
        row.setProfileJson("{}");
        row.setCreateRequestKey(request.requestKey());
        row.setCreateRequestHash(fingerprint);
        row.setCreatedBy(actor);
        row.setVersion(0L);
        row.setCreatedAt(now());
        row.setUpdatedAt(row.getCreatedAt());
        try {
            repository.insert(row);
        } catch (org.springframework.dao.DuplicateKeyException e) {
            found = repository.createRequest(actor, request.requestKey(), true);
            if (found == null) throw e;
            return existing(found, fingerprint);
        }
        var flow = workflows.startFromBusiness(launchSource(row.getId(), actor),
                new Start("product-create:" + row.getId(), LAUNCH_TEMPLATE, template.revision(), row.getName(),
                        retain(values, codes(launchSteps(config))), Map.of()));
        row.setLaunchFlowInstanceId(flow.flowInstanceId());
        repository.update(row);
        log.info("商品已创建并发起首发流程，requestId={} productId={} code={} definitionId={} flowInstanceId={} actor={}",
                AuditParticipants.currentRequestId(), row.getId(), row.getCode(), launch.getId(), flow.flowInstanceId(), actor);
        return summary(row, launchSteps(config).getFirst().title());
    }

    /**
     * 处理命中幂等记录的创建请求。
     *
     * @param row         已存在的商品行
     * @param fingerprint 本次请求内容的摘要
     * @return 商品摘要，进度为空
     * @throws TodoConflictException 请求键相同但内容与首次不一致
     */
    private static Summary existing(ProductRow row, String fingerprint) {
        if (!row.getCreateRequestHash().equals(fingerprint)) {
            log.info("商品创建幂等请求内容不一致，requestId={} productId={} requestKey={}",
                    AuditParticipants.currentRequestId(), row.getId(), row.getCreateRequestKey());
            throw conflict("error.todo.request-key");
        }
        log.info("商品创建请求命中幂等记录，requestId={} productId={} requestKey={}",
                AuditParticipants.currentRequestId(), row.getId(), row.getCreateRequestKey());
        return summary(row, null);
    }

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
    @Transactional(isolation = Isolation.READ_COMMITTED, rollbackFor = Exception.class)
    public OperationView startOperation(long productId, StartOperation request, int actor) {
        var reason = required(request.reason(), 500, "申请原因");
        var submittedFields = request.fields() == null ? Map.<String, JsonNode>of() : new TreeMap<>(request.fields());
        var hash = data.hash(List.of(request.actionCode(), request.skuId() == null ? "" : request.skuId(), reason,
                Boolean.TRUE.equals(request.confirmed()), submittedFields));
        var product = product(productId, true);
        var found = repository.operationRequest(productId, actor, request.requestKey());
        if (found != null) {
            if (!hash.equals(found.getRequestHash())) {
                log.info("运维申请幂等请求内容不一致，requestId={} productId={} operationId={} requestKey={}",
                        AuditParticipants.currentRequestId(), productId, found.getId(), request.requestKey());
                throw conflict("error.todo.request-key");
            }
            log.info("运维申请命中幂等记录，requestId={} productId={} operationId={} requestKey={}",
                    AuditParticipants.currentRequestId(), productId, found.getId(), request.requestKey());
            return operationView(found, actionFor(found).title(), found.getStatus(), null);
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
        row.setCreatedAt(now());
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

    /**
     * 提交首发或运维流程的当前待办。
     *
     * <p>未指定运维申请时按待办所属流程路由，已办理任务的幂等重放交由流程引擎核对。
     *
     * @param productId   商品 ID
     * @param operationId 运维申请 ID；首发流程传 {@code null}
     * @param request     提交请求
     * @param actor       办理人用户 ID
     * @throws TodoNotFoundException 商品、申请或待办不存在，待办不属于该商品，或当前用户无权办理
     * @throws TodoConflictException 流程版本或状态不符，或相同请求键的内容与首次提交不一致
     * @throws BadRequestException   提交参数、字段或结构化资料不合法
     */
    public void submit(long productId, Long operationId, Submit request, int actor) {
        var product = product(productId, false);
        var todoId = id(request.todoId());
        if (operationId != null) {
            submitOperation(productId, operation(operationId, productId), request, actor, todoId);
            return;
        }
        // 根据待办所属流程路由，已办理任务的幂等重放也交由引擎核对。
        var binding = workflows.findOwnedTodo(todoId, actor).orElseThrow(TodoNotFoundException::new);
        var source = binding.source();
        if (source == null || !MODULE.equals(source.module())) throw new TodoNotFoundException();
        if (LAUNCH.equals(source.type()) && productId == id(source.id())
                && Objects.equals(product.getLaunchFlowInstanceId(), binding.flowInstanceId())) {
            submit(source, binding.flowInstanceId(), request, actor, todoId);
            return;
        }
        if (OPERATION.equals(source.type())) {
            var op = operation(id(source.id()), productId);
            if (Objects.equals(op.getFlowInstanceId(), binding.flowInstanceId())) {
                submitOperation(productId, op, request, actor, todoId);
                return;
            }
        }
        throw new TodoNotFoundException();
    }

    /**
     * 提交运维申请流程的待办。
     *
     * @param productId 商品 ID
     * @param row       运维申请行
     * @param request   提交请求
     * @param actor     办理人用户 ID
     * @param todoId    待办 ID
     * @throws TodoNotFoundException 申请不属于该商品或尚未绑定流程实例，或待办不存在或无权办理
     * @throws TodoConflictException 流程版本、状态或幂等请求内容冲突
     * @throws BadRequestException   提交参数、字段或结构化资料不合法
     */
    private void submitOperation(long productId, ProductOperationRow row, Submit request, int actor, long todoId) {
        if (!Objects.equals(productId, row.getProductId()) || row.getFlowInstanceId() == null)
            throw new TodoNotFoundException();
        submit(operationSource(row.getId(), null), row.getFlowInstanceId(), request, actor, todoId);
    }

    /**
     * 按业务来源提交流程待办。
     *
     * @param source         业务来源
     * @param flowInstanceId 流程实例 ID
     * @param request        提交请求
     * @param actor          办理人用户 ID
     * @param todoId         待办 ID
     * @throws TodoNotFoundException 流程实例或待办不存在、与业务来源不匹配，或当前用户无权办理
     * @throws TodoConflictException 流程版本、状态或幂等请求内容冲突
     * @throws BadRequestException   提交参数、字段或结构化资料不合法
     */
    private void submit(Source source, long flowInstanceId, Submit request, int actor, long todoId) {
        workflows.submitForBusiness(source, flowInstanceId, actor,
                new Submission(request.requestKey(), request.version(), todoId, request.opinion(), request.fields(), request.recordChanges()));
    }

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
            var row = product(id(source.id()), true);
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
    @Transactional(isolation = Isolation.READ_COMMITTED, rollbackFor = Exception.class)
    public void apply(Event event) {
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
        var row = product(id(event.source().id()), true);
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
            var activeAt = now();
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
        var product = product(prior.getProductId(), true);
        var row = repository.operation(prior.getId(), true);
        if (!matches(row.getFlowInstanceId(), event) || !WAITING.equals(row.getStatus())
                || row.getLastWorkflowEventId() != null && row.getLastWorkflowEventId() >= id(event.eventId())) {
            log.info("运维申请事件未应用，requestId={} operationId={} productId={} eventId={} eventType={} operationStatus={}",
                    AuditParticipants.currentRequestId(), row.getId(), row.getProductId(), event.eventId(), event.eventType(),
                    row.getStatus());
            return;
        }
        if (!Objects.equals(actionFor(row).templateId(), id(event.definitionId()))) {
            log.info("运维申请事件与流程模板不匹配，已忽略，requestId={} operationId={} eventId={} eventDefinitionId={}",
                    AuditParticipants.currentRequestId(), row.getId(), event.eventId(), event.definitionId());
            return;
        }
        row.setLastWorkflowEventId(id(event.eventId()));
        var at = now();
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
                if (!at.isAfter(old.getValidFrom())) at = old.getValidFrom().plus(1, ChronoUnit.MILLIS);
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
     * 读取商品行。
     *
     * @param id   商品 ID
     * @param lock 是否加行锁
     * @return 商品行
     * @throws TodoNotFoundException 商品不存在
     */
    ProductRow product(long id, boolean lock) {
        var row = repository.product(id, lock);
        if (row == null) throw new TodoNotFoundException();
        return row;
    }

    /**
     * 读取属于指定商品的运维申请。
     *
     * @param id      申请 ID
     * @param product 商品 ID
     * @return 申请行
     * @throws TodoNotFoundException 申请不存在或不属于该商品
     */
    ProductOperationRow operation(long id, long product) {
        var row = repository.operation(id, false);
        if (row == null || !Objects.equals(row.getProductId(), product)) throw new TodoNotFoundException();
        return row;
    }

    /**
     * 读取申请绑定的运维节点配置。
     *
     * @param row 运维申请行
     * @return 运维节点配置
     * @throws TodoNotFoundException 申请绑定的配置修订或其中的运维节点不存在
     */
    Operation actionFor(ProductOperationRow row) {
        var action = ProductConfigurations.operation(configurations.detail(row.getLifecycleDefinitionId()), row.getActionCode());
        if (action == null) throw new TodoNotFoundException();
        return action;
    }

    /**
     * 构造商品摘要。
     *
     * @param row      商品行
     * @param progress 办理进度文案，可为 {@code null}
     * @return 商品摘要
     */
    static Summary summary(ProductRow row, String progress) {
        return new Summary(row.getId().toString(), row.getCode(), row.getName(), row.getCategoryCode(), row.getBrand(), row.getUnit(),
                row.getStatus(), row.getUpdatedAt(), progress);
    }

    /**
     * 构造运维申请视图。
     *
     * @param row      运维申请行
     * @param title    节点标题
     * @param status   展示状态
     * @param roleName 当前办理角色名称，可为 {@code null}
     * @return 申请视图
     */
    static OperationView operationView(ProductOperationRow row, String title, String status, String roleName) {
        return new OperationView(row.getId().toString(), row.getActionCode(), title, status, row.getReason(),
                row.getSkuId() == null ? null : row.getSkuId().toString(), row.getCreatedAt(), roleName);
    }

    /**
     * 仅保留配置范围内的字段，避免未授权字段写入流程。
     *
     * @param fields     待提交的字段值
     * @param configured 允许的字段编码
     * @return 过滤后的字段值
     */
    private static Map<String, JsonNode> retain(Map<String, JsonNode> fields, List<String> configured) {
        var retained = new LinkedHashMap<>(fields);
        retained.keySet().retainAll(configured);
        return retained;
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
    private static void touch(ProductRow row) {
        row.setVersion(row.getVersion() + 1);
        row.setUpdatedAt(now());
    }

    /**
     * 当前应用时间，截断到毫秒以与数据库精度一致。
     *
     * @return 当前时间
     */
    private static LocalDateTime now() {
        return LocalDateTime.now().truncatedTo(ChronoUnit.MILLIS);
    }
}
