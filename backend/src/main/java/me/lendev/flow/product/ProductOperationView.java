package me.lendev.flow.product;

import static me.lendev.flow.product.ProductData.*;
import static me.lendev.flow.product.ProductLifecycleView.*;
import static me.lendev.flow.product.ProductModels.*;
import static me.lendev.flow.product.ProductRules.*;
import static me.lendev.flow.product.ProductService.operationView;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Objects;

import me.lendev.flow.product.entity.ProductOperationRow;
import me.lendev.flow.product.entity.ProductRow;

/**
 * 根据在途申请及已批量载入的配置投影运维节点、状态和角色。
 */
final class ProductOperationView {
    private ProductOperationView() {
    }

    /**
     * 追加运维分组及运维节点视图；已结束的商品仍展示历史申请对应的节点。
     *
     * @param product    商品行
     * @param nodes      待追加的节点视图列表
     * @param current    当前发布的配置，可为 {@code null}
     * @param requests   运维申请行列表
     * @param operations 运维申请视图列表
     * @param index      本次读取的历史配置及进度
     */
    static void appendOperationNodes(ProductRow product, List<NodeView> nodes, Config current,
                                     List<ProductOperationRow> requests, List<OperationView> operations,
                                     ProductProgress.Index index) {
        var currentActions = current == null ? List.<Operation>of() : current.operations().stream().filter(Operation::enabled).toList();
        if (!currentActions.isEmpty() || !requests.isEmpty()) {
            String operationStatus = switch (product.getStatus()) {
                case LISTED -> operationStatus(operations, ACTIVE);
                case DELISTED -> DONE;
                default -> NOT_STARTED;
            };
            nodes.add(new NodeView(GROUP_KEY, null, "运维", operationStatus, "GROUP", null, operationRoles(operations)));
            currentActions.forEach(op -> nodes.add(actionNode(product, operations, op)));
            for (var row : requests) {
                if (nodes.stream().noneMatch(node -> node.key().equals(row.getActionCode()))) {
                    nodes.add(actionNode(product, operations, index.action(row)));
                }
            }
        }
    }

    /**
     * 汇总在办运维申请的进度文案。
     *
     * @param operations 运维申请视图列表
     * @return 进度文案；无在办申请时返回待生效或默认文案
     */
    static String operationProgress(List<OperationView> operations) {
        var rolesByAction = new LinkedHashMap<String, List<String>>();
        operations.stream().filter(ProductOperationView::handlingOperation).forEach(row -> {
            var roles = rolesByAction.computeIfAbsent(row.title(), title -> new ArrayList<>());
            if (row.currentRoleName() != null && !roles.contains(row.currentRoleName()))
                roles.add(row.currentRoleName());
        });
        if (rolesByAction.isEmpty()) {
            return operations.stream().filter(row -> PENDING_EFFECT.equals(row.status())).findFirst()
                    .map(row -> row.title() + " · 待生效").orElse("运维");
        }
        return String.join("；", rolesByAction.entrySet().stream().map(entry -> entry.getKey() + " · 运维中"
                + (entry.getValue().isEmpty() ? "" : " · " + String.join("、", entry.getValue()))).toList());
    }

    /**
     * 构造单个运维节点视图。
     *
     * @param product    商品行
     * @param operations 该节点的申请视图列表
     * @param op         运维节点配置
     * @return 节点视图
     */
    static NodeView actionNode(ProductRow product, List<OperationView> operations, Operation op) {
        var matching = operations.stream().filter(row -> row.nodeKey().equals(op.key())).toList();
        String status = NOT_STARTED;
        if (LISTED.equals(product.getStatus())) {
            status = operationStatus(matching, WAITING);
        } else if (DELISTED.equals(product.getStatus()) && DELIST.equals(op.kind())) {
            status = DONE;
        }
        return new NodeView(op.key(), GROUP_KEY, op.title(), status, op.kind(), op.kind(), operationRoles(matching));
    }

    /**
     * 计算运维节点状态。
     *
     * @param operations   该节点的申请视图列表
     * @param activeStatus 存在在办申请时使用的状态
     * @return 节点状态
     */
    static String operationStatus(List<OperationView> operations, String activeStatus) {
        if (operations.stream().anyMatch(ProductOperationView::handlingOperation)) return activeStatus;
        return operations.stream().anyMatch(row -> PENDING_EFFECT.equals(row.status())) ? PENDING_EFFECT : AVAILABLE;
    }

    /**
     * 判断申请是否仍在办理中（等待审批或已退回）。
     *
     * @param row 申请视图
     * @return 仍在办理中时返回 {@code true}
     */
    static boolean handlingOperation(OperationView row) {
        return WAITING.equals(row.status()) || RETURNED.equals(row.status());
    }

    /**
     * 汇总申请当前办理角色名称。
     *
     * @param operations 申请视图列表
     * @return 去重后的角色名称列表
     */
    static List<String> operationRoles(List<OperationView> operations) {
        return operations.stream().map(OperationView::currentRoleName).filter(Objects::nonNull).distinct().toList();
    }

    static ProductOperationRow assignedOperation(List<ProductOperationRow> matching, ProductProgress.Index index) {
        for (var row : matching) {
            var flow = index.flow(row.getFlowInstanceId());
            if (flow != null && index.action(row).steps().stream().anyMatch(step -> flow.assignedNodes().contains(step.key()))) {
                return row;
            }
        }
        return null;
    }

    /**
     * 判断 SKU 是否不存在互斥的在途调价申请。
     *
     * @param pending 在途申请行列表
     * @param sku     SKU ID
     * @return 无互斥申请时返回 {@code true}
     */
    static boolean noSkuConflict(List<ProductOperationRow> pending, long sku) {
        return pending.stream().noneMatch(row -> conflicts(row.getActionKind(), row.getSkuId(), REPRICE, sku));
    }

    /**
     * 将申请行和流程快照投影为申请视图，展示状态优先取流程结果。
     *
     * @param row   运维申请行
     * @param index 当前页的配置及进度
     * @return 申请视图
     */
    static OperationView project(ProductOperationRow row, ProductProgress.Index index) {
        var definition = index.action(row);
        var flow = WAITING.equals(row.getStatus()) ? index.flow(row.getFlowInstanceId()) : null;
        String status = row.getStatus();
        if (state(flow, DONE)) status = PENDING_EFFECT;
        else if (state(flow, CANCELLED)) status = CANCELLED;
        else if (flow != null && RETURNED.equals(flow.latestEvent()))
            status = RETURNED;
        var role = activeRoles(flow, definition.steps()).stream().findFirst().orElse(null);
        return operationView(row, definition.title(), status, role);
    }
}
