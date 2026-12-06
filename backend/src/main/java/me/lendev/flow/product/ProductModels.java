package me.lendev.flow.product;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import me.lendev.flow.workbench.flow.WorkflowBusinessService.HistoryItem;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.annotation.JsonSerialize;
import tools.jackson.databind.ser.std.ToStringSerializer;

/**
 * 商品中心的请求与响应数据传输对象。
 *
 * <p>{@link #KEY} 用于节点、步骤和字段编码，{@link #REQUEST} 用于客户端幂等请求键；
 * 两者的校验由 Bean Validation 在进入 Service 之前完成。
 */
final class ProductModels {

    /**
     * 节点、步骤及字段编码的格式：小写字母开头，仅含小写字母、数字和下划线，最长 64 位。
     */
    static final String KEY = "[a-z][a-z0-9_]{0,63}";
    /**
     * 幂等请求键的格式：1-128 个可见 ASCII 字符。
     */
    static final String REQUEST = "[!-~]{1,128}";

    private ProductModels() {
    }

    /**
     * 创建商品的请求。
     *
     * @param requestKey 客户端生成的幂等请求键；同一创建人重复提交相同键时返回首次创建的商品
     * @param name       商品名称，必填，最多 200 字符
     * @param category   商品分类编码，可空，最多 100 字符
     * @param brand      品牌，可空，最多 100 字符
     * @param unit       计量单位，可空，最多 32 字符
     */
    record Create(@NotBlank @Pattern(regexp = REQUEST) String requestKey,
                  @NotBlank @Size(max = 200) String name, @Size(max = 100) String category,
                  @Size(max = 100) String brand, @Size(max = 32) String unit) {
    }

    /**
     * 商品摘要，用于列表和生命周期页头部。
     *
     * @param id        商品 ID
     * @param code      商品编码，创建时生成，全局唯一
     * @param name      商品名称
     * @param category  商品分类编码，未填写时为 {@code null}
     * @param brand     品牌，未填写时为 {@code null}
     * @param unit      计量单位，未填写时为 {@code null}
     * @param status    商品状态，取值见 {@link ProductRules}
     * @param updatedAt 最近更新时间
     * @param progress  当前办理进度文案，无法判定时为 {@code null}
     */
    record Summary(String id, String code, String name, String category, String brand, String unit,
                   String status, LocalDateTime updatedAt, String progress) {
    }

    /**
     * 首发业务节点配置，层级最多两级。
     *
     * @param key       节点编码，在同一配置内唯一
     * @param parentKey 父节点编码，顶级节点为 {@code null}
     * @param order     同级排序序号，须从 1 开始连续且不重复
     * @param title     节点标题，最多 100 字符
     * @param steps     节点下的办理步骤；分组节点为空列表，办理节点至少包含填报和审批两步
     */
    record Node(@NotBlank @Pattern(regexp = KEY) String key, @Pattern(regexp = KEY) String parentKey,
                @Positive int order, @NotBlank @Size(max = 100) String title,
                @Size(max = 100) List<@NotNull @Valid Step> steps) {
        Node {
            steps = steps == null ? List.of() : List.copyOf(steps);
        }
    }

    /**
     * 流程步骤及其字段权限配置。
     *
     * @param key            步骤编码，在同一配置内唯一
     * @param title          步骤标题，最多 100 字符
     * @param roleCode       办理该步骤的角色编码
     * @param visibleFields  该步骤可见的字段编码
     * @param editableFields 该步骤可编辑的字段编码，须为可见字段的子集
     * @param requiredFields 该步骤提交时必填的字段编码，须为可编辑字段的子集
     */
    record Step(@NotBlank @Pattern(regexp = KEY) String key, @NotBlank @Size(max = 100) String title,
                @NotBlank @Size(max = 64) String roleCode,
                @Size(max = 100) List<@Pattern(regexp = KEY) String> visibleFields,
                @Size(max = 100) List<@Pattern(regexp = KEY) String> editableFields,
                @Size(max = 100) List<@Pattern(regexp = KEY) String> requiredFields) {
        Step {
            visibleFields = visibleFields == null ? List.of() : List.copyOf(visibleFields);
            editableFields = editableFields == null ? List.of() : List.copyOf(editableFields);
            requiredFields = requiredFields == null ? List.of() : List.copyOf(requiredFields);
        }
    }

