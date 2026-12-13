package me.lendev.flow.product;

import static me.lendev.flow.product.ProductRules.WAITING;
import static me.lendev.flow.product.entity.table.ProductDefinitionRowTableDef.PRODUCT_DEFINITION_ROW;
import static me.lendev.flow.product.entity.table.ProductOperationRowTableDef.PRODUCT_OPERATION_ROW;
import static me.lendev.flow.product.entity.table.ProductPriceRowTableDef.PRODUCT_PRICE_ROW;
import static me.lendev.flow.product.entity.table.ProductRowTableDef.PRODUCT_ROW;
import static me.lendev.flow.product.entity.table.ProductSkuRowTableDef.PRODUCT_SKU_ROW;

import com.mybatisflex.core.query.QueryWrapper;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import lombok.RequiredArgsConstructor;
import me.lendev.flow.common.mybatis.QueryBatches;
import me.lendev.flow.common.response.Page;
import me.lendev.flow.product.entity.ProductDefinitionRow;
import me.lendev.flow.product.entity.ProductOperationRow;
import me.lendev.flow.product.entity.ProductPriceRow;
import me.lendev.flow.product.entity.ProductRow;
import me.lendev.flow.product.entity.ProductSkuRow;
import me.lendev.flow.product.mapper.ProductDefinitionMapper;
import me.lendev.flow.product.mapper.ProductMapper;
import me.lendev.flow.product.mapper.ProductOperationMapper;
import me.lendev.flow.product.mapper.ProductPriceMapper;
import me.lendev.flow.product.mapper.ProductSkuMapper;
import org.springframework.stereotype.Repository;

/**
 * 商品业务表的持久化边界，写入前由服务锁定商品或配置行。
 *
 * <p>方法参数中的 {@code lock} 为 {@code true} 时追加 {@code FOR UPDATE} 行锁，
 * 调用方必须已处于事务中，且应先锁商品行再锁申请行以保持加锁顺序一致。
 */
@Repository
@RequiredArgsConstructor
class ProductRepository {

    private final ProductMapper products;
    private final ProductDefinitionMapper definitions;
    private final ProductSkuMapper skus;
    private final ProductOperationMapper operations;
    private final ProductPriceMapper prices;

    /**
     * 按主键查询商品。
     *
     * @param id   商品 ID
     * @param lock 是否加行锁
     * @return 商品行，不存在时返回 {@code null}
     */
    ProductRow product(long id, boolean lock) {
        return products.selectOneByQuery(lock(QueryWrapper.create().where(PRODUCT_ROW.ID.eq(id)), lock));
    }

    /**
     * 按创建人和幂等请求键查询商品，用于创建请求的幂等判定。
     *
     * @param actor 创建人用户 ID
     * @param key   客户端幂等请求键
     * @param lock  是否加行锁；加锁读可等待并发的同键请求提交
     * @return 已存在的商品行，不存在时返回 {@code null}
     */
    ProductRow createRequest(int actor, String key, boolean lock) {
        var query = QueryWrapper.create().where(PRODUCT_ROW.CREATED_BY.eq(actor)).and(PRODUCT_ROW.CREATE_REQUEST_KEY.eq(key));
        return products.selectOneByQuery(lock(query, lock));
    }

    /**
     * 分页查询商品，按最近更新时间和 ID 倒序。
     *
     * @param page 页码，从 1 开始
     * @param size 每页条数
     * @return 商品分页数据
     */
    Page<ProductRow> products(int page, int size) {
        var query = QueryWrapper.create().select(PRODUCT_ROW.ID, PRODUCT_ROW.CODE, PRODUCT_ROW.NAME,
                        PRODUCT_ROW.CATEGORY_CODE, PRODUCT_ROW.BRAND, PRODUCT_ROW.UNIT, PRODUCT_ROW.STATUS,
                        PRODUCT_ROW.UPDATED_AT, PRODUCT_ROW.LIFECYCLE_DEFINITION_ID, PRODUCT_ROW.LAUNCH_FLOW_INSTANCE_ID)
                .orderBy(PRODUCT_ROW.UPDATED_AT.desc(), PRODUCT_ROW.ID.desc());
        return Page.convert(products.paginate(page, size, query));
    }

