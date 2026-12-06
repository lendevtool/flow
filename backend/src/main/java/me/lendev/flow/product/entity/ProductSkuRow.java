package me.lendev.flow.product.entity;

import com.mybatisflex.annotation.Id;
import com.mybatisflex.annotation.KeyType;
import com.mybatisflex.annotation.Table;

import java.time.LocalDateTime;

import lombok.Getter;
import lombok.Setter;

/**
 * 商品销售规格实体，对应 wb_product_sku 表，承载商品下的规格编码、规格说明和计量单位。
 *
 * <p>status 取值：ACTIVE 有效（可被调价申请选择）、INACTIVE 停用（不可再发起调价）。</p>
 *
 * <p>version 为乐观锁版本，每次写入递增，规格更新时用于并发校验。</p>
 */
@Getter
@Setter
@Table("wb_product_sku")
public class ProductSkuRow {

    /**
     * 系统主键，自增。
     */
    @Id(keyType = KeyType.Auto)
    private Long id;
    /**
     * 规格所属商品 ID。
     */
    private Long productId;
    /**
     * 商品内唯一的规格编码。
     */
    private String code;
    /**
     * 规格说明。
     */
    private String specification;
    /**
     * 规格计量单位；未单独填写时为 null。
     */
    private String unit;
    /**
     * 规格状态：ACTIVE 有效、INACTIVE 停用。
     */
    private String status;
    /**
     * 乐观锁版本，每次写入递增。
     */
    private Long version;
    /**
     * 创建时间，取应用本地时间，精确到毫秒。
     */
    private LocalDateTime createdAt;
    /**
     * 最近更新时间，取应用本地时间，精确到毫秒。
     */
    private LocalDateTime updatedAt;
}
