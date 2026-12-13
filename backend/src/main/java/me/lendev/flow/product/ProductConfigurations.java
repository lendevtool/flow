package me.lendev.flow.product;

import static me.lendev.flow.product.ProductModels.*;
import static me.lendev.flow.product.ProductRules.REPRICE;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import me.lendev.flow.audit.AuditOperation;
import me.lendev.flow.audit.AuditParticipants;
import me.lendev.flow.audit.Audited;
import me.lendev.flow.common.exception.BadRequestException;
import me.lendev.flow.common.response.Page;
import me.lendev.flow.product.entity.ProductDefinitionRow;
import me.lendev.flow.workbench.todo.TodoConflictException;
import me.lendev.flow.workbench.todo.TodoNotFoundException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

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
    static final String DRAFT = "DRAFT";
    /**
     * 配置状态：已发布，可绑定商品。
     */
    static final String PUBLISHED = "PUBLISHED";

    private final ProductRepository repository;
    private final ProductDefinitionQueries productDefinitionQueries;
    private final ProductDefinitionPublisher productDefinitionPublisher;
    private final ProductTime time;

    /**
     * 读取配置修订详情。
     *
     * @param id 配置修订 ID
     * @return 配置详情
     * @throws TodoNotFoundException 配置修订不存在
     */
    Config detail(long id) {
        return productDefinitionQueries.detail(id);
    }

    /**
     * 读取指定配置编码下最新发布的修订。
     *
     * @param code 配置编码
     * @param lock 是否加行锁
     * @return 最新发布的配置；不存在时返回 {@code null}
     */
    Config latest(String code, boolean lock) {
        return productDefinitionQueries.latest(code, lock);
    }

    /**
     * 读取商品绑定配置所在编码的当前发布版本，用于判断运维节点是否仍然可用。
     *
     * @param row  商品绑定的配置修订行
     * @param lock 是否加行锁
     * @return 当前发布的配置；不存在时返回 {@code null}
     */
    Config currentFor(ProductDefinitionRow row, boolean lock) {
        return productDefinitionQueries.currentFor(row, lock);
    }

    /**
     * 读取新建商品使用的已发布配置。
     *
     * @param lock 是否加行锁；加锁读用于串行化并发的新建请求
     * @return 最近发布的配置
     * @throws TodoConflictException 没有已发布的配置
     */
    Config startDefinition(boolean lock) {
        return productDefinitionQueries.startDefinition(lock);
    }

    /**
     * 分页查询配置修订。
     *
     * @param page 页码，从 1 开始
     * @param size 每页条数
     * @return 配置详情分页数据
     */
    Page<Config> page(int page, int size) {
        return productDefinitionQueries.page(page, size);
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
        var now = time.current();
        var row = new ProductDefinitionRow();
        row.setCode(request.code());
        row.setName(request.name().strip());
        row.setRevision(latest == null ? 1 : latest.getRevision() + 1);
        row.setStatus(DRAFT);
        row.setVersion(0L);
        row.setCreatedBy(actor);
        row.setCreatedAt(now);
        row.setUpdatedAt(now);
        productDefinitionQueries.snapshot(row, request.nodes(), unbound(request.operations()));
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
        productDefinitionQueries.snapshot(row, request.nodes(), unbound(request.operations()));
        touch(row, time.current());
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
        return productDefinitionPublisher.publish(id, version);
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
        touch(row, time.current());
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
        return productDefinitionQueries.resolve(row);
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
     * 汇总步骤可见字段编码，去重后作为流程模板的字段范围。
     *
     * @param steps 步骤列表
     * @return 字段编码列表
     */
    static List<String> codes(List<Step> steps) {
        return steps.stream().flatMap(step -> step.visibleFields().stream()).distinct().toList();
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
    static void touch(ProductDefinitionRow row, LocalDateTime now) {
        row.setVersion(row.getVersion() + 1);
        row.setUpdatedAt(now);
    }

    /**
     * 校验配置行的状态和数据版本。
     *
     * @param row     配置修订行
     * @param version 期望的数据版本
     * @param state   期望的状态
     * @throws TodoConflictException 状态或版本不符
     */
    static void expect(ProductDefinitionRow row, Long version, String state) {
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