    /**
     * 按主键查询配置修订。
     *
     * @param id   配置修订 ID
     * @param lock 是否加行锁
     * @return 配置修订行，不存在时返回 {@code null}
     */
    ProductDefinitionRow definition(long id, boolean lock) {
        return definitions.selectOneByQuery(lock(QueryWrapper.create().where(PRODUCT_DEFINITION_ROW.ID.eq(id)), lock));
    }

    /**
     * 批量定位商品和运维单实际绑定的配置修订，不跟随最新发布版本。
     */
    List<ProductDefinitionRow> definitions(Collection<Long> ids) {
        return QueryBatches.byId(ids, batch -> definitions.selectListByQuery(QueryWrapper.create()
                .where(PRODUCT_DEFINITION_ROW.ID.in(batch))));
    }

    List<ProductOperationRow> pendingByProducts(List<Long> ids) {
        return QueryBatches.byId(ids, batch -> operations.selectListByQuery(operationSummary()
                .where(PRODUCT_OPERATION_ROW.PRODUCT_ID.in(batch)).and(PRODUCT_OPERATION_ROW.STATUS.eq(WAITING))
                .orderBy(PRODUCT_OPERATION_ROW.ID.desc())));
    }

    /**
     * 首发来源必须存在对应商品。
     */
    boolean productsExist(List<Long> ids) {
        return QueryBatches.byId(ids, batch -> products.selectObjectListByQueryAs(QueryWrapper.create()
                .select(PRODUCT_ROW.ID).where(PRODUCT_ROW.ID.in(batch)), Long.class)).size() == ids.size();
    }

    /**
     * 运维来源必须同时存在申请和所属商品。
     */
    boolean operationsExist(List<Long> ids) {
        return QueryBatches.byId(ids, batch -> operations.selectObjectListByQueryAs(QueryWrapper.create()
                .select(PRODUCT_OPERATION_ROW.ID).from(PRODUCT_OPERATION_ROW)
                .innerJoin(PRODUCT_ROW).on(PRODUCT_ROW.ID.eq(PRODUCT_OPERATION_ROW.PRODUCT_ID))
                .where(PRODUCT_OPERATION_ROW.ID.in(batch)), Long.class)).size() == ids.size();
    }

    /**
     * 查询指定配置编码下修订号最大的修订。
     *
     * @param code      配置编码
     * @param published {@code true} 仅取已发布修订，{@code false} 取任意状态
     * @param lock      是否加行锁
     * @return 修订号最大的配置行，不存在时返回 {@code null}
     */
    ProductDefinitionRow latestDefinition(String code, boolean published, boolean lock) {
        var query = QueryWrapper.create().where(PRODUCT_DEFINITION_ROW.CODE.eq(code))
                .and(PRODUCT_DEFINITION_ROW.STATUS.eq("PUBLISHED", published))
                .orderBy(PRODUCT_DEFINITION_ROW.REVISION.desc()).limit(1);
        return definitions.selectOneByQuery(lock(query, lock));
    }

    /**
     * 查询最近发布的配置修订，作为新建商品的生命周期配置。
     *
     * @param lock 是否加行锁；加锁读用于串行化同版本新建
     * @return 最近发布的配置行，不存在时返回 {@code null}
     */
    ProductDefinitionRow latestPublished(boolean lock) {
        var query = QueryWrapper.create().where(PRODUCT_DEFINITION_ROW.STATUS.eq("PUBLISHED"))
                .orderBy(PRODUCT_DEFINITION_ROW.PUBLISHED_AT.desc(), PRODUCT_DEFINITION_ROW.ID.desc()).limit(1);
        return definitions.selectOneByQuery(lock(query, lock));
    }

