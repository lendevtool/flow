package me.lendev.flow.workbench.flow;

import java.util.List;
import java.util.Map;
import java.util.Set;

import me.lendev.flow.workbench.flow.WorkflowBusinessService.Event;
import me.lendev.flow.workbench.flow.WorkflowBusinessService.EventType;
import me.lendev.flow.workbench.todo.TodoBusinessSource;
import me.lendev.flow.workbench.todo.TodoModels.Source;
import tools.jackson.databind.JsonNode;

/**
 * 业务模块的角色流程适配器。每个模块编码只注册一个 Spring Bean。
 */
public interface WorkflowBusinessSource extends TodoBusinessSource {

    /**
     * 检查本次发起人、业务单状态和允许使用的模板。首次发起时调用。
     */
    boolean mayStart(Source source, String templateCode);

    /**
     * 检查指定用户是否可以查询此业务单关联的流程摘要。
     */
    boolean mayRead(Source source, int viewer);

    /**
     * 同一模块的一批业务单必须全部可读。未提供批量授权的模块保留逐单判定。
     */
    default boolean mayReadAll(List<Source> sources, int viewer) {
        return sources.stream().allMatch(source -> mayRead(source, viewer));
    }

    /**
     * 检查来源服务是否有权取消此单据对应的流程。
     */
    default boolean mayCancel(Source source, int actor) {
        return false;
    }

    /**
     * 允许业务初始化的字段编码，默认不接收业务字段。
     */
    default Set<String> inputFields(Source source, String templateCode) {
        return Set.of();
    }

    /**
     * 只能从业务单据发起的模板编码。
     */
    default Set<String> businessOnlyTemplates() {
        return Set.of();
    }

    /**
     * 由对应业务配置独立管理版本的专用模板编码。
     */
    default Set<String> managedBusinessTemplates() {
        return Set.of();
    }

    /**
     * 校验并规范化节点提交的业务字段。调用方已校验可编辑范围。
     */
    default Map<String, JsonNode> normalizeFields(Source source, Map<String, JsonNode> values) {
        return values;
    }

    /**
     * 将节点可编辑字段缩小到本次业务申请的范围。默认沿用模板权限。
     */
    default List<String> editableFields(Source source, List<String> templateFields) {
        return templateFields;
    }

    /**
     * 将运行时允许的驳回目标缩小到业务允许的范围。
     */
    default List<String> rejectTargets(Source source, String nodeKey, List<String> candidates) {
        return candidates;
    }

    /**
     * 校验从当前步骤收回到原推进步骤的业务边界。
     */
    default boolean mayRecall(Source source, String fromNodeKey, String toNodeKey) {
        return true;
    }

    /**
     * 在流程实例锁和提交事务内校验合并后的值并应用来源业务的明细变更。
     * 明细参数仅由来源业务入口提供，普通流程提交时为空。
     */
    default void beforeSubmit(Source source, String nodeKey, int actor, Map<String, JsonNode> merged,
                              JsonNode recordChanges, boolean completing) {
    }

    /**
     * 按用户和步骤限制详情、历史和附件可见字段。步骤为空时用于实例汇总。
     */
    default Set<String> visibleFields(Source source, int actor, String nodeKey, Set<String> fields) {
        return fields;
    }

    /**
     * 是否要求通用流程详情与处理入口同时满足业务 read 权限。
     */
    default boolean restrictInstanceRead() {
        return false;
    }

    /**
     * 允许投递给业务模块的字段编码，默认仅投递事件元数据。
     */
    default Set<String> outputFields(Source source, String templateCode, EventType type) {
        return Set.of();
    }

    /**
     * 默认订阅完成和取消。也可订阅驳回、收回和待分派。
     */
    default Set<EventType> subscriptions() {
        return Set.of(EventType.COMPLETED, EventType.CANCELLED);
    }

    /**
     * 处理已提交的流程事件。失败时抛出异常，由队列重试。 使用 eventId 去重，在同一个业务事务中保存去重记录和业务状态。
     *
     * @param event 待投递的流程事件
     * @throws Exception 业务适配器可抛出其依赖声明的受检异常，投递队列统一处理重试
     */
    @SuppressWarnings("java:S112")
    void onEvent(Event event) throws Exception;
}