    /**
     * 运维节点（调价或下架）配置。
     *
     * @param key              运维节点编码，在同一配置内唯一
     * @param order            排序序号，须从 1 开始连续且不重复
     * @param title            节点标题，最多 100 字符
     * @param kind             运维类型，{@code REPRICE} 为调价，{@code DELIST} 为下架
     * @param enabled          是否启用；未启用的节点不可发起申请
     * @param steps            办理步骤，至少包含填报和审批两步
     * @param templateId       发布后绑定的流程模板 ID，草稿状态为 {@code null}；序列化为字符串以避免前端精度丢失
     * @param templateRevision 绑定的流程模板修订号，草稿状态为 {@code null}
     */
    record Operation(@NotBlank @Pattern(regexp = KEY) String key, @Positive int order,
                     @NotBlank @Size(max = 100) String title, @NotBlank @Pattern(regexp = "REPRICE|DELIST") String kind,
                     boolean enabled, @NotNull @Size(min = 2, max = 100) List<@NotNull @Valid Step> steps,
                     @JsonSerialize(using = ToStringSerializer.class) Long templateId, Integer templateRevision) {
        Operation {
            steps = steps == null ? List.of() : List.copyOf(steps);
        }

        /**
         * 复制当前节点并绑定已发布的流程模板。
         *
         * @param id       流程模板 ID
         * @param revision 流程模板修订号
         * @return 绑定模板信息后的新节点，其余配置保持不变
         */
        Operation withTemplate(long id, int revision) {
            return new Operation(key, order, title, kind, enabled, steps, id, revision);
        }
    }

    /**
     * 创建或更新配置修订的请求。
     *
     * @param code       配置编码；更新时必须与创建时一致
     * @param name       配置名称，最多 100 字符
     * @param version    期望的数据版本，用于乐观锁校验；创建时可为空
     * @param nodes      首发业务节点列表，至少一个
     * @param operations 运维节点列表，可为空列表
     */
    record ConfigWrite(@NotBlank @Pattern(regexp = "[A-Za-z]\\w{0,63}") String code,
                       @NotBlank @Size(max = 100) String name, @PositiveOrZero Long version,
                       @NotNull @Size(min = 1, max = 100) List<@NotNull @Valid Node> nodes,
                       @NotNull @Size(max = 50) List<@NotNull @Valid Operation> operations) {
    }

    /**
     * 配置修订详情。
     *
     * @param id         配置修订 ID
     * @param code       配置编码
     * @param revision   修订号，同一编码下递增
     * @param name       配置名称
     * @param status     配置状态：{@code DRAFT} 草稿、{@code PUBLISHED} 已发布、{@code RETIRED} 已停用
     * @param version    数据版本，每次写入递增
     * @param nodes      首发业务节点，按层级和顺序排列
     * @param operations 运维节点，按顺序排列
     */
    record Config(String id, String code, int revision, String name, String status, long version,
                  List<Node> nodes, List<Operation> operations) {
    }

    /**
     * 仅含数据版本的请求体，用于发布和停用时的乐观锁校验。
     *
     * @param version 期望的数据版本
     */
    record Version(@NotNull @PositiveOrZero Long version) {
    }

    /**
     * 生命周期页的节点视图。
     *
     * @param key              节点编码
     * @param parentKey        父节点编码，顶级节点为 {@code null}
     * @param title            节点标题
     * @param status           节点状态：{@code NOT_STARTED}、{@code ACTIVE}、{@code DONE}、
     *                         {@code WAITING_ASSIGNMENT}、{@code PENDING_EFFECT}、{@code AVAILABLE}、{@code CANCELLED}
     * @param kind             节点种类：{@code LAUNCH} 首发、{@code GROUP} 分组、{@code REPRICE} 调价、{@code DELIST} 下架
     * @param operationKind    运维类型，非运维节点为 {@code null}
     * @param currentRoleNames 当前办理中的角色名称，无在办任务时为空列表
     */
    record NodeView(String key, String parentKey, String title, String status, String kind, String operationKind,
                    List<String> currentRoleNames) {
    }

    /**
     * 生命周期页的步骤视图。
     *
     * @param key      步骤编码
     * @param title    步骤标题
     * @param roleCode 办理角色编码
     * @param status   步骤状态
     * @param roleName 实际办理的角色名称，未开始时为 {@code null}
     */
    record StepView(String key, String title, String roleCode, String status, String roleName) {
    }

    /**
     * 编码与名称的通用选项。
     *
     * @param code 编码
     * @param name 显示名称
     */
    record Option(String code, String name) {
    }

    /**
     * 页面字段及其当前取值和权限。
     *
     * @param code     字段编码
     * @param label    字段显示名称
     * @param value    当前取值，未填写时为 {@code null}
     * @param editable 当前用户是否可编辑
     * @param required 当前步骤是否必填
     * @param type     字段数据类型
     * @param options  可选项，非枚举字段为空列表
     */
    record Field(String code, String label, JsonNode value, boolean editable, boolean required, String type,
                 List<Option> options) {
    }

    /**
     * 当前用户可办理的待办任务。
     *
     * @param id            流程任务 ID
     * @param todoId        待办 ID
     * @param version       提交时需携带的流程实例版本
     * @param rejectTargets 允许驳回到的步骤编码
     */
    record Task(String id, String todoId, long version, List<String> rejectTargets) {
    }

