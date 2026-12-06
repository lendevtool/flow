package me.lendev.flow.product;

import static me.lendev.flow.product.ProductConfigurations.bad;
import static me.lendev.flow.product.ProductModels.*;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import lombok.RequiredArgsConstructor;
import me.lendev.flow.field.FieldModels.Query;
import me.lendev.flow.field.FieldService;
import me.lendev.flow.workbench.flow.WorkflowBusinessService.FieldSchema;
import org.springframework.stereotype.Component;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * 商品字段映射、价格精度及首发明细校验。
 *
 * <p>负责商品字段编码常量、字段权限到页面字段的投影、结构化商品资料（包装、SKU、价格）的合并与校验，
 * 以及金额、币种、价格类型等取值的规范化。校验失败统一抛出
 * {@link me.lendev.flow.common.exception.BadRequestException}。
 */
@Component
@RequiredArgsConstructor
class ProductData {

    /**
     * 商品名称字段编码。
     */
    static final String NAME = "pcl_name";
    /**
     * 商品分类字段编码。
     */
    static final String CATEGORY = "pcl_category";
    /**
     * 品牌字段编码。
     */
    static final String BRAND = "pcl_brand";
    /**
     * 计量单位字段编码。
     */
    static final String UNIT = "pcl_unit";
    /**
     * SKU 编码字段编码，运维发起后固定。
     */
    static final String SKU = "pcl_sku_code";
    /**
     * 申请价格字段编码。
     */
    static final String PRICE = "pcl_next_price";
    /**
     * 价格类型字段编码，运维发起后固定。
     */
    static final String TYPE = "pcl_price_type";
    /**
     * 币种字段编码，运维发起后固定。
     */
    static final String CURRENCY = "pcl_currency";
    /**
     * 申请原因字段编码。
     */
    static final String REASON = "pcl_reason";
    /**
     * 结构化资料中的包装分组名。
     */
    private static final String PACKAGING = "packaging";
    /**
     * 允许编辑价格明细的字段组合。
     */
    private static final Set<String> PRICE_FIELDS = Set.of(PRICE, TYPE, CURRENCY);
    private static final Map<String, String> PACKAGING_FIELDS = Map.of("weight", "pcl_package_weight",
            "size", "pcl_package_size", "type", "pcl_package_type", "conditions", "pcl_transport_conditions");
    private static final TypeReference<Map<String, JsonNode>> MAP = new TypeReference<>() {
    };

    private final ObjectMapper json;
    private final FieldService fields;

    /**
     * 将对象序列化为 JSON 文本。
     *
     * @param value 待序列化的对象
     * @return JSON 文本
     */
    String write(Object value) {
        return json.writeValueAsString(value);
    }

    /**
     * 读取 JSON 树。
     *
     * @param value JSON 文本
     * @return JSON 树；入参为 {@code null} 时返回空对象节点
     */
    JsonNode read(String value) {
        return value == null ? json.createObjectNode() : json.readTree(value);
    }

    /**
     * 读取字段值映射。
     *
     * @param value JSON 文本
     * @return 字段编码到 JSON 节点的映射；入参为 {@code null} 时返回空映射
     */
    Map<String, JsonNode> map(String value) {
        return value == null ? Map.of() : json.readValue(value, MAP);
    }

    /**
     * 构造字符串节点。
     *
     * @param value 字符串值
     * @return 字符串类型的 JSON 节点
     */
    JsonNode text(String value) {
        return json.getNodeFactory().stringNode(value);
    }

