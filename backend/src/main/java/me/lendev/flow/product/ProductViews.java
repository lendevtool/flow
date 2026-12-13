package me.lendev.flow.product;

import static me.lendev.flow.product.ProductModels.*;

import java.util.List;

import lombok.RequiredArgsConstructor;
import me.lendev.flow.common.response.Page;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 将有权限的流程快照投影成商品节点、字段和审批历史。
 *
 * <p>视图按商品绑定的配置修订还原首发节点，按当前发布版本判断运维节点是否可发起；
 * 字段取值和权限来自流程快照，未启动流程时按配置推导。不可见的字段、步骤和历史不返回给前端。
 */
@Service
@RequiredArgsConstructor
class ProductViews {

    private final ProductQueryService productQueryService;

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
        return productQueryService.list(page, size, actor);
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
        return productQueryService.lifecycle(id, requested, operationId, actor);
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
        return productQueryService.skus(product);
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
        return productQueryService.operations(product, page, size, actor);
    }
}
