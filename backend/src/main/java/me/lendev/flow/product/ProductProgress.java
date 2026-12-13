package me.lendev.flow.product;

import static me.lendev.flow.product.ProductRules.LISTED;
import static me.lendev.flow.product.ProductRules.PENDING_LIST;
import static me.lendev.flow.product.ProductRules.WAITING;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import lombok.RequiredArgsConstructor;
import me.lendev.flow.product.ProductModels.Config;
import me.lendev.flow.product.ProductModels.Operation;
import me.lendev.flow.product.entity.ProductOperationRow;
import me.lendev.flow.product.entity.ProductRow;
import me.lendev.flow.workbench.flow.WorkflowBusinessService;
import me.lendev.flow.workbench.flow.WorkflowBusinessService.Progress;
import me.lendev.flow.workbench.flow.WorkflowBusinessService.ProgressRequest;
import me.lendev.flow.workbench.todo.TodoNotFoundException;
import org.springframework.stereotype.Component;

/**
 * 按当前页批量加载配置修订和流程进度，所有索引只在当前请求和用户内使用。
 */
@Component
@RequiredArgsConstructor
class ProductProgress {
    private final ProductRepository repository;
    private final ProductConfigurations configurations;
    private final WorkflowBusinessService workflows;

    record Index(Map<Long, Config> configs, Map<Long, Progress> flows) {
        Config config(long id) {
            var config = configs.get(id);
            if (config == null) throw new TodoNotFoundException();
            return config;
        }

        Operation action(ProductOperationRow row) {
            var action = ProductConfigurations.operation(config(row.getLifecycleDefinitionId()), row.getActionCode());
            if (action == null) throw new TodoNotFoundException();
            return action;
        }

        Progress flow(Long id) {
            return id == null ? null : flows.get(id);
        }
    }

    /**
     * 商品分页只关心待首发商品和已上架商品的在途申请。
     */
    Map<Long, List<ProductOperationRow>> pending(List<ProductRow> products) {
        var ids = products.stream().filter(row -> LISTED.equals(row.getStatus())).map(ProductRow::getId).toList();
        return repository.pendingByProducts(ids).stream().collect(Collectors.groupingBy(ProductOperationRow::getProductId));
    }

    Index page(List<ProductRow> products, List<ProductOperationRow> operations, int actor) {
        var launches = products.stream().filter(row -> PENDING_LIST.equals(row.getStatus())).toList();
        return load(launches, operations, actor, new HashMap<>(), false);
    }

    /**
     * 生命周期页额外读取首发历史轮次。已解析的绑定配置和当前配置无需重复解析。
     */
    Index lifecycle(ProductRow product, List<ProductOperationRow> operations, int actor, Config fixed, Config current) {
        var configs = new HashMap<Long, Config>();
        configs.put(product.getLifecycleDefinitionId(), fixed);
        if (current != null) configs.put(Long.valueOf(current.id()), current);
        return load(List.of(product), operations, actor, configs, true);
    }

    private Index load(List<ProductRow> launches, List<ProductOperationRow> operations, int actor,
                       Map<Long, Config> configs, boolean lifecycle) {
        var ids = new ArrayList<Long>();
        var requests = new ArrayList<ProgressRequest>();
        for (var product : launches) {
            ids.add(product.getLifecycleDefinitionId());
            if (product.getLaunchFlowInstanceId() != null) {
                requests.add(new ProgressRequest(ProductWorkflow.launchSource(product.getId(), null),
                        product.getLaunchFlowInstanceId(), lifecycle));
            }
        }
        for (var row : operations) {
            ids.add(row.getLifecycleDefinitionId());
            if (row.getFlowInstanceId() != null && WAITING.equals(row.getStatus())) {
                requests.add(new ProgressRequest(ProductWorkflow.operationSource(row.getId(), null), row.getFlowInstanceId(), false));
            }
        }
        ids.removeIf(configs::containsKey);
        repository.definitions(ids).forEach(row -> configs.put(row.getId(), configurations.resolve(row)));
        return new Index(configs, workflows.progressForBusiness(requests, actor));
    }
}