    /**
     * 计算对象的 SHA-256 摘要，用于幂等请求内容比对。
     *
     * @param value 待计算的对象，先序列化为 JSON 再摘要
     * @return 十六进制小写摘要字符串
     */
    String hash(Object value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(write(value).getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * 分页读取全部启用中的字段定义，供配置页选择可编排字段。
     *
     * @return 字段列表，不含取值和权限
     */
    List<Field> available() {
        List<Field> result = new ArrayList<>();
        int pageNo = 1;
        while (true) {
            var page = fields.page(new Query(null, null, true, pageNo++, 100));
            page.getPageData().stream().map(item -> field(item.config(), null, false, false)).forEach(result::add);
            if (page.getPageData().isEmpty() || result.size() >= page.getTotal()) return List.copyOf(result);
        }
    }

    /**
     * 按可见字段编码投影页面字段，并叠加取值和编辑、必填权限。
     *
     * @param codes     可见字段编码列表，为空时直接返回空列表
     * @param values    字段当前取值
     * @param editable  当前步骤可编辑的字段编码
     * @param required  当前步骤必填的字段编码
     * @param snapshots 流程已冻结的字段快照；非空时以快照为准，避免字段定义后续变更影响在办流程
     * @return 页面字段列表；字段定义缺失时以字段编码作为名称并按文本类型展示
     */
    List<Field> display(List<String> codes, Map<String, JsonNode> values, List<String> editable, List<String> required,
                        List<FieldSchema> snapshots) {
        if (codes.isEmpty()) return List.of();
        if (!snapshots.isEmpty()) {
            var schema = snapshots.stream().collect(java.util.stream.Collectors.toMap(FieldSchema::code, item -> item));
            return codes.stream().filter(schema::containsKey).map(code -> {
                var item = schema.get(code);
                return new Field(code, item.config().name(), values.get(code), editable.contains(code), required.contains(code),
                        item.config().dataType().name(), item.options().stream().map(option -> new Option(option.code(), option.name())).toList());
            }).toList();
        }
        var configs = fields.findByCodes(codes).stream().collect(java.util.stream.Collectors.toMap(item -> item.config().code(),
                me.lendev.flow.field.FieldModels.Definition::config));
        return codes.stream().map(code -> configs.containsKey(code)
                ? field(configs.get(code), values.get(code), editable.contains(code), required.contains(code))
                : new Field(code, code, values.get(code), editable.contains(code), required.contains(code), "TEXT", List.of())).toList();
    }

    /**
     * 将字段定义转换为页面字段，并读取参数字典中的启用选项。
     *
     * @param config   字段定义
     * @param value    当前取值
     * @param editable 是否可编辑
     * @param required 是否必填
     * @return 页面字段
     */
    private Field field(me.lendev.flow.field.FieldModels.Config config, JsonNode value, boolean editable, boolean required) {
        var options = config.paramGroupId() == null ? List.<Option>of() : fields.activeOptions(config.paramGroupId()).stream()
                .map(item -> new Option(item.code(), item.name())).toList();
        return new Field(config.code(), config.name(), value, editable, required, config.dataType().name(), options);
    }

    /**
     * 去除首尾空白，空白字符串视为未填写。
     *
     * @param value 原始值
     * @return 去除首尾空白后的值；入参为 {@code null} 或空白时返回 {@code null}
     */
    static String clean(String value) {
        return value == null || value.isBlank() ? null : value.strip();
    }

    /**
     * 读取字段映射中的字符串值。
     *
     * @param fields   字段值映射
     * @param key      字段编码
     * @param fallback 字段缺失或为 JSON {@code null} 时的回退值
     * @return 去除首尾空白后的字符串值，或回退值
     */
    static String value(Map<String, JsonNode> fields, String key, String fallback) {
        var node = fields.get(key);
        return node == null || node.isNull() ? fallback : clean(node.asString());
    }

    /**
     * 读取 JSON 对象中的字符串值。
     *
     * @param data JSON 对象节点
     * @param key  属性名
     * @return 去除首尾空白后的字符串值；属性缺失或为 JSON {@code null} 时返回 {@code null}
     */
    static String value(JsonNode data, String key) {
        return data.hasNonNull(key) ? clean(data.get(key).asString()) : null;
    }

    /**
     * 校验必填文本。
     *
     * @param value 原始值
     * @param max   最大字符数
     * @param label 字段名称，用于错误提示
     * @return 去除首尾空白后的值
     * @throws me.lendev.flow.common.exception.BadRequestException 值为空或超过最大长度
     */
    static String required(String value, int max, String label) {
        if (value == null || value.isBlank() || value.length() > max)
            throw bad(label + "不能为空且最多 " + max + " 字符");
        return value.strip();
    }

    /**
     * 校验可选文本。
     *
     * @param value 原始值
     * @param max   最大字符数
     * @param label 字段名称，用于错误提示
     * @return 去除首尾空白后的值；入参为 {@code null} 时返回 {@code null}
     * @throws me.lendev.flow.common.exception.BadRequestException 值超过最大长度
     */
    static String optional(String value, int max, String label) {
        return value == null ? null : required(value, max, label);
    }

    /**
     * 读取可选字段值：请求未携带该字段时保留原值，携带空值时清空。
     *
     * @param fields   本次提交的字段值
     * @param key      字段编码
     * @param fallback 字段未提交时的原值
     * @param max      最大字符数
     * @param label    字段名称，用于错误提示
     * @return 校验后的值
     * @throws me.lendev.flow.common.exception.BadRequestException 值超过最大长度
     */
    static String optionalField(Map<String, JsonNode> fields, String key, String fallback, int max, String label) {
        return optional(fields.containsKey(key) ? value(fields, key, null) : fallback, max, label);
    }

    /**
     * 解析前端传入的记录 ID。
     *
     * @param value ID 字符串
     * @return 正整数 ID
     * @throws me.lendev.flow.common.exception.BadRequestException 格式非法或不大于零
     */
    static long id(String value) {
        try {
            long parsed = Long.parseLong(value);
            if (parsed > 0) return parsed;
        } catch (NumberFormatException e) {
            // 固定失败语义。
        }
        throw bad("无效的记录 ID");
    }

    /**
     * 校验价格类型。
     *
     * @param value 价格类型
     * @return 原值
     * @throws me.lendev.flow.common.exception.BadRequestException 格式非法（仅允许字母、数字、下划线和连字符，最长 32 位）
     */
    static String priceType(String value) {
        if (value == null || !value.matches("[A-Za-z0-9_-]{1,32}")) throw bad("请选择有效的价格类型");
        return value;
    }

    /**
     * 校验币种编码。
     *
     * @param value 币种编码
     * @return 原值
     * @throws me.lendev.flow.common.exception.BadRequestException 不是三位大写字母
     */
    static String requiredCurrencyCode(String value) {
        if (value == null || !value.matches("[A-Z]{3}")) throw bad("请输入三位大写币种编码");
        return value;
    }

    /**
     * 校验并解析金额。
     *
     * @param value 金额字符串，最多 14 位整数和 6 位小数
     * @return 金额
     * @throws me.lendev.flow.common.exception.BadRequestException 格式非法或不大于零
     */
    static BigDecimal amount(String value) {
        if (value == null || !value.matches("\\d{1,14}(\\.\\d{1,6})?")) throw bad("价格最多 14 位整数和 6 位小数");
        var amount = new BigDecimal(value);
        if (amount.signum() <= 0) throw bad("价格必须大于零");
        return amount;
    }

    /**
     * 根据可编辑字段推导可编辑的结构化资料分组。
     *
     * @param editable 当前步骤可编辑的字段编码
     * @return 分组名列表：{@code packaging}、{@code skus}、{@code prices}；字段不齐时对应分组不返回
     */
    static List<String> recordPermissions(List<String> editable) {
        List<String> groups = new ArrayList<>();
        if (editable.containsAll(PACKAGING_FIELDS.values())) groups.add(PACKAGING);
        if (editable.contains(SKU)) groups.add("skus");
        if (editable.containsAll(PRICE_FIELDS)) groups.add("prices");
        return groups;
    }

    /**
     * 合并结构化资料变更，并按当前步骤权限和格式约束校验。
     *
     * @param base        已保存的结构化资料
     * @param changes     本次提交的变更，仅允许包含有权限的分组；为 {@code null} 时返回原值
     * @param permissions 当前步骤可编辑的分组
     * @return 合并后的结构化资料；无变更时返回原值
     * @throws me.lendev.flow.common.exception.BadRequestException 变更超出分组权限、数量、体积限制或明细格式非法
     */
    JsonNode mergeRecords(JsonNode base, JsonNode changes, List<String> permissions) {
        if (changes == null || changes.isNull()) return base;
        if (!changes.isObject() || changes.size() > 3 || json.writeValueAsString(changes).length() > 100000)
            throw bad("结构化商品资料超出允许范围");
        var merged = (ObjectNode) base.deepCopy();
        changes.properties().forEach(entry -> {
            if (!permissions.contains(entry.getKey())) throw bad("当前步骤无权编辑该组商品明细");
            var value = entry.getValue();
            boolean packaging = PACKAGING.equals(entry.getKey());
            boolean regular = packaging ? value.isObject() : value.isArray() && value.size() <= 100;
            if (!regular) throw bad("商品明细格式不正确");
            if (packaging) validatePackaging(value);
            merged.set(entry.getKey(), value);
        });
        details(merged, Map.of(), null, false);
        return merged;
    }

    /**
     * 校验包装资料：仅允许已知属性，且值必须是长度不超过 200 的字符串。
     *
     * @param value 包装资料对象节点
     * @throws me.lendev.flow.common.exception.BadRequestException 属性未知、值类型非法或超长
     */
    private static void validatePackaging(JsonNode value) {
        value.properties().forEach(entry -> {
            if (!PACKAGING_FIELDS.containsKey(entry.getKey()) || !entry.getValue().isString())
                throw bad("包装资料字段格式不正确");
            optional(clean(entry.getValue().asString()), 200, "包装资料");
        });
    }

    /**
     * 待落库的 SKU 草稿。
     *
     * @param key           明细内的 SKU 标识，价格明细通过它关联 SKU
     * @param code          SKU 编码，商品内唯一
     * @param specification 规格描述
     * @param unit          规格计量单位，可为 {@code null}
     */
    record SkuDraft(String key, String code, String specification, String unit) {
    }

    /**
     * 待落库的价格草稿。
     *
     * @param skuKey   关联的 SKU 标识
     * @param type     价格类型
     * @param currency 币种编码
     * @param amount   金额
     */
    record PriceDraft(String skuKey, String type, String currency, BigDecimal amount) {
    }

    /**
     * 校验通过的首发明细。
     *
     * @param skus   SKU 草稿列表
     * @param prices 价格草稿列表
     */
    record Draft(List<SkuDraft> skus, List<PriceDraft> prices) {
    }

    /**
     * 校验结构化明细与标量字段，并归并为待落库的 SKU 和价格草稿。
     *
     * @param records  结构化商品资料，包含 {@code skus} 和 {@code prices} 数组
     * @param scalar   标量字段值；未填写结构化 SKU 时可由 {@code pcl_sku_code} 推导单条 SKU
     * @param unit     推导单条 SKU 时使用的计量单位
     * @param complete 是否为提交完成场景；为 {@code true} 时要求价格必须关联已填写的 SKU，且标量价格必须能定位到 SKU
     * @return 校验通过的 SKU 和价格草稿
     * @throws me.lendev.flow.common.exception.BadRequestException 明细格式非法、编码重复、价格维度重复或关联缺失
     */
    Draft details(JsonNode records, Map<String, JsonNode> scalar, String unit, boolean complete) {
        List<SkuDraft> skus = new ArrayList<>();
        Set<String> keys = new LinkedHashSet<>();
        Set<String> codes = new LinkedHashSet<>();
        records.path("skus").forEach(item -> {
            if (!item.isObject()) throw bad("SKU 明细格式不正确");
            String key = required(value(item, "key"), 64, "SKU 标识");
            String code = required(value(item, "code"), 64, "SKU 编码");
            if (!keys.add(key) || !codes.add(code)) throw bad("SKU 编码和标识不能重复");
            skus.add(new SkuDraft(key, code, required(value(item, "specification"), 200, "规格"),
                    optional(value(item, "unit"), 32, "规格计量单位")));
        });
        if (skus.isEmpty() && value(scalar, SKU, null) != null) {
            var code = required(value(scalar, SKU, null), 64, "SKU 编码");
            skus.add(new SkuDraft(code, code, code, unit));
        }
        List<PriceDraft> prices = new ArrayList<>();
        Set<List<String>> dimensions = new LinkedHashSet<>();
        var skuKeys = skus.stream().map(SkuDraft::key).toList();
        records.path("prices").forEach(item -> {
            if (!item.isObject()) throw bad("价格明细格式不正确");
            var key = required(value(item, "skuKey"), 64, "价格关联规格");
            var type = priceType(value(item, "priceType"));
            var currency = requiredCurrencyCode(value(item, "currency"));
            if (!dimensions.add(List.of(key, type, currency))) throw bad("同一规格的价格类型和币种不能重复");
            if (complete && !skuKeys.contains(key)) throw bad("价格必须关联本商品已填写的 SKU");
            prices.add(new PriceDraft(key, type, currency, amount(value(item, "amount"))));
        });
        reconcileScalarPrice(scalar, skus, prices, complete);
        return new Draft(List.copyOf(skus), List.copyOf(prices));
    }

    /**
     * 将标量价格字段归并进价格明细：同 SKU、同价格类型、同币种的已有明细以标量值为准。
     *
     * @param scalar   标量字段值
     * @param skus     已解析的 SKU 草稿列表
     * @param prices   已解析的价格草稿列表，命中时原地替换，未命中时追加
     * @param complete 是否为提交完成场景；为 {@code true} 时标量价格无法定位 SKU 将报错
     * @throws me.lendev.flow.common.exception.BadRequestException 标量价格无法关联已填写的 SKU
     */
    private static void reconcileScalarPrice(Map<String, JsonNode> scalar, List<SkuDraft> skus,
                                             List<PriceDraft> prices, boolean complete) {
        String scalarPrice = value(scalar, PRICE, null);
        if (scalarPrice == null) return;
        String skuCode = value(scalar, SKU, null);
        var sku = skus.stream().filter(item -> item.code().equals(skuCode)).findFirst().orElse(null);
        if (sku == null && skus.size() == 1 && skuCode == null) sku = skus.getFirst();
        if (sku == null) {
            if (complete) throw bad("首发标量价格必须关联一个已填写的 SKU");
            return;
        }
        var key = sku.key();
        var type = priceType(value(scalar, TYPE, "RETAIL"));
        var currency = requiredCurrencyCode(value(scalar, CURRENCY, "CNY"));
        var price = new PriceDraft(key, type, currency, amount(scalarPrice));
        for (int index = 0; index < prices.size(); index++) {
            var existing = prices.get(index);
            if (key.equals(existing.skuKey()) && type.equals(existing.type()) && currency.equals(existing.currency())) {
                prices.set(index, price);
                return;
            }
        }
        prices.add(price);
    }

    /**
     * 构造商品基础字段值。
     *
     * @param name     商品名称
     * @param category 商品分类，可为 {@code null}
     * @param brand    品牌，可为 {@code null}
     * @param unit     计量单位，可为 {@code null}
     * @return 字段值映射；可空字段为 {@code null} 时不写入
     */
    Map<String, JsonNode> values(String name, String category, String brand, String unit) {
        var result = new LinkedHashMap<String, JsonNode>();
        result.put(NAME, text(name));
        if (category != null) result.put(CATEGORY, text(category));
        if (brand != null) result.put(BRAND, text(brand));
        if (unit != null) result.put(UNIT, text(unit));
        return result;
    }
}
