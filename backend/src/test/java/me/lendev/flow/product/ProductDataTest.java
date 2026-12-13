package me.lendev.flow.product;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import me.lendev.flow.common.exception.BadRequestException;
import me.lendev.flow.common.response.Page;
import me.lendev.flow.field.FieldModels.Config;
import me.lendev.flow.field.FieldModels.Definition;
import me.lendev.flow.field.FieldModels.Query;
import me.lendev.flow.field.FieldService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.ObjectMapper;

class ProductDataTest {

    private static final String SKU = "{\"key\":\"small\",\"code\":\"S\",\"specification\":\"小\"}";
    private static final String PRICE = "{\"skuKey\":\"small\",\"priceType\":\"RETAIL\",\"currency\":\"CNY\",\"amount\":\"26.00\"}";
    private final ObjectMapper json = new ObjectMapper();
    private final ProductData data = new ProductData(json, null);

    @Test
    void permittedReplacementRetainsOtherGroupsAndKeepsInputImmutable() {
        var prior = data.read("{\"packaging\":{\"type\":\"纸盒\"},\"skus\":[" + SKU + "]}");
        var patch = data.read("{\"prices\":[" + PRICE + "]}");
        var permissions = ProductData.recordPermissions(List.of(ProductData.PRICE, ProductData.TYPE, ProductData.CURRENCY));

        var merged = data.mergeRecords(prior, patch, permissions);

        assertThat(merged.get("packaging")).isEqualTo(prior.get("packaging"));
        assertThat(merged.get("skus")).isEqualTo(prior.get("skus"));
        assertThat(merged.get("prices")).isEqualTo(patch.get("prices"));
        assertThat(prior.has("prices")).isFalse();
    }

    @Test
    void limitedPackagingRightsCannotReplaceTheEntireRecord() {
        var prior = data.read("{\"packaging\":{\"size\":\"小\"}}");
        var patch = data.read("{\"packaging\":{\"size\":\"大\",\"type\":\"纸盒\"}}");
        var partial = ProductData.recordPermissions(List.of("pcl_package_type"));
        var full = ProductData.recordPermissions(
                List.of("pcl_package_weight", "pcl_package_size", "pcl_package_type", "pcl_transport_conditions"));

        assertThatThrownBy(() -> data.mergeRecords(prior, patch, partial)).isInstanceOf(BadRequestException.class);
        assertThat(data.mergeRecords(prior, patch, full).path("packaging").path("size").asString()).isEqualTo("大");
    }

    @ParameterizedTest
    @MethodSource("invalidPatches")
    void rejectsInvalidStructuredGroupShape(String raw) {
        var prior = data.read("{}");
        var patch = data.read(raw);
        var permissions = List.of("packaging", "skus", "prices");
        assertThatThrownBy(() -> data.mergeRecords(prior, patch, permissions)).isInstanceOf(BadRequestException.class);
    }

    static Stream<String> invalidPatches() {
        return Stream.of("[]", "{\"packaging\":[]}", "{\"skus\":{}}", "{\"packaging\":{\"surprise\":\"纸\"}}",
                "{\"packaging\":{\"weight\":12}}", "{\"packaging\":{\"type\":\"" + "字".repeat(201) + "\"}}",
                "{\"packaging\":{},\"skus\":[],\"prices\":[],\"unsupported\":[]}",
                "{\"skus\":[" + (SKU + ",").repeat(100) + SKU + "]}",
                "{\"packaging\":{\"type\":\"" + "x".repeat(100001) + "\"}}");
    }

    @ParameterizedTest
    @MethodSource("invalidDetails")
    void rejectsInvalidSkuAndPriceDetails(String raw, String reason) {
        var records = data.read(raw);
        assertThatThrownBy(() -> data.details(records, Map.of(), null, true))
                .isInstanceOf(BadRequestException.class).hasMessageContaining(reason);
    }

    static Stream<Arguments> invalidDetails() {
        return Stream.of(
                Arguments.of("{\"skus\":[\"S\"]}", "SKU 明细格式"),
                Arguments.of("{\"skus\":[" + SKU + "," + SKU + "]}", "不能重复"),
                Arguments.of("{\"skus\":[" + SKU + "," + SKU.replace("small", "large") + "]}", "不能重复"),
                Arguments.of("{\"skus\":[" + SKU.replace("}", ",\"unit\":\"" + "字".repeat(33) + "\"}") + "]}", "规格计量单位"),
                Arguments.of("{\"prices\":[null]}", "价格明细格式"),
                Arguments.of("{\"skus\":[" + SKU + "],\"prices\":[" + PRICE + "," + PRICE + "]}", "不能重复"),
                Arguments.of("{\"skus\":[" + SKU + "],\"prices\":[" + PRICE.replace("small", "missing") + "]}", "关联本商品"),
                Arguments.of("{\"skus\":[" + SKU + "],\"prices\":[" + PRICE.replace("CNY", "cny") + "]}", "大写币种"),
                Arguments.of("{\"skus\":[" + SKU + "],\"prices\":[" + PRICE.replace("RETAIL", "R ETAIL") + "]}", "价格类型"));
    }

