package me.lendev.flow.product.entity;

import com.mybatisflex.annotation.Id;
import com.mybatisflex.annotation.KeyType;
import com.mybatisflex.annotation.Table;

import java.time.LocalDateTime;

import lombok.Getter;
import lombok.Setter;

/**
 * 商品生命周期配置版本实体，对应 wb_product_lifecycle_definition 表，承载两级首发节点树、
 * 有序运维节点及其步骤权限和流程模板绑定。
 *
 * <p>status 取值：DRAFT 草稿（可编辑）、PUBLISHED 已发布（商品创建与运维申请按此版本执行）、
 * RETIRED 已退役（不再用于新建商品）。</p>
 *
 * <p>version 为乐观锁版本，每次保存或发布递增；配置编辑与发布接口按该值校验并发修改。</p>
 */
@Getter
@Setter
@Table("wb_product_lifecycle_definition")
public class ProductDefinitionRow {

    /**
     * 系统主键，自增。
     */
    @Id(keyType = KeyType.Auto)
    private Long id;
    /**
     * 配置稳定编码，创建后固定；同一编码通过 revision 区分版本。
     */
    private String code;
    /**
     * 版本号，同一配置编码下递增。
     */
    private Integer revision;
    /**
     * 配置名称。
     */
    private String name;
    /**
     * 配置状态：DRAFT 草稿、PUBLISHED 已发布、RETIRED 已退役。
     */
    private String status;
    /**
     * 首发流程模板版本 ID；草稿为空，发布时写入。
     */
    private Long launchDefinitionId;
    /**
     * 两级首发节点和步骤权限 JSON。
     */
    private String nodeTreeJson;
    /**
     * 有序运维节点、步骤权限和模板绑定 JSON。
     */
    private String operationsJson;
    /**
     * 发布时间；草稿未发布时为 null。
     */
    private LocalDateTime publishedAt;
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
