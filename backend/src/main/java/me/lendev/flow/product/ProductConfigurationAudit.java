package me.lendev.flow.product;

import static me.lendev.flow.audit.AuditOperation.*;

import java.util.List;
import java.util.Map;
import java.util.Set;

import lombok.RequiredArgsConstructor;
import me.lendev.flow.audit.AuditField;
import me.lendev.flow.audit.AuditHandler;
import me.lendev.flow.audit.AuditOperation;
import me.lendev.flow.audit.AuditSnapshots;
import me.lendev.flow.audit.Audited;
import me.lendev.flow.audit.model.AuditObject;
import me.lendev.flow.product.ProductModels.Config;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

/**
 * 记录配置版本、发布状态及配置结构摘要。
 *
 * <p>作为审计处理器为配置创建、更新、发布和停用提供变更前后快照；发布操作在流程模板审计完成后
 * 附加商品配置版本审计，两层审计的顺序由此保证。
 */
@Component
@RequiredArgsConstructor
class ProductConfigurationAudit implements AuditHandler {

    private final AuditSnapshots snapshots;
    private final ProductRepository repository;
    private final ObjectMapper json;

    /**
     * @return 本处理器支持的审计操作集合
     */
    @Override
    public Set<AuditOperation> operations() {
        return Set.of(PRODUCT_CONFIG_CREATE, PRODUCT_CONFIG_UPDATE, PRODUCT_CONFIG_PUBLISH, PRODUCT_CONFIG_RETIRE);
    }

    /**
     * 在业务方法执行前捕获变更前快照，并在业务方法返回后生成变更记录。
     *
     * @param operation 审计操作
     * @param args      业务方法入参：更新、停用和发布的第一个参数为配置修订 ID，发布时为变更前配置
     * @return 审计计划；配置不存在时仅记录新增
     */
    @Override
    public Plan prepare(AuditOperation operation, Object[] args) {
        var before = switch (operation) {
            case PRODUCT_CONFIG_PUBLISH -> capture((Config) args[0]);
            case PRODUCT_CONFIG_UPDATE, PRODUCT_CONFIG_RETIRE -> {
                var row = repository.definition((Long) args[0], false);
                yield row == null ? null : capture(object(row.getId().toString(), row.getCode(), row.getName()),
                        row.getStatus(), row.getRevision(), row.getVersion(), json.readTree(row.getNodeTreeJson()),
                        json.readTree(row.getOperationsJson()));
            }
            default -> null;
        };
        return result -> {
            var after = capture((Config) result);
            return List.of(before == null ? snapshots.created(after) : snapshots.updated(before, after));
        };
    }

    /**
     * 现有流程模板操作已在同一事务完成，此处附加商品配置版本审计。
     *
     * @param before 发布前的配置
     * @param after  发布后的配置
     * @return 发布后的配置
     */
    @Audited(PRODUCT_CONFIG_PUBLISH)
    @Transactional(rollbackFor = Exception.class)
    public Config published(Config before, Config after) {
        return after;
    }

    /**
     * 捕获配置详情快照。
     *
     * @param config 配置详情
     * @return 快照
     */
    private AuditSnapshots.Capture capture(Config config) {
        return capture(object(config.id(), config.code(), config.name()), config.status(), config.revision(), config.version(),
                config.nodes(), config.operations());
    }

    /**
     * 构造配置修订的审计对象。
     *
     * @param id   配置修订 ID
     * @param code 配置编码
     * @param name 配置名称
     * @return 审计对象
     */
    private static AuditObject object(String id, String code, String name) {
        return new AuditObject("PRODUCT_LIFECYCLE_DEFINITION", id, code, name, null, null);
    }

    /**
     * 捕获配置修订的可见字段快照。
     *
     * @param object     审计对象
     * @param status     配置状态
     * @param revision   修订号
     * @param version    数据版本
     * @param nodes      首发节点结构
     * @param operations 运维节点结构
     * @return 快照
     */
    private AuditSnapshots.Capture capture(AuditObject object, String status, int revision,
                                           long version, Object nodes, Object operations) {
        return snapshots.capture(object, Map.of(
                "name", AuditField.visible("配置名称", object.objectName()),
                "status", AuditField.visible("配置状态", status),
                "revision", AuditField.visible("配置修订", revision),
                "version", AuditField.visible("配置数据版本", version),
                "nodes", AuditField.visible("首发节点", nodes),
                "operations", AuditField.visible("运维节点", operations)));
    }
}
