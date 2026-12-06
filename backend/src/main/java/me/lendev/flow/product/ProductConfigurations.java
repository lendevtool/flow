package me.lendev.flow.product;

import static me.lendev.flow.product.ProductModels.*;
import static me.lendev.flow.product.ProductRules.REPRICE;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import me.lendev.flow.audit.AuditOperation;
import me.lendev.flow.audit.AuditParticipants;
import me.lendev.flow.audit.Audited;
import me.lendev.flow.common.exception.BadRequestException;
import me.lendev.flow.common.response.Page;
import me.lendev.flow.product.entity.ProductDefinitionRow;
import me.lendev.flow.workbench.flow.WorkflowBusinessService;
import me.lendev.flow.workbench.flow.WorkflowBusinessService.TemplateStep;
import me.lendev.flow.workbench.todo.TodoConflictException;
import me.lendev.flow.workbench.todo.TodoNotFoundException;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

/**
 * 固定配置修订及其发布的串行流程模板。
 *
 * <p>配置修订按草稿、发布、停用流转：草稿可整体覆盖保存，发布时校验节点层级、步骤权限和运维约束，
 * 并为首发及每个启用的运维节点写入流程模板；已发布修订供商品绑定，停用后不再用于新商品。
 * 写入均先锁定配置行并校验数据版本，版本或状态不符时抛出冲突异常。
 */
@Service
@RequiredArgsConstructor
@Slf4j
class ProductConfigurations {

    /**
     * 商品生命周期配置的默认编码。
     */
    static final String DEFAULT_CODE = "PRODUCT_LIFECYCLE";
    /**
     * 首发流程模板编码。
     */
    static final String LAUNCH_TEMPLATE = "PRODUCT_LAUNCH";
    /**
     * 调价流程模板编码。
     */
    static final String PRICE_TEMPLATE = "PRODUCT_REPRICE";
    /**
     * 下架流程模板编码。
     */
    static final String DELIST_TEMPLATE = "PRODUCT_DELIST";

    /**
     * 配置状态：草稿，可覆盖保存。
     */
    private static final String DRAFT = "DRAFT";
    /**
     * 配置状态：已发布，可绑定商品。
     */
    private static final String PUBLISHED = "PUBLISHED";
    private static final TypeReference<List<Node>> NODE_TYPE = new TypeReference<>() {
    };
    private static final TypeReference<List<Operation>> OPERATION_TYPE = new TypeReference<>() {
    };

    private final ProductRepository repository;
    private final ObjectMapper json;
    private final WorkflowBusinessService workflows;
    private final ProductConfigurationAudit audit;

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
     * 创建配置草稿，修订号在同一编码下递增。
     *
     * @param request 配置内容
     * @param actor   创建人用户 ID
     * @return 新建的配置草稿
     * @throws TodoConflictException 同编码同修订号已存在
     */
    @Audited(AuditOperation.PRODUCT_CONFIG_CREATE)
    @Transactional(rollbackFor = Exception.class)
    public Config create(ConfigWrite request, int actor) {
        var latest = repository.latestDefinition(request.code(), false, true);
        var now = LocalDateTime.now();
        var row = new ProductDefinitionRow();
        row.setCode(request.code());
        row.setName(request.name().strip());
        row.setRevision(latest == null ? 1 : latest.getRevision() + 1);
        row.setStatus(DRAFT);
        row.setVersion(0L);
        row.setCreatedBy(actor);
        row.setCreatedAt(now);
        row.setUpdatedAt(now);
        snapshot(row, request.nodes(), unbound(request.operations()));
        try {
            repository.insert(row);
        } catch (DuplicateKeyException e) {
            log.info("商品业务节点配置修订创建冲突，requestId={} code={} actor={}",
                    AuditParticipants.currentRequestId(), request.code(), actor);
            throw conflict("error.todo.version-conflict");
        }
        log.info("商品业务节点配置修订已创建，requestId={} definitionId={} code={} revision={} actor={}",
                AuditParticipants.currentRequestId(), row.getId(), row.getCode(), row.getRevision(), actor);
        return resolve(row);
    }

    /**
     * 覆盖保存配置草稿。
     *
     * @param id      配置修订 ID
     * @param request 完整的新配置内容，编码须与创建时一致
     * @return 保存后的配置草稿
     * @throws TodoNotFoundException 配置修订不存在
     * @throws TodoConflictException 状态不是草稿或数据版本不符
     * @throws BadRequestException   配置编码被修改
     */
    @Audited(AuditOperation.PRODUCT_CONFIG_UPDATE)
    @Transactional(rollbackFor = Exception.class)
    public Config update(long id, ConfigWrite request) {
        var row = require(repository.definition(id, true));
        expect(row, request.version(), DRAFT);
        if (!row.getCode().equals(request.code())) throw bad("配置编码在创建后固定");
        row.setName(request.name().strip());
        snapshot(row, request.nodes(), unbound(request.operations()));
        touch(row);
        repository.update(row);
        log.info("商品业务节点配置修订已更新，requestId={} definitionId={} code={} revision={} version={}",
                AuditParticipants.currentRequestId(), row.getId(), row.getCode(), row.getRevision(), row.getVersion());
        return resolve(row);
    }

