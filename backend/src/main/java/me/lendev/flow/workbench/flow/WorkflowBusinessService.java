package me.lendev.flow.workbench.flow;

import static me.lendev.flow.common.exception.BadRequestException.localized;

import jakarta.validation.Validator;
import jakarta.validation.constraints.*;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;

import lombok.RequiredArgsConstructor;
import me.lendev.flow.audit.AuditParticipants;
import me.lendev.flow.audit.AuditSystemContext;
import me.lendev.flow.common.response.Page;
import me.lendev.flow.field.FieldModels;
import me.lendev.flow.field.FieldModels.Option;
import me.lendev.flow.workbench.flow.FlowModels.RunStatus;
import me.lendev.flow.workbench.flow.WorkflowRuntimeModels.Action;
import me.lendev.flow.workbench.todo.TodoConflictException;
import me.lendev.flow.workbench.todo.TodoModels.Source;
import me.lendev.flow.workbench.todo.TodoNotFoundException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;

/**
 * 同应用业务服务的新版流程入口。外部系统由所属业务模块的网关鉴权后调用。
 */
@Service
@RequiredArgsConstructor
public class WorkflowBusinessService {

    static final String INVALID_REQUEST = "error.todo.request";

    private final WorkflowLifecycleService lifecycle;
    private final WorkflowBusinessTemplates templates;
    private final WorkflowBusinessInstances instances;
    private final WorkflowRuntimeService runtime;
    private final WorkflowBusinessRegistry modules;
    private final Validator validator;

    /**
     * 可订阅的流程事件类型：完成、取消、驳回、收回、待分派。
     */
    public enum EventType {COMPLETED, CANCELLED, RETURNED, RECALLED, WAITING_ASSIGNMENT}

    /**
     * 业务发起请求。requestKey 幂等，revision 缺省取最新已发布版本，
     * fields 仅允许模块声明的输入字段。
     */
    public record Start(@NotBlank @Pattern(regexp = "[!-~]{1,128}") String requestKey,
                        @NotBlank @Size(max = 64) @Pattern(regexp = "[A-Za-z0-9][A-Za-z0-9_.:-]*") String templateCode,
                        @Positive Integer revision, @NotBlank @Size(max = 200) String title,
                        @Size(max = 100) Map<@NotBlank @Size(max = 64) String, JsonNode> fields,
                        @Size(max = 5) Map<@NotNull @Min(1) @Max(5) Integer, @NotNull @Positive Long> dimensions) {

    }

    /**
     * 业务取消请求，须携带实例当前版本与原因。
     */
    public record Cancel(@NotBlank @Pattern(regexp = "[!-~]{1,128}") String requestKey,
                         @NotNull @PositiveOrZero Long version, @NotBlank @Size(max = 500) String reason) {

    }

    /**
     * 业务侧流程摘要，含模板绑定与当前状态。
     */
    public record Summary(long flowInstanceId, long definitionId, String templateCode, int revision, String title,
                          RunStatus status, long version, LocalDateTime startedAt, LocalDateTime closedAt) {

    }

    /**
     * 投递给业务模块的事件载荷。eventId 为去重标识，
     * fields 按模块 outputFields 声明裁剪。
     */
    public record Event(String eventId, int payloadVersion, EventType eventType, Source source,
                        String flowInstanceId, String definitionId, String templateCode, int revision,
                        long instanceVersion, RunStatus status, LocalDateTime occurredAt, Integer actorUserId,
                        String fromNodeKey, String toNodeKey, Map<String, JsonNode> fields) {

    }

    /**
     * 业务模块发布的一个独立串行步骤。
     */
    public record TemplateStep(String key, String title, String roleCode, List<String> editableFields,
                               List<String> requiredFields) {
    }

    /**
     * 业务配置绑定的精确流程模板版本。
     */
    public record TemplateVersion(long id, String code, int revision) {
    }

    /**
     * 按实际轮次返回步骤进度。
     */
    public record Stage(String nodeKey, int stageNo, int attemptNo, String status, String roleName) {
    }

    /**
     * 当前用户可以提交的待办及其字段权限。
     */
    public record Task(long id, long todoId, String nodeKey, List<String> editableFields, List<String> requiredFields,
                       List<String> rejectTargets) {
    }

    /**
     * 供业务详情使用的审批事件，步骤名称来自绑定的流程模板，办理角色来自任务的执行轮次。
     */
    public record HistoryItem(String nodeKey, String targetNodeKey, String type, String actorName, String reason,
                              String opinion, LocalDateTime createdAt, String stepTitle, String roleName) {
    }

