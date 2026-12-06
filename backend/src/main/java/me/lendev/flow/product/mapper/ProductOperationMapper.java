package me.lendev.flow.product.mapper;

import com.mybatisflex.core.BaseMapper;
import me.lendev.flow.product.entity.ProductOperationRow;
import org.apache.ibatis.annotations.Mapper;

/**
 * 商品运维审批申请 wb_product_operation 表的数据访问接口。
 *
 * <p>继承 {@link BaseMapper} 提供的通用增删改查、条件查询和分页能力，不声明额外方法；
 * 本模块统一由 ProductRepository 编排读写，事件回写时按申请行加锁。</p>
 */
@Mapper
public interface ProductOperationMapper extends BaseMapper<ProductOperationRow> {
}
