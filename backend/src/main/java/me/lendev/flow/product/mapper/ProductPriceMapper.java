package me.lendev.flow.product.mapper;

import com.mybatisflex.core.BaseMapper;
import me.lendev.flow.product.entity.ProductPriceRow;
import org.apache.ibatis.annotations.Mapper;

/**
 * 商品规格价格生效记录 wb_product_price 表的数据访问接口。
 *
 * <p>继承 {@link BaseMapper} 提供的通用增删改查、条件查询和分页能力，不声明额外方法；
 * 本模块统一由 ProductRepository 编排读写，价格记录仅追加写入并按需关闭旧价区间。</p>
 */
@Mapper
public interface ProductPriceMapper extends BaseMapper<ProductPriceRow> {
}