    /**
     * 发布时冻结的字段规则与候选项。
     */
    public record FieldSchema(String code, FieldModels.Config config, List<Option> options) {
    }

    /**
     * 由商品等来源工作页消费的流程进度、字段和动作信息。
     */
    public record Snapshot(Summary instance, Map<String, JsonNode> values, List<Stage> nodes, List<Task> tasks,
                           boolean canCancel, boolean canRecall, List<HistoryItem> history, List<FieldSchema> schemas) {
    }

    /**
     * 待办的来源引用，包含已处理任务，供业务入口安全重放提交。
     */
    public record TodoSource(Source source, long flowInstanceId) {
    }

    /**
     * 按待办主键定位当前用户可见的业务来源，不依赖实例仍暂停在该节点。
     */
    @Transactional(readOnly = true)
    public Optional<TodoSource> findOwnedTodo(long todoId, int actor) {
        return instances.findOwnedTodo(todoId, actor);
    }

    /**
     * 业务提交的字段补丁和来源模块自定义结构化变更。
     */
    public record Submission(@NotBlank @Pattern(regexp = "[!-~]{1,128}") String requestKey,
                             @NotNull @PositiveOrZero Long version, @NotNull @Positive Long todoId,
                             @Size(max = 500) String opinion,
                             @Size(max = 100) Map<@NotBlank @Size(max = 64) String, JsonNode> fields,
                             JsonNode recordChanges) {
    }

    /**
     * 在业务配置发布事务中生成专用的串行模板版本。
     *
     * @param code       已登记的业务专用模板编码
     * @param name       模板名称
     * @param fieldCodes 模板引用的字段编码
     * @param steps      按执行顺序排列的主办步骤
     * @return 已发布的精确版本引用
     */
    @Transactional(isolation = Isolation.READ_COMMITTED, rollbackFor = Exception.class)
    public TemplateVersion publishBusinessTemplate(String code, String name, List<String> fieldCodes, List<TemplateStep> steps) {
        return templates.publish(code, name, fieldCodes, steps);
    }

    /**
     * 解析来源配置绑定的流程模板 ID，确认该版本可用于发起。
     *
     * @param id   配置保存的流程模板主键
     * @param code 配置允许使用的专用模板编码
     * @return 精确的已发布版本
     */
    @Transactional(readOnly = true)
    public TemplateVersion publishedBusinessTemplate(long id, String code) {
        return templates.publishedVersion(id, code);
    }

    /**
     * 使用精确模板版本的冻结字段配置渲染尚未发起的业务表单。
     */
    @Transactional(readOnly = true)
    public List<FieldSchema> publishedBusinessSchemas(long id, String code) {
        return templates.publishedSchemas(id, code);
    }

    /**
     * 业务单与其绑定的实例。生命周期页展示首发全程时才需要历史节点。
     */
    public record ProgressRequest(Source source, long instanceId, boolean includePastStages) {
    }

    /**
     * 进度只含节点、最新事件类型和本人未处理的节点编码，提交权限仍由详情与写入口校验。
     */
    public record Progress(RunStatus status, List<Stage> nodes, String latestEvent, Set<String> assignedNodes) {
    }

    /**
     * 批量读取业务进度，按实例主键返回。任何引用无权读取或来源不符时拒绝整批。
     * 角色名称取节点轮次记录，适用于业务模块发布的单角色步骤。
     */
    @Transactional(readOnly = true)
    public Map<Long, Progress> progressForBusiness(List<ProgressRequest> requests, int actor) {
        return instances.progress(requests.stream().map(request -> new ProgressRequest(normalize(request.source()),
                request.instanceId(), request.includePastStages())).toList(), actor);
    }

    /**
     * 从业务详情读取关联流程。来源权限允许用户查阅该单据，待办权限另行判断。
     *
     * @param source 已授权的来源单据
     * @param id     来源单据引用的流程实例
     * @param actor  当前查看用户
     * @return 匹配实例的进度与当前用户可办理的任务
     */
    @Transactional(readOnly = true)
    public Snapshot readForBusiness(Source source, long id, int actor) {
        return instances.read(normalize(source), id, actor);
    }

    /**
     * 在同一事务提交来源业务的表单与明细，沿用流程待办权限及幂等规则。
     *
     * @param source  已授权的来源单据
     * @param id      来源单据引用的流程实例
     * @param actor   当前办理人
     * @param request 任务版本、字段补丁与结构化明细
     * @return 最新流程进度
     */
    @Transactional(rollbackFor = Exception.class)
    public Snapshot submitForBusiness(Source source, long id, int actor, Submission request) {
        validate(request);
        var reference = normalize(source);
        runtime.submitFromBusiness(reference, id, actor,
                new Action(request.requestKey(), request.version(), request.todoId(), null, null, request.opinion(), request.fields()),
                request.recordChanges());
        return instances.read(reference, id, actor);
    }

