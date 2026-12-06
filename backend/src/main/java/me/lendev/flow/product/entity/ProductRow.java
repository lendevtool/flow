package me.lendev.flow.product.entity;

import com.mybatisflex.annotation.Id;
import com.mybatisflex.annotation.KeyType;
import com.mybatisflex.annotation.Table;

import java.time.LocalDateTime;

import lombok.Getter;
import lombok.Setter;

/**
 * 商品主档实体，对应 wb_product 表，承载商品基础资料、首发流程绑定、结构化商品资料和上架状态。
 *
 * <p>status 取值：PENDING_LIST 待上架（首发审批进行中）、LISTED 已上架（首发完成并开放运维申请）、
 * DELISTED 已下架（下架审批生效后的终态）。</p>
 *
 * <p>version 为乐观锁版本，每次业务写入递增；服务层按商品行加锁后携带该值更新，避免并发写入相互覆盖。</p>
 */
@Getter
@Setter
@Table("wb_product")
public class ProductRow {

    /**
     * 系统主键，自增。
     */
    @Id(keyType = KeyType.Auto)
    private Long id;
    /**
     * 商品稳定编号，创建时生成，创建后不再变更。
     */
    private String code;
    /**
     * 商品名称，首发基础资料确认后写入生效值。
     */
    private String name;
    /**
     * 商品分类编码，未填写时为 null。
     */
    private String categoryCode;
    /**
     * 品牌，未填写时为 null。
     */
    private String brand;
    /**
     * 计量单位，未填写时为 null。
     */
    private String unit;
    /**
     * 商品状态：PENDING_LIST 待上架、LISTED 已上架、DELISTED 已下架。
     */
    private String status;
    /**
     * 商品创建时固定的生命周期配置版本 ID，指向 wb_product_lifecycle_definition 主键。
     */
    private Long lifecycleDefinitionId;
    /**
     * 首发流程实例 ID，创建事务内绑定；尚未绑定时为 null。
     */
    private Long launchFlowInstanceId;
    /**
     * 尚未生效的首发结构化资料 JSON，含包装资料、SKU 明细和价格明细分组。
     */
    private String launchDraftJson;
    /**
     * 商品生效资料及附件引用 JSON，首发流程完成后写入。
     */
    private String profileJson;
    /**
     * 实际首发上架时间；尚未上架时为 null。
     */
    private LocalDateTime listedAt;
    /**
     * 实际下架时间；未下架时为 null。
     */
    private LocalDateTime delistedAt;
    /**
     * 最后消费的首发流程事件 ID，作为事件回写的幂等水位；尚未消费事件时为 null。
     */
    private Long lastLaunchEventId;
    /**
     * 发起人范围内的新建幂等键，与创建人共同保证同一请求只创建一件商品。
     */
    private String createRequestKey;
    /**
     * 新建请求内容摘要（SHA-256 十六进制），幂等回放时与本次请求比对。
     */
    private String createRequestHash;
    /**
     * 乐观锁版本，每次写入递增。
     */
    private Long version;
    /**
     * 创建人用户 ID。
     */
    private Integer createdBy;
    /**
     * 创建时间，取应用本地时间，精确到毫秒。
     */
    private LocalDateTime createdAt;
    /**
     * 最近更新时间，取应用本地时间，精确到毫秒。
     */
    private LocalDateTime updatedAt;
}