    /**
     * 商品规格及其当前生效价格。
     *
     * @param id                  SKU ID
     * @param code                SKU 编码
     * @param specification       规格描述
     * @param unit                规格计量单位，可为 {@code null}
     * @param status              SKU 状态，{@code ACTIVE} 为有效
     * @param availableForReprice 是否可作为调价对象；存在互斥在途申请或商品不可运维时为 {@code false}
     * @param prices              当前生效价格列表
     */
    record Sku(String id, String code, String specification, String unit, String status, boolean availableForReprice,
               List<Price> prices) {
    }

    /**
     * SKU 的一条生效价格。
     *
     * @param priceType 价格类型
     * @param currency  三位大写币种编码
     * @param amount    金额，十进制字符串
     * @param validFrom 生效开始时间
     * @param validTo   生效结束时间；当前生效价格为 {@code null}
     */
    record Price(String priceType, String currency, String amount, LocalDateTime validFrom, LocalDateTime validTo) {
    }

    /**
     * 运维申请视图。
     *
     * @param id              申请 ID
     * @param nodeKey         运维节点编码
     * @param title           节点标题
     * @param status          申请展示状态：等待审批、已退回、待生效、已生效或已取消
     * @param reason          申请原因
     * @param skuId           关联 SKU ID，下架申请为 {@code null}
     * @param startedAt       申请发起时间
     * @param currentRoleName 当前办理角色名称，无在办任务时为 {@code null}
     */
    record OperationView(String id, String nodeKey, String title, String status, String reason, String skuId,
                         LocalDateTime startedAt, String currentRoleName) {
    }

    /**
     * 商品生命周期工作页的完整视图。
     *
     * @param product           商品摘要
     * @param nodes             首发与运维节点视图
     * @param selectedNodeKey   当前选中的节点编码
     * @param steps             选中节点的步骤视图
     * @param fields            选中节点可见字段及取值
     * @param task              当前用户可办理的待办，无则 {@code null}
     * @param flowInstanceId    流程实例 ID，未启动时为 {@code null}
     * @param flowVersion       流程实例版本，未启动时为 {@code null}
     * @param history           选中节点相关的审批历史
     * @param operations        商品的运维申请列表
     * @param canStartOperation 是否可发起当前运维节点
     * @param canCancel         是否可取消当前流程
     * @param canRecall         是否可撤回当前步骤
     * @param operationKind     当前运维节点类型，非运维节点为 {@code null}
     * @param blockReason       不可发起运维的原因，可发起时为 {@code null}
     * @param records           结构化商品资料（包装、SKU、价格），仅首发节点返回
     * @param recordPermissions 当前步骤可编辑的资料分组
     */
    record Lifecycle(Summary product, List<NodeView> nodes, String selectedNodeKey, List<StepView> steps,
                     List<Field> fields, Task task, String flowInstanceId, Long flowVersion, List<HistoryItem> history,
                     List<OperationView> operations, boolean canStartOperation, boolean canCancel, boolean canRecall,
                     String operationKind, String blockReason, JsonNode records, List<String> recordPermissions) {
    }

    /**
     * 提交或审批当前待办的请求。
     *
     * @param requestKey    客户端生成的幂等请求键
     * @param version       流程实例版本，须与页面返回值一致
     * @param todoId        待办 ID
     * @param opinion       办理意见，可空，最多 1000 字符
     * @param fields        本次提交的字段值，未提交字段省略；上限 100 个
     * @param recordChanges 本次提交的结构化资料变更，仅首发填报步骤可传
     */
    record Submit(@NotBlank @Pattern(regexp = REQUEST) String requestKey, @NotNull @PositiveOrZero Long version,
                  @NotBlank @Pattern(regexp = "[1-9]\\d{0,18}") String todoId,
                  @Size(max = 1000) String opinion, @Size(max = 100) Map<String, JsonNode> fields,
                  JsonNode recordChanges) {
    }

    /**
     * 发起运维申请的请求。
     *
     * @param requestKey 客户端生成的幂等请求键
     * @param actionCode 运维节点编码
     * @param skuId      调价目标 SKU ID；下架申请不传
     * @param reason     申请原因，必填，最多 500 字符
     * @param fields     发起表单字段，仅允许首个步骤的可编辑字段及固定字段
     * @param confirmed  下架申请须显式传 {@code true} 以确认下架后不可恢复；调价申请可为空
     */
    record StartOperation(@NotBlank @Pattern(regexp = REQUEST) String requestKey,
                          @NotBlank @Pattern(regexp = KEY) String actionCode,
                          @Pattern(regexp = "[1-9]\\d{0,18}") String skuId, @NotBlank @Size(max = 500) String reason,
                          @Size(max = 100) Map<String, JsonNode> fields, Boolean confirmed) {
    }
}