    /**
     * 分页查询配置修订，按配置编码升序、修订号倒序。
     *
     * @param page 页码，从 1 开始
     * @param size 每页条数
     * @return 配置修订分页数据
     */
    Page<ProductDefinitionRow> definitions(int page, int size) {
        var query = QueryWrapper.create().orderBy(PRODUCT_DEFINITION_ROW.CODE.asc(), PRODUCT_DEFINITION_ROW.REVISION.desc());
        return Page.convert(definitions.paginate(page, size, query));
    }

    /**
     * 按主键查询运维申请。
     *
     * @param id   申请 ID
     * @param lock 是否加行锁
     * @return 申请行，不存在时返回 {@code null}
     */
    ProductOperationRow operation(long id, boolean lock) {
        return operations.selectOneByQuery(lock(QueryWrapper.create().where(PRODUCT_OPERATION_ROW.ID.eq(id)), lock));
    }

    /**
     * 按商品、发起人和幂等请求键加锁查询运维申请，用于发起请求的幂等判定。
     *
     * @param product 商品 ID
     * @param actor   发起人用户 ID
     * @param key     客户端幂等请求键
     * @return 已存在的申请行，不存在时返回 {@code null}
     */
    ProductOperationRow operationRequest(long product, int actor, String key) {
        return operations.selectOneByQuery(QueryWrapper.create().where(PRODUCT_OPERATION_ROW.PRODUCT_ID.eq(product))
                .and(PRODUCT_OPERATION_ROW.CREATED_BY.eq(actor)).and(PRODUCT_OPERATION_ROW.REQUEST_KEY.eq(key)).forUpdate());
    }

    /**
     * 查询商品的在途（等待审批）运维申请。
     *
     * @param product 商品 ID
     * @param lock    是否加行锁；发起申请时加锁以判定互斥
     * @return 在途申请列表，无在途申请时为空列表
     */
    List<ProductOperationRow> pending(long product, boolean lock) {
        var query = QueryWrapper.create().where(PRODUCT_OPERATION_ROW.PRODUCT_ID.eq(product)).and(PRODUCT_OPERATION_ROW.STATUS.eq(WAITING));
        return operations.selectListByQuery(lock(query, lock));
    }

    /**
     * 查询商品最近 100 条运维申请，按 ID 倒序。
     *
     * @param product 商品 ID
     * @return 申请列表
     */
    List<ProductOperationRow> operations(long product) {
        return operations.selectListByQuery(operationQuery(product).limit(100));
    }

    /**
     * 分页查询商品的运维申请，按 ID 倒序。
     *
     * @param product 商品 ID
     * @param page    页码，从 1 开始
     * @param size    每页条数
     * @return 申请分页数据
     */
    Page<ProductOperationRow> operations(long product, int page, int size) {
        var query = operationSummary().where(PRODUCT_OPERATION_ROW.PRODUCT_ID.eq(product)).orderBy(PRODUCT_OPERATION_ROW.ID.desc());
        return Page.convert(operations.paginate(page, size, query));
    }

    /**
     * 列表不需要申请表单、审批结果正文和幂等参数。
     */
    private static QueryWrapper operationSummary() {
        return QueryWrapper.create().select(PRODUCT_OPERATION_ROW.ID, PRODUCT_OPERATION_ROW.PRODUCT_ID,
                PRODUCT_OPERATION_ROW.LIFECYCLE_DEFINITION_ID, PRODUCT_OPERATION_ROW.FLOW_INSTANCE_ID,
                PRODUCT_OPERATION_ROW.ACTION_CODE, PRODUCT_OPERATION_ROW.ACTION_KIND, PRODUCT_OPERATION_ROW.STATUS,
                PRODUCT_OPERATION_ROW.REASON, PRODUCT_OPERATION_ROW.SKU_ID, PRODUCT_OPERATION_ROW.CREATED_AT);
    }

    private static QueryWrapper operationQuery(long product) {
        return QueryWrapper.create().where(PRODUCT_OPERATION_ROW.PRODUCT_ID.eq(product)).orderBy(PRODUCT_OPERATION_ROW.ID.desc());
    }

    /**
     * 按主键查询 SKU。
     *
     * @param id SKU ID
     * @return SKU 行，不存在时返回 {@code null}
     */
    ProductSkuRow sku(long id) {
        return skus.selectOneById(id);
    }