    /**
     * 发布与各模板写入同事务。
     *
     * <p>校验通过后为首发和每个启用的运维节点发布流程模板，并把模板 ID 与修订号写回配置；
     * 任一步骤失败时模板与配置一并回滚。
     *
     * @param id      配置修订 ID
     * @param version 期望的数据版本
     * @return 发布后的配置
     * @throws TodoNotFoundException 配置修订不存在
     * @throws TodoConflictException 状态不是草稿或数据版本不符
     * @throws BadRequestException   配置未通过发布校验
     */
    @Transactional(isolation = Isolation.READ_COMMITTED, rollbackFor = Exception.class)
    public Config publish(long id, long version) {
        var row = require(repository.definition(id, true));
        expect(row, version, DRAFT);
        var config = resolve(row);
        try {
            validate(config);
        } catch (BadRequestException e) {
            log.info("商品业务节点配置发布校验未通过，requestId={} definitionId={} code={} revision={} reason={}",
                    AuditParticipants.currentRequestId(), row.getId(), row.getCode(), row.getRevision(), e.getMessage());
            throw e;
        }
        var launch = workflows.publishBusinessTemplate(LAUNCH_TEMPLATE, config.name(), codes(launchSteps(config)),
                templateSteps(launchSteps(config)));
        List<Operation> bound = new ArrayList<>();
        for (var op : config.operations()) {
            if (!op.enabled()) {
                bound.add(op);
                continue;
            }
            var template = workflows.publishBusinessTemplate(templateCode(op.kind()), op.title(), codes(op.steps()),
                    templateSteps(op.steps()));
            bound.add(op.withTemplate(template.id(), template.revision()));
        }
        row.setLaunchDefinitionId(launch.id());
        row.setStatus(PUBLISHED);
        row.setPublishedAt(LocalDateTime.now());
        snapshot(row, config.nodes(), bound);
        touch(row);
        repository.update(row);
        log.info("商品业务节点配置已发布，requestId={} definitionId={} code={} revision={} launchTemplateId={} enabledOperations={}",
                AuditParticipants.currentRequestId(), row.getId(), row.getCode(), row.getRevision(), launch.id(),
                bound.stream().filter(Operation::enabled).count());
        // 两层审计的顺序须分开，流程模板审计在配置审计开始前已经完成。
        return audit.published(config, resolve(row));
    }

