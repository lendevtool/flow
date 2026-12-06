package me.lendev.flow.product.mapper;

import com.mybatisflex.core.BaseMapper;
import me.lendev.flow.product.entity.ProductDefinitionRow;
import org.apache.ibatis.annotations.Mapper;

/**
 * 商品生命周期配置版本 wb_product_lifecycle_definition 表的数据访问接口。
 *
 * <p>继承 {@link BaseMapper} 提供的通用增删改查、条件查询和分页能力，不声明额外方法；
 * 本模块统一由 ProductRepository 编排读写，发布与退役时按配置版本行加锁。</p>
 */
@Mapper
public interface ProductDefinitionMapper extends BaseMapper<ProductDefinitionRow> {
}