    /**
     * 查询商品的全部 SKU，按 ID 升序。
     *
     * @param product 商品 ID
     * @return SKU 列表
     */
    List<ProductSkuRow> skus(long product) {
        return skus.selectListByQuery(QueryWrapper.create().where(PRODUCT_SKU_ROW.PRODUCT_ID.eq(product)).orderBy(PRODUCT_SKU_ROW.ID.asc()));
    }

    /**
     * 加锁查询指定 SKU、价格类型和币种下当前生效的价格，用于调价时关闭旧价格。
     *
     * @param sku      SKU ID
     * @param type     价格类型
     * @param currency 币种编码
     * @return 当前生效的价格行，不存在时返回 {@code null}
     */
    ProductPriceRow currentPrice(long sku, String type, String currency) {
        return prices.selectOneByQuery(currentPricesQuery(sku).and(PRODUCT_PRICE_ROW.PRICE_TYPE.eq(type))
                .and(PRODUCT_PRICE_ROW.CURRENCY.eq(currency))
                .orderBy(PRODUCT_PRICE_ROW.VALID_FROM.desc(), PRODUCT_PRICE_ROW.ID.desc()).limit(1).forUpdate());
    }

    /**
     * 批量读取当前价格，每个 SKU 内保持价格主键升序。写侧仍按币种和类型加锁。
     */
    Map<Long, List<ProductPriceRow>> currentPricesBySkuIds(List<Long> ids) {
        return QueryBatches.byId(ids, batch -> prices.selectListByQuery(QueryWrapper.create()
                        .where(PRODUCT_PRICE_ROW.SKU_ID.in(batch)).and(PRODUCT_PRICE_ROW.VALID_TO.isNull())
                        .orderBy(PRODUCT_PRICE_ROW.SKU_ID.asc(), PRODUCT_PRICE_ROW.ID.asc())))
                .stream().collect(Collectors.groupingBy(ProductPriceRow::getSkuId));
    }

    private static QueryWrapper currentPricesQuery(long sku) {
        return QueryWrapper.create().where(PRODUCT_PRICE_ROW.SKU_ID.eq(sku)).and(PRODUCT_PRICE_ROW.VALID_TO.isNull());
    }

    /**
     * 插入商品行，仅写入非空字段。
     *
     * @param row 待插入的商品行
     */
    void insert(ProductRow row) {
        products.insertSelective(row);
    }

    /**
     * 插入配置修订行，仅写入非空字段。
     *
     * @param row 待插入的配置修订行
     */
    void insert(ProductDefinitionRow row) {
        definitions.insertSelective(row);
    }

    /**
     * 插入运维申请行，仅写入非空字段。
     *
     * @param row 待插入的申请行
     */
    void insert(ProductOperationRow row) {
        operations.insertSelective(row);
    }

    /**
     * 插入 SKU 行，仅写入非空字段。
     *
     * @param row 待插入的 SKU 行
     */
    void insert(ProductSkuRow row) {
        skus.insertSelective(row);
    }

    /**
     * 插入价格行，仅写入非空字段。
     *
     * @param row 待插入的价格行
     */
    void insert(ProductPriceRow row) {
        prices.insertSelective(row);
    }

    /**
     * 更新商品行，忽略空字段。
     *
     * @param row 待更新的商品行
     */
    void update(ProductRow row) {
        products.update(row, false);
    }

    /**
     * 更新配置修订行，忽略空字段。
     *
     * @param row 待更新的配置修订行
     */
    void update(ProductDefinitionRow row) {
        definitions.update(row, false);
    }

    /**
     * 更新运维申请行，忽略空字段。
     *
     * @param row 待更新的申请行
     */
    void update(ProductOperationRow row) {
        operations.update(row, false);
    }

    /**
     * 更新价格行，忽略空字段。
     *
     * @param row 待更新的价格行
     */
    void update(ProductPriceRow row) {
        prices.update(row, false);
    }

    private static QueryWrapper lock(QueryWrapper query, boolean lock) {
        return lock ? query.forUpdate() : query;
    }
}