    /**
     * 发起已登记业务单的流程，可加入调用方写事务。
     * 同键重试返回原实例及其当前状态，保留首次绑定的模板版本。
     *
     * @param source 业务来源三元组及可选发起人
     * @param input  模板、请求键、标题与初始字段
     * @return 实例摘要
     * @throws me.lendev.flow.common.exception.BadRequestException 来源未登记、无权发起或字段不合法
     * @throws TodoConflictException                               请求键重复但内容不一致
     */
    public Summary startFromBusiness(Source source, Start input) {
        validate(input);
        var reference = normalize(source);
        var module = modules.require(reference.module());
        var request = new Start(input.requestKey(), input.templateCode(), input.revision(), input.title().strip(),
                sorted(input.fields()), sorted(input.dimensions()));
        try (var ignored = AuditSystemContext.open("业务模块 " + reference.module())) {
            return AuditParticipants.active() ? lifecycle.startInAggregate(module, reference, request)
                    : lifecycle.startFromBusiness(module, reference, request);
        }
    }

    /**
     * 读取最新已发布模板的字段选项。业务表单可据此限制流程能接收的枚举值。
     * 返回空表示模板尚未发布，非枚举字段的选项为空列表。
     */
    @Transactional(readOnly = true)
    public Optional<Map<String, List<String>>> publishedOptions(String templateCode) {
        return templates.publishedOptions(templateCode);
    }

    /**
     * 使用模块的业务读权限按三元组分页查询关联实例。
     *
     * @throws TodoNotFoundException 当前用户无权读取该业务单
     */
    public Page<Summary> findBySource(Source source, int viewer, int pageNo, int pageSize) {
        var reference = normalize(source);
        if (viewer < 1 || pageNo < 1 || pageSize < 1 || pageSize > 100) {
            throw localized(INVALID_REQUEST);
        }
        return instances.findBySource(reference, viewer, pageNo, pageSize);
    }

    /**
     * 业务单授权后取消匹配的流程，和当前待办及结果事件一并提交。
     * 请求键幂等，重复取消重放当前状态。
     *
     * @throws TodoNotFoundException 实例不存在、来源不匹配或无权取消
     * @throws TodoConflictException 版本不匹配或流程已结束
     */
    public Summary cancelFromBusiness(Source source, long flowInstanceId, int actor, Cancel input) {
        validate(input);
        var reference = normalize(source);
        if (actor < 1 || flowInstanceId < 1 || !modules.require(reference.module()).mayCancel(reference, actor)) {
            throw new TodoNotFoundException();
        }
        try (var ignored = AuditSystemContext.open("业务模块 " + reference.module())) {
            var request = new Cancel(input.requestKey(), input.version(), input.reason().strip());
            return AuditParticipants.active() ? lifecycle.cancelInAggregate(reference, flowInstanceId, actor, request)
                    : lifecycle.cancelFromBusiness(reference, flowInstanceId, actor, request);
        }
    }

    private static Source normalize(Source source) {
        if (source == null || source.module() == null || !source.module().matches("[a-z][a-z0-9._-]{0,63}")
                || source.module().equals("workflow") || invalid(source.type(), 64) || invalid(source.id(), 128)
                || source.ownerId() != null && source.ownerId() < 1) {
            throw localized("error.todo.source");
        }
        return new Source(source.module(), source.type().strip(), source.id().strip(), source.ownerId());
    }

    private static boolean invalid(String value, int length) {
        return value == null || value.isBlank() || value.strip().length() > length || value.codePoints().anyMatch(Character::isISOControl);
    }

    private void validate(Object request) {
        if (request == null || !validator.validate(request).isEmpty()) {
            throw localized(INVALID_REQUEST);
        }
    }

    private static <K extends Comparable<K>, V> Map<K, V> sorted(Map<K, V> entries) {
        return entries == null ? Map.of() : new TreeMap<>(entries);
    }

    /**
     * 判断业务来源三元组（模块、类型、ID）是否一致，忽略发起人。
     */
    static boolean sameSource(Source left, Source right) {
        return right != null && left.module().equals(right.module()) && left.type().equals(right.type())
                && Objects.equals(left.id(), right.id());
    }
}
