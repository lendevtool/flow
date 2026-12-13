package me.lendev.flow.product;

import static me.lendev.flow.product.ProductConfigurations.*;
import static me.lendev.flow.product.ProductModels.*;
import static me.lendev.flow.product.ProductRules.REPRICE;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * 校验生命周期树、角色、步骤顺序及可编辑字段范围。
 */
final class ProductDefinitionValidator {
    private ProductDefinitionValidator() {
    }

    /**
     * 发布前的整体校验：节点层级、同级顺序、步骤权限和运维约束。
     *
     * @param config 配置详情
     * @throws BadRequestException 任一约束不满足
     */
    static void validate(Config config) {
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
}
