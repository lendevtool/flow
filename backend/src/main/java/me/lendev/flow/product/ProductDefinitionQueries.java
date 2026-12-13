package me.lendev.flow.product;

import static me.lendev.flow.product.ProductConfigurations.*;
import static me.lendev.flow.product.ProductModels.*;

import java.util.Comparator;
import java.util.List;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import me.lendev.flow.audit.AuditParticipants;
import me.lendev.flow.common.response.Page;
import me.lendev.flow.product.entity.ProductDefinitionRow;
import org.springframework.stereotype.Component;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

/**
 * 读取商品生命周期配置修订，并在 JSON 快照和业务模型间转换。
 */
@Component
@RequiredArgsConstructor
@Slf4j
class ProductDefinitionQueries {
    private final ProductRepository repository;
    private final ObjectMapper json;

    private static final TypeReference<List<Node>> NODE_TYPE = new TypeReference<>() {
    };
    private static final TypeReference<List<Operation>> OPERATION_TYPE = new TypeReference<>() {
    };

    /**
     * 读取配置修订详情。
     *
     * @param id 配置修订 ID
     * @return 配置详情
     * @throws TodoNotFoundException 配置修订不存在
     */
    Config detail(long id) {
        return resolve(require(repository.definition(id, false)));
    }

    /**
     * 读取指定配置编码下最新发布的修订。
     *
     * @param code 配置编码
     * @param lock 是否加行锁
     * @return 最新发布的配置；不存在时返回 {@code null}
     */
    Config latest(String code, boolean lock) {
        var row = repository.latestDefinition(code, true, lock);
        if (row == null) return null;
        return resolve(row);
    }

    /**
     * 读取商品绑定配置所在编码的当前发布版本，用于判断运维节点是否仍然可用。
     *
     * @param row  商品绑定的配置修订行
     * @param lock 是否加行锁
     * @return 当前发布的配置；不存在时返回 {@code null}
     */
    Config currentFor(ProductDefinitionRow row, boolean lock) {
        return latest(row.getCode(), lock);
    }

    /**
     * 读取新建商品使用的已发布配置。
     *
     * @param lock 是否加行锁；加锁读用于串行化并发的新建请求
     * @return 最近发布的配置
     * @throws TodoConflictException 没有已发布的配置
     */
    Config startDefinition(boolean lock) {
        var row = repository.latestPublished(lock);
        if (row == null) {
            log.info("新建商品失败：缺少已发布的商品业务节点配置，requestId={}", AuditParticipants.currentRequestId());
            throw conflict("error.product.configuration.required");
        }
        return resolve(row);
    }

    /**
     * 分页查询配置修订。
     *
     * @param page 页码，从 1 开始
     * @param size 每页条数
     * @return 配置详情分页数据
     */
    Page<Config> page(int page, int size) {
        var rows = repository.definitions(page, size);
        return mapped(rows, rows.getPageData().stream().map(this::resolve).toList());
    }

    /**
     * 将配置行还原为配置详情，节点按层级和顺序排列，运维节点按顺序排列。
     *
     * @param row 配置修订行
     * @return 配置详情
     * @throws TodoNotFoundException 入参为 {@code null}
     */
    Config resolve(ProductDefinitionRow row) {
        require(row);
        var nodes = json.readValue(row.getNodeTreeJson(), NODE_TYPE);
        var operations = json.readValue(row.getOperationsJson(), OPERATION_TYPE);
        return new Config(row.getId().toString(), row.getCode(), row.getRevision(), row.getName(), row.getStatus(),
                row.getVersion(), orderedNodes(nodes), operations.stream().sorted(Comparator.comparingInt(Operation::order)).toList());
    }

    /**
     * 将节点和运维配置写入配置行的 JSON 快照字段。
     *
     * @param row        配置修订行
     * @param nodes      首发节点列表
     * @param operations 运维节点列表
     */
    void snapshot(ProductDefinitionRow row, List<Node> nodes, List<Operation> operations) {
        row.setNodeTreeJson(json.writeValueAsString(nodes));
        row.setOperationsJson(json.writeValueAsString(operations));
    }
}