    /**
     * 停用已发布的配置修订；已绑定该修订的商品仍按原配置办理。
     *
     * @param id      配置修订 ID
     * @param version 期望的数据版本
     * @return 停用后的配置
     * @throws TodoNotFoundException 配置修订不存在
     * @throws TodoConflictException 状态不是已发布或数据版本不符
     */
    @Audited(AuditOperation.PRODUCT_CONFIG_RETIRE)
    @Transactional(rollbackFor = Exception.class)
    public Config retire(long id, long version) {
        var row = require(repository.definition(id, true));
        expect(row, version, PUBLISHED);
        row.setStatus("RETIRED");
        touch(row);
        repository.update(row);
        log.info("商品业务节点配置已停用，requestId={} definitionId={} code={} revision={}",
                AuditParticipants.currentRequestId(), row.getId(), row.getCode(), row.getRevision());
        return resolve(row);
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
     * 按编码查找运维节点。
     *
     * @param config 配置详情，可为 {@code null}
     * @param key    运维节点编码
     * @return 运维节点；配置为空或编码不存在时返回 {@code null}
     */
    static Operation operation(Config config, String key) {
        if (config == null) return null;
        return config.operations().stream().filter(node -> node.key().equals(key)).findFirst().orElse(null);
    }

    /**
     * 展平首发节点下的全部步骤。
     *
     * @param config 配置详情
     * @return 首发步骤列表，保持节点和步骤顺序
     */
    static List<Step> launchSteps(Config config) {
        return config.nodes().stream().flatMap(node -> node.steps().stream()).toList();
    }

    /**
     * 按运维类型返回流程模板编码。
     *
     * @param kind 运维类型
     * @return 调价返回 {@link #PRICE_TEMPLATE}，其余返回 {@link #DELIST_TEMPLATE}
     */
    static String templateCode(String kind) {
        return REPRICE.equals(kind) ? PRICE_TEMPLATE : DELIST_TEMPLATE;
    }

    /**
     * 按父子层级和同级顺序排列节点。
     *
     * <p>草稿允许保存无效层级，无效节点保留在末尾，由发布校验给出确切错误。
     *
     * @param nodes 节点列表
     * @return 排序后的不可变列表
     */
    static List<Node> orderedNodes(List<Node> nodes) {
        List<Node> sorted = new ArrayList<>();
        nodes.stream().filter(node -> node.parentKey() == null).sorted(Comparator.comparingInt(Node::order))
                .forEach(root -> {
                    sorted.add(root);
                    nodes.stream().filter(node -> root.key().equals(node.parentKey())).sorted(Comparator.comparingInt(Node::order))
                            .forEach(sorted::add);
                });
        // 草稿的无效层级在发布时验证，保留输入以提供确切错误。
        nodes.stream().filter(node -> !sorted.contains(node)).forEach(sorted::add);
        return List.copyOf(sorted);
    }

    /**
     * 发布前的整体校验：节点层级、同级顺序、步骤权限和运维约束。
     *
     * @param config 配置详情
     * @throws BadRequestException 任一约束不满足
     */
    private static void validate(Config config) {
        var keys = new HashSet<>(Set.of("operation_group"));
        var roots = config.nodes().stream().filter(node -> node.parentKey() == null).map(Node::key).toList();
        if (roots.isEmpty()) throw bad("至少需要一个首发节点");
        contiguous(config.nodes().stream().filter(node -> node.parentKey() == null).map(Node::order).toList());
        roots.forEach(root -> contiguous(config.nodes().stream().filter(node -> root.equals(node.parentKey())).map(Node::order).toList()));
        contiguous(config.operations().stream().map(Operation::order).toList());
        validateLaunch(config, roots, keys);
        config.operations().forEach(operation -> validateOperation(operation, keys));
    }

    /**
     * 校验首发节点：编码唯一、层级最多两级、步骤编码唯一且总数不超过 100。
     *
     * @param config 配置详情
     * @param roots  顶级节点编码列表
     * @param keys   已占用的编码集合，校验过程中追加节点编码
     * @throws BadRequestException 任一约束不满足
     */
    private static void validateLaunch(Config config, List<String> roots, Set<String> keys) {
        var editableFields = new HashSet<String>();
        for (var node : config.nodes()) {
            if (!keys.add(node.key()) || node.parentKey() != null && !roots.contains(node.parentKey())) {
                throw bad("业务节点编码须唯一且层级最多两级");
            }
            validateLaunchNode(config.nodes(), node, editableFields);
        }
        var steps = launchSteps(config);
        if (steps.size() > 100 || new HashSet<>(steps.stream().map(Step::key).toList()).size() != steps.size()) {
            throw bad("首发步骤编码须唯一且总数不超过 100");
        }
    }

    /**
     * 校验单个首发节点：分组节点不配置步骤，办理节点至少两步，且同一字段只允许在一个节点中编辑。
     *
     * @param nodes          全部节点，用于判断当前节点是否为分组
     * @param node           待校验节点
     * @param editableFields 已占用的可编辑字段集合，校验过程中追加
     * @throws BadRequestException 任一约束不满足
     */
    private static void validateLaunchNode(List<Node> nodes, Node node, Set<String> editableFields) {
        boolean group = nodes.stream().anyMatch(other -> node.key().equals(other.parentKey()));
        if (group ? !node.steps().isEmpty() : node.steps().size() < 2) {
            throw bad("分组节点仅汇总，办理节点须配置填报及审批");
        }
        checkSteps(node.steps());
        for (var code : node.steps().stream().flatMap(step -> step.editableFields().stream()).distinct().toList()) {
            if (!editableFields.add(code)) throw bad("首发字段只允许在一个业务节点中编辑: " + code);
        }
    }

    /**
     * 校验运维节点：编码唯一、至少两步、发起后固定的字段不可编辑，且填报步骤显示必填项。
     *
     * @param operation 待校验的运维节点
     * @param keys      已占用的编码集合，校验过程中追加节点编码
     * @throws BadRequestException 任一约束不满足
     */
    private static void validateOperation(Operation operation, Set<String> keys) {
        if (!keys.add(operation.key()) || operation.steps().size() < 2) throw bad("运维节点编码须唯一且必须配置审批");
        checkSteps(operation.steps());
        var required = REPRICE.equals(operation.kind()) ? Set.of("pcl_next_price", "pcl_reason") : Set.of("pcl_reason");
        var fixed = Set.of("pcl_price_type", "pcl_currency", "pcl_sku_code");
        if (operation.steps().stream().flatMap(step -> step.editableFields().stream()).anyMatch(fixed::contains)) {
            throw bad("运维申请的 SKU、价格类型和币种在发起后固定");
        }
        if (!operation.steps().getFirst().visibleFields().containsAll(required))
            throw bad("运维填报步骤须显示申请必填项目");
    }

    /**
     * 校验同级顺序从 1 开始连续且无重复。
     *
     * @param order 顺序值列表
     * @throws BadRequestException 顺序不连续或有重复
     */
    private static void contiguous(List<Integer> order) {
        var sorted = order.stream().sorted().toList();
        for (int index = 0; index < sorted.size(); index++) {
            if (sorted.get(index) != index + 1) throw bad("同级节点顺序须从 1 开始连续且无重复");
        }
    }

    /**
     * 校验步骤编码唯一，且字段权限满足可见、可编辑、必填的包含关系。
     *
     * @param steps 步骤列表
     * @throws BadRequestException 编码重复或权限关系不满足
     */
    private static void checkSteps(List<Step> steps) {
        var keys = new HashSet<String>();
        for (var step : steps) {
            if (!keys.add(step.key()) || !step.visibleFields().containsAll(step.editableFields())
                    || !step.editableFields().containsAll(step.requiredFields())) {
                throw bad("步骤编码重复，或字段权限未满足可见、可编辑及必填关系");
            }
        }
    }

    /**
     * 汇总步骤可见字段编码，去重后作为流程模板的字段范围。
     *
     * @param steps 步骤列表
     * @return 字段编码列表
     */
    static List<String> codes(List<Step> steps) {
        return steps.stream().flatMap(step -> step.visibleFields().stream()).distinct().toList();
    }

    /**
     * 将步骤配置转换为流程模板步骤。
     *
     * @param steps 步骤列表
     * @return 模板步骤列表
     */
    private static List<TemplateStep> templateSteps(List<Step> steps) {
        return steps.stream().map(step -> new TemplateStep(step.key(), step.title(), step.roleCode(),
                step.editableFields(), step.requiredFields())).toList();
    }

    /**
     * 将节点和运维配置写入配置行的 JSON 快照字段。
     *
     * @param row        配置修订行
     * @param nodes      首发节点列表
     * @param operations 运维节点列表
     */
    private void snapshot(ProductDefinitionRow row, List<Node> nodes, List<Operation> operations) {
        row.setNodeTreeJson(json.writeValueAsString(nodes));
        row.setOperationsJson(json.writeValueAsString(operations));
    }

    /**
     * 去除运维节点上的流程模板绑定，草稿保存时使用。
     *
     * @param operations 运维节点列表
     * @return 模板 ID 和修订号均为 {@code null} 的节点列表
     */
    private static List<Operation> unbound(List<Operation> operations) {
        return operations.stream().map(item -> new Operation(item.key(), item.order(), item.title(), item.kind(), item.enabled(),
                item.steps(), null, null)).toList();
    }

    /**
     * 递增数据版本并刷新更新时间。
     *
     * @param row 配置修订行
     */
    private static void touch(ProductDefinitionRow row) {
        row.setVersion(row.getVersion() + 1);
        row.setUpdatedAt(LocalDateTime.now());
    }

    /**
     * 校验配置行的状态和数据版本。
     *
     * @param row     配置修订行
     * @param version 期望的数据版本
     * @param state   期望的状态
     * @throws TodoConflictException 状态或版本不符
     */
    private static void expect(ProductDefinitionRow row, Long version, String state) {
        if (!state.equals(row.getStatus()) || !row.getVersion().equals(version))
            throw conflict("error.todo.version-conflict");
    }

    /**
     * 校验配置行存在。
     *
     * @param row 配置修订行
     * @return 入参本身
     * @throws TodoNotFoundException 入参为 {@code null}
     */
    static ProductDefinitionRow require(ProductDefinitionRow row) {
        if (row == null) throw new TodoNotFoundException();
        return row;
    }

    /**
     * 以原分页的总数和新的数据列表构造分页结果。
     *
     * @param source 原分页数据，仅使用总数
     * @param items  转换后的数据列表
     * @param <T>    转换后的数据类型
     * @return 分页结果
     */
    static <T> Page<T> mapped(Page<?> source, List<T> items) {
        var page = new Page<T>();
        page.setTotal(source.getTotal());
        page.setPageData(items);
        return page;
    }

    /**
     * 构造参数或业务规则错误。
     *
     * @param message 错误提示
     * @return 错误异常
     */
    static BadRequestException bad(String message) {
        return new BadRequestException(message);
    }

    /**
     * 构造状态或版本冲突错误。
     *
     * @param message 错误码或提示
     * @return 冲突异常
     */
    static TodoConflictException conflict(String message) {
        return new TodoConflictException(message);
    }
}