    @Test
    void firstLaunchDraftMayReferenceSkuBeforeItIsCollected() {
        var records = data.read("{\"prices\":[" + PRICE + "]}");
        var draft = data.details(records, Map.of(), null, false);

        assertThat(draft.skus()).isEmpty();
        assertThat(draft.prices()).containsExactly(new ProductData.PriceDraft("small", "RETAIL", "CNY", new BigDecimal("26.00")));
        assertThatThrownBy(() -> data.details(records, Map.of(), null, true))
                .isInstanceOf(BadRequestException.class).hasMessageContaining("关联本商品");
    }

    @Test
    void createsSkuAndDefaultPriceDimensionFromLegacyScalarValues() {
        var records = data.read("{}");
        var scalar = Map.of(ProductData.SKU, data.text(" S "), ProductData.PRICE, data.text("25.00"));

        var draft = data.details(records, scalar, "件", true);

        assertThat(draft.skus()).containsExactly(new ProductData.SkuDraft("S", "S", "S", "件"));
        assertThat(draft.prices()).containsExactly(new ProductData.PriceDraft("S", "RETAIL", "CNY", new BigDecimal("25.00")));
    }

    @Test
    void scalarPriceUsesTheOnlySkuWhenNoExplicitSkuWasSubmitted() {
        var records = data.read("{\"skus\":[" + SKU + "]}");
        var scalar = Map.of(ProductData.PRICE, data.text("25.00"));

        var draft = data.details(records, scalar, null, true);

        assertThat(draft.prices()).containsExactly(new ProductData.PriceDraft("small", "RETAIL", "CNY", new BigDecimal("25.00")));
    }

    @Test
    void scalarPriceRequiresResolvedSkuAtCompletion() {
        var records = data.read("{\"skus\":[" + SKU + "]}");
        var scalar = Map.of(ProductData.SKU, data.text("OTHER"), ProductData.PRICE, data.text("25.00"));

        assertThat(data.details(records, scalar, null, false).prices()).isEmpty();
        assertThatThrownBy(() -> data.details(records, scalar, null, true))
                .isInstanceOf(BadRequestException.class).hasMessageContaining("标量价格必须关联");
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"0", "0.000000", "123456789012345", "1.0000001", "1e4", "-1", "1,000"})
    void rejectsAmountOutsideStoragePrecisionOrPositiveRange(String value) {
        assertThatThrownBy(() -> ProductData.amount(value)).isInstanceOf(BadRequestException.class);
    }

    @Test
    void acceptsTheMaximumSupportedAmountWithoutLoss() {
        assertThat(ProductData.amount("99999999999999.999999")).isEqualTo(new BigDecimal("99999999999999.999999"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"0", "-1", "unknown", "9223372036854775808"})
    void rejectsNonPositiveOrOutOfRangeRecordIds(String value) {
        assertThatThrownBy(() -> ProductData.id(value)).isInstanceOf(BadRequestException.class);
    }

    @Test
    void optionalTextPatchDistinguishesOmissionFromExplicitClear() {
        var cleared = Map.of(ProductData.BRAND, data.read("null"));
        var replaced = Map.of(ProductData.BRAND, data.text(" New "));

        assertThat(ProductData.optionalField(Map.of(), ProductData.BRAND, "Old", 100, "品牌")).isEqualTo("Old");
        assertThat(ProductData.optionalField(cleared, ProductData.BRAND, "Old", 100, "品牌")).isNull();
        assertThat(ProductData.optionalField(replaced, ProductData.BRAND, "Old", 100, "品牌")).isEqualTo("New");
    }

    @Test
    void collectsEveryPageOfAvailableFields() {
        var first = IntStream.range(0, 100).mapToObj(this::definition).toList();
        var second = List.of(definition(100));
        var fieldService = new FieldService(null, null, null) {
            @Override
            public Page<Definition> page(Query query) {
                assertThat(query.enable()).isTrue();
                assertThat(query.pageSize()).isEqualTo(100);
                return switch (query.pageNo()) {
                    case 1 -> ProductDataTest.page(first, 101);
                    case 2 -> ProductDataTest.page(second, 101);
                    default -> throw new AssertionError("unexpected page " + query.pageNo());
                };
            }
        };

        var result = new ProductData(json, fieldService).available();

        assertThat(result).hasSize(101);
        assertThat(result.getLast().code()).isEqualTo("field_100");
    }

    @Test
    void unresolvedFieldWithoutSnapshotRemainsVisibleAsText() {
        var codes = List.of("field_1", "retired_field");
        var fieldService = new FieldService(null, null, null) {
            @Override
            public List<Definition> findByCodes(List<String> suppliedCodes) {
                assertThat(suppliedCodes).isEqualTo(codes);
                return List.of(definition(1));
            }
        };
        var productData = new ProductData(json, fieldService);
        var values = Map.of("retired_field", productData.text("旧值"));

        var displayed = productData.display(codes, values, List.of(), List.of(), List.of());

        assertThat(displayed).extracting(ProductModels.Field::label).containsExactly("字段 1", "retired_field");
        assertThat(displayed.getLast().type()).isEqualTo("TEXT");
        assertThat(displayed.getLast().value().asString()).isEqualTo("旧值");
    }

    private Definition definition(int index) {
        var config = json.readValue("""
                {"code":"field_%d","name":"字段 %d","nameEn":"Field %d","dataType":"TEXT","enable":true}
                """.formatted(index, index, index), Config.class);
        return new Definition(index, config, null, null, null, null);
    }

    private static Page<Definition> page(List<Definition> items, long total) {
        var page = new Page<Definition>();
        page.setPageData(items);
        page.setTotal(total);
        return page;
    }
}
