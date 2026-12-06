package me.lendev.flow.product;

import java.util.Objects;

/**
 * 商品中心的状态、运维类型常量，以及在途申请的互斥判定。
 */
final class ProductRules {

    /**
     * 商品状态：首发流程尚未完成，等待上架生效。
     */
    static final String PENDING_LIST = "PENDING_LIST";
    /**
     * 商品状态：已上架，可发起运维申请。
     */
    static final String LISTED = "LISTED";
    /**
     * 商品状态：已下架，运维已结束且不可恢复。
     */
    static final String DELISTED = "DELISTED";
    /**
     * 运维申请状态：等待审批，流程仍在办理中。
     */
    static final String WAITING = "WAITING_APPROVAL";
    /**
     * 运维申请状态：审批通过且业务结果已生效。
     */
    static final String APPLIED = "APPLIED";
    /**
     * 运维申请状态：流程已取消，业务结果未生效。
     */
    static final String CANCELLED = "CANCELLED";
    /**
     * 运维类型：商品下架。
     */
    static final String DELIST = "DELIST";
    /**
     * 运维类型：商品调价。
     */
    static final String REPRICE = "REPRICE";

    private ProductRules() {
    }

    /**
     * 判断新发起的运维申请与在途申请是否互斥。
     *
     * @param existingKind  在途申请的运维类型
     * @param existingSku   在途申请关联的 SKU ID，下架申请为 {@code null}
     * @param requestedKind 新申请的运维类型
     * @param requestedSku  新申请关联的 SKU ID，下架申请为 {@code null}
     * @return 任一方为下架时返回 {@code true}（下架与任何在途申请互斥）；否则同一 SKU 的申请互斥
     */
    static boolean conflicts(String existingKind, Long existingSku, String requestedKind, Long requestedSku) {
        return DELIST.equals(existingKind) || DELIST.equals(requestedKind) || Objects.equals(existingSku, requestedSku);
    }
}
