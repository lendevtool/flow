package me.lendev.flow.product;

import static me.lendev.flow.product.ProductConfigurations.*;
import static me.lendev.flow.product.ProductData.*;
import static me.lendev.flow.product.ProductModels.*;
import static me.lendev.flow.product.ProductWorkflow.*;

import java.util.Objects;

import lombok.RequiredArgsConstructor;
import me.lendev.flow.product.entity.ProductOperationRow;
import me.lendev.flow.product.entity.ProductRow;
import me.lendev.flow.workbench.todo.TodoNotFoundException;
import org.springframework.stereotype.Component;

/**
 * 加载并核对商品、申请和绑定的历史定义。加锁读取沿用调用者事务。
 */
@Component
@RequiredArgsConstructor
class ProductRecords {
    private final ProductRepository repository;
    private final ProductConfigurations configurations;

    /**
     * 读取商品行。
     *
     * @param id   商品 ID
     * @param lock 是否加行锁
     * @return 商品行
     * @throws TodoNotFoundException 商品不存在
     */
    ProductRow product(long id, boolean lock) {
        var row = repository.product(id, lock);
        if (row == null) throw new TodoNotFoundException();
        return row;
    }

    /**
     * 读取属于指定商品的运维申请。
     *
     * @param id      申请 ID
     * @param product 商品 ID
     * @return 申请行
     * @throws TodoNotFoundException 申请不存在或不属于该商品
     */
    ProductOperationRow operation(long id, long product) {
        var row = repository.operation(id, false);
        if (row == null || !Objects.equals(row.getProductId(), product)) throw new TodoNotFoundException();
        return row;
    }

    /**
     * 读取申请绑定的运维节点配置。
     *
     * @param row 运维申请行
     * @return 运维节点配置
     * @throws TodoNotFoundException 申请绑定的配置修订或其中的运维节点不存在
     */
    Operation actionFor(ProductOperationRow row) {
        var action = ProductConfigurations.operation(configurations.detail(row.getLifecycleDefinitionId()), row.getActionCode());
        if (action == null) throw new TodoNotFoundException();
        return action;
    }
}
