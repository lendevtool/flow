package me.lendev.flow.product.entity;

import com.mybatisflex.annotation.Id;
import com.mybatisflex.annotation.KeyType;
import com.mybatisflex.annotation.Table;

import java.time.LocalDateTime;
import java.math.BigDecimal;

import lombok.Getter;
import lombok.Setter;

/**
 * 商品规格价格生效记录实体，对应 wb_product_price 表，承载各规格按价格类型和币种划分的价格历史。
 *
 * <p>价格按半开区间 [validFrom, validTo) 生效：调价生效时关闭旧价区间并开启新价区间，validTo 为 null 表示当前生效价。
 * 本表无状态列，也不设乐观锁版本列，价格记录只追加写入不更新。</p>
 */
@Getter
@Setter
@Table("wb_product_price")
public class ProductPriceRow {

    /**
     * 系统主键，自增。
     */
    @Id(keyType = KeyType.Auto)
    private Long id;
    /**
     * 价格所属规格主键。
     */
    private Long skuId;
    /**
     * 价格类型编码，如 RETAIL。
     */
    private String priceType;
    /**
     * 三位大写币种编码，如 CNY。
     */
    private String currency;
    /**
     * 该币种下的价格金额，最多 14 位整数和 6 位小数。
     */
    private BigDecimal amount;
    /**
     * 生效区间起点，包含该时刻。
     */
    private LocalDateTime validFrom;
    /**
     * 生效区间终点，不包含该时刻；为 null 表示当前仍然生效的价格。
     */
    private LocalDateTime validTo;
    /**
     * 产生该价格的调价申请 ID；首发初始价来源为空。
     */
    private Long sourceOperationId;
    /**
     * 创建时间，取应用本地时间，精确到毫秒。
     */
    private LocalDateTime createdAt;
}
