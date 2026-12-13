package me.lendev.flow.product;

import static me.lendev.flow.product.ProductModels.*;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Positive;

import java.util.List;

import lombok.RequiredArgsConstructor;
import me.lendev.flow.common.response.Page;
import me.lendev.flow.common.response.R;
import me.lendev.flow.workbench.todo.TodoConflictException;
import me.lendev.flow.workbench.todo.TodoNotFoundException;
import org.springframework.web.bind.annotation.*;

/**
 * 商品中心列表、工作页、只读查看及运维申请。
 *
 * <p>所有接口要求登录并通过 {@link ProductAccess} 的功能权限校验：未登录返回 401，
 * 权限不足返回业务码 11003。创建商品额外要求查看权限。
 * 响应统一包装为 {@link R}，参数校验失败返回业务码 400。
 */
@RestController
@RequestMapping(ProductWorkflow.PRODUCT_PATH)
@RequiredArgsConstructor
class ProductController {

    private final ProductService service;
    private final ProductViews views;

    /**
     * 分页查询商品列表。
     *
     * @param pageNo   页码，从 1 开始，默认 1
     * @param pageSize 每页条数，1-100，默认 20
     * @return 商品摘要分页数据，按最近更新时间和 ID 倒序，总数为全部商品数
     */
    @GetMapping
    R<Page<Summary>> list(@RequestParam(defaultValue = "1") @Min(1) int pageNo,
                          @RequestParam(defaultValue = "20") @Min(1) @Max(100) int pageSize) {
        return R.ok(views.list(pageNo, pageSize, ProductAccess.permit(ProductAccess.VIEW)));
    }

    /**
     * 创建商品并发起首发流程。
     *
     * @param request 创建请求（请求体），含幂等请求键和商品基础资料
     * @return 新建的商品摘要；相同请求键重复提交时返回首次创建的商品
     * @throws TodoConflictException                               没有已发布的配置，或请求键相同但内容不同，返回 409
     * @throws me.lendev.flow.common.exception.BadRequestException 商品基础资料不合法，返回 400
     */
    @PostMapping
    R<Summary> create(@Valid @RequestBody Create request) {
        return R.ok(service.create(request, ProductAccess.permit(ProductAccess.CREATE)));
    }

    /**
     * 读取商品生命周期工作页。
     *
     * @param id          商品 ID（路径参数）
     * @param nodeKey     选中的节点编码（查询参数）；省略时按商品状态和流程进度自动选中
     * @param operationId 指定查看的运维申请 ID（查询参数）；省略时展示节点下的在办申请
     * @return 工作页视图，包含节点、步骤、字段、待办、审批历史和运维申请
     * @throws TodoNotFoundException 商品或指定的运维申请不存在，返回 404
     */
    @GetMapping("/{id}/lifecycle")
    R<Lifecycle> lifecycle(@PathVariable @Positive long id, @RequestParam(required = false) String nodeKey,
                           @RequestParam(required = false) @Positive Long operationId) {
        return R.ok(views.lifecycle(id, nodeKey, operationId, ProductAccess.permit(ProductAccess.VIEW)));
    }

    /**
     * 提交或审批当前待办，并返回提交后的工作页。
     *
     * @param id          商品 ID（路径参数）
     * @param nodeKey     提交后选中的节点编码（查询参数）；省略时自动选中
     * @param operationId 运维申请 ID（查询参数）；首发流程省略
     * @param request     提交请求（请求体），含幂等请求键、流程版本、待办 ID、办理意见和字段值
     * @return 提交后的最新工作页视图
     * @throws TodoNotFoundException                               待办不属于该商品的首发或运维流程，返回 404
     * @throws TodoConflictException                               流程已办结、版本不符或商品状态已变化，返回 409
     * @throws me.lendev.flow.common.exception.BadRequestException 字段或结构化资料不合法，返回 400
     */
    @PostMapping("/{id}/lifecycle/actions/submit")
    R<Lifecycle> submit(@PathVariable @Positive long id, @RequestParam(required = false) String nodeKey,
                        @RequestParam(required = false) @Positive Long operationId, @Valid @RequestBody Submit request) {
        int actor = ProductAccess.permit(ProductAccess.VIEW);
        service.submit(id, operationId, request, actor);
        return R.ok(views.lifecycle(id, nodeKey, operationId, actor));
    }

    /**
     * 读取商品的 SKU 及当前生效价格。
     *
     * @param id 商品 ID（路径参数）
     * @return SKU 列表；无 SKU 时返回空列表
     * @throws TodoNotFoundException 商品不存在，返回 404
     */
    @GetMapping("/{id}/skus")
    R<List<Sku>> skus(@PathVariable @Positive long id) {
        ProductAccess.permit(ProductAccess.VIEW);
        return R.ok(views.skus(id));
    }

    /**
     * 分页查询商品的运维申请。
     *
     * @param id       商品 ID（路径参数）
     * @param pageNo   页码，从 1 开始，默认 1
     * @param pageSize 每页条数，1-100，默认 20
     * @return 运维申请分页数据，按申请 ID 倒序，总数为该商品的全部申请数
     * @throws TodoNotFoundException 商品不存在，返回 404
     */
    @GetMapping("/{id}/operations")
    R<Page<OperationView>> operations(@PathVariable @Positive long id, @RequestParam(defaultValue = "1") @Min(1) int pageNo,
                                      @RequestParam(defaultValue = "20") @Min(1) @Max(100) int pageSize) {
        return R.ok(views.operations(id, pageNo, pageSize, ProductAccess.permit(ProductAccess.VIEW)));
    }

    /**
     * 打开指定运维申请的工作页。
     *
     * @param id          商品 ID（路径参数）
     * @param operationId 运维申请 ID（路径参数）
     * @return 选中该申请的工作页视图
     * @throws TodoNotFoundException 商品或申请不存在，或申请不属于该商品，返回 404
     */
    @GetMapping("/{id}/operations/{operationId}")
    R<Lifecycle> operation(@PathVariable @Positive long id, @PathVariable @Positive long operationId) {
        return R.ok(views.lifecycle(id, null, operationId, ProductAccess.permit(ProductAccess.VIEW)));
    }

    /**
     * 发起运维申请（调价或下架）。
     *
     * @param id      商品 ID（路径参数）
     * @param request 发起请求（请求体），含幂等请求键、运维节点编码、SKU、申请原因和表单字段
     * @return 新发起的运维申请视图；相同请求键重复提交时返回首次申请
     * @throws TodoNotFoundException                               商品或流程模板不存在，返回 404
     * @throws TodoConflictException                               请求键内容不一致、商品不可运维、发起人无办理角色、
     *                                                             存在互斥在途申请或模板版本不匹配，返回 409
     * @throws me.lendev.flow.common.exception.BadRequestException 运维节点未启用、SKU 无效或表单字段不合法，返回 400
     */
    @PostMapping("/{id}/operations")
    R<OperationView> start(@PathVariable @Positive long id, @Valid @RequestBody StartOperation request) {
        return R.ok(service.startOperation(id, request, ProductAccess.permit(ProductAccess.VIEW)));
    }
}
