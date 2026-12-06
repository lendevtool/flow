package me.lendev.flow.product.entity;

import com.mybatisflex.annotation.Id;
import com.mybatisflex.annotation.KeyType;
import com.mybatisflex.annotation.Table;

import java.time.LocalDateTime;

import lombok.Getter;
import lombok.Setter;

/**
 * 商品运维审批申请实体，对应 wb_product_operation 表，承载调价和下架申请的流程绑定、申请输入、
 * 生效结果与幂等信息。
 *
 * <p>status 取值：WAITING_APPROVAL 待审批（运维流程进行中）、APPLIED 已生效（审批通过并已回写商品或价格）、
 * CANCELLED 已取消（流程被取消）。</p>
 *
 * <p>version 为乐观锁版本，每次写入递增；事件回写按申请加锁后携带该值更新，防止同一流程事件被重复应用。</p>
 */
@Getter
@Setter
@Table("wb_product_operation")
public class ProductOperationRow {

    /**
     * 系统主键，自增。
     */
    @Id(keyType = KeyType.Auto)
    private Long id;
    /**
     * 运维申请所属商品 ID。
     */
    private Long productId;
    /**
     * 调价申请关联的规格 ID；下架申请为 null。
     */
    private Long skuId;
    /**
     * 配置版本内稳定的运维节点编码。
     */
    private String actionCode;
    /**
     * 动作类别：REPRICE 调价、DELIST 下架。
     */
    private String actionKind;
    /**
     * 申请发起时固定的生命周期配置版本 ID。
     */
    private Long lifecycleDefinitionId;
    /**
     * 运维流程实例 ID，创建事务内绑定；尚未绑定时为 null。
     */
    private Long flowInstanceId;
    /**
     * 申请状态：WAITING_APPROVAL 待审批、APPLIED 已生效、CANCELLED 已取消。
     */
    private String status;
    /**
     * 运维申请原因，审批办结时取最终填报值。
     */
    private String reason;
    /**
     * 申请输入及固定价格维度 JSON，含发起后固定的 SKU、价格类型和币种。
     */
    private String inputJson;
    /**
     * 审批生效结果 JSON；审批尚未办结时为 null。
     */
    private String resultJson;
    /**
     * 实际回写生效时间；申请未生效时为 null。
     */
    private LocalDateTime appliedAt;
    /**
     * 申请关闭时间，审批生效或取消时写入。
     */
    private LocalDateTime closedAt;
    /**
     * 最后消费的运维流程事件 ID，作为事件回写的幂等水位；尚未消费事件时为 null。
     */
    private Long lastWorkflowEventId;
    /**
     * 商品和发起人范围内的运维幂等键。
     */
    private String requestKey;
    /**
     * 运维幂等请求摘要（SHA-256 十六进制），幂等回放时与本次请求比对。
     */
    private String requestHash;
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
