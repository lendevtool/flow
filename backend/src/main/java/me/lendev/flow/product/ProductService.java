package me.lendev.flow.product;

import static me.lendev.flow.product.ProductConfigurations.*;
import static me.lendev.flow.product.ProductData.*;
import static me.lendev.flow.product.ProductModels.*;
import static me.lendev.flow.product.ProductWorkflow.*;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import lombok.RequiredArgsConstructor;
import me.lendev.flow.product.entity.ProductOperationRow;
import me.lendev.flow.product.entity.ProductRow;
import me.lendev.flow.workbench.flow.WorkflowBusinessService.Event;
import me.lendev.flow.workbench.flow.WorkflowBusinessService.Submission;
import me.lendev.flow.workbench.flow.WorkflowBusinessService;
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
class ProductService {

    private final WorkflowBusinessService workflows;
    private final ProductRecords productRecords;
    private final ProductCommandService productCommandService;
    private final ProductOperationService productOperationService;
    private final ProductWorkflowService productWorkflowService;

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
        return productCommandService.create(request, actor);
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
        return productOperationService.startOperation(productId, request, actor);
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
        productWorkflowService.prepare(source, step, merged, recordChanges, completing);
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
        productWorkflowService.apply(event);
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
        return productRecords.product(id, lock);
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
        return productRecords.operation(id, product);
    }

    /**
     * 读取申请绑定的运维节点配置。
     *
     * @param row 运维申请行
     * @return 运维节点配置
     * @throws TodoNotFoundException 申请绑定的配置修订或其中的运维节点不存在
     */
    Operation actionFor(ProductOperationRow row) {
        return productRecords.actionFor(row);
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
    static Map<String, JsonNode> retain(Map<String, JsonNode> fields, List<String> configured) {
        var retained = new LinkedHashMap<>(fields);
        retained.keySet().retainAll(configured);
        return retained;
    }
}
