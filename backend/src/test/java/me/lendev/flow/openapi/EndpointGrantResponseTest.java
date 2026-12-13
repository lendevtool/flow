package me.lendev.flow.openapi;

import static org.junit.jupiter.api.Assertions.*;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;

import com.fasterxml.jackson.annotation.JsonAnyGetter;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonUnwrapped;
import com.fasterxml.jackson.annotation.JsonValue;
import me.lendev.flow.common.response.Page;
import org.junit.jupiter.api.Test;
import org.springframework.core.ResolvableType;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.annotation.JsonSerialize;
import tools.jackson.databind.json.JsonMapper;

/**
 * 从实际声明推导完整响应结构，验证集合内部及序列化边界。
 */
class EndpointGrantResponseTest {
    private static final JsonMapper JSON = new JsonMapper();

    record Line(long id, BigDecimal amount, boolean enabled) {
    }

    record Report(Line current, Line previous, JsonNode extra) {
    }

    record Recursive(List<Recursive> children) {
    }

    record Dynamic(@JsonAnyGetter Map<String, String> values) {
    }

    record Scalar(@JsonValue String value) {
    }

    record Flattened(@JsonUnwrapped Line line) {
    }

    record CustomField(@JsonSerialize(as = String.class) String value) {
    }

    @JsonSerialize
    record CustomRecord(String value) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record OptionalFields(String name) {
    }

    private static JsonNode describe(Class<?> type) {
        return EndpointGrantResponse.describe(JSON, ResolvableType.forClass(type));
    }

    @Test
    void refusesIndeterminateAndCustomResponseShapes() {
        for (Class<?> type : List.of(List.class, Page.class, JsonNode.class, Map.class, Recursive.class,
                Dynamic.class, Scalar.class, Flattened.class, CustomField.class, CustomRecord.class)) {
            assertNull(describe(type), type.getSimpleName());
        }
    }

    @Test
    void distinguishesNumericAndTemporalRepresentations() {
        for (Class<?> type : List.of(BigDecimal.class, double.class, Double.class, float.class, Float.class)) {
            var schema = describe(type);
            assertEquals("number", schema.path("type").asString());
            assertTrue(EndpointGrantResponse.matches(schema, JSON.readTree("1.25")));
            assertFalse(EndpointGrantResponse.matches(schema, JSON.readTree("\"1.25\"")));
        }
        assertTrue(EndpointGrantResponse.matches(describe(BigInteger.class), JSON.readTree("9223372036854775808")));
        assertFalse(EndpointGrantResponse.matches(describe(BigInteger.class), JSON.readTree("1.25")));
        for (Class<?> type : List.of(Instant.class, OffsetDateTime.class)) {
            assertEquals("date-time", describe(type).path("format").asString());
        }
        assertEquals(JSON.readTree("{\"type\":\"string\"}"), describe(LocalDateTime.class));
        assertFalse(EndpointGrantResponse.matches(JSON.readTree("{\"type\":\"other\"}"), JSON.readTree("1")));
    }

    @Test
    void distinguishesRequiredNullableOmittedAndFreeFormFields() {
        var schema = describe(Report.class);
        var value = JSON.valueToTree(new Report(new Line(1, BigDecimal.TEN, true), null, JSON.readTree("[1,false]")));
        assertTrue(EndpointGrantResponse.matches(schema, value));
        assertEquals(schema.at("/properties/current"), schema.at("/properties/previous"));
        assertFalse(EndpointGrantResponse.matches(schema, JSON.readTree("{\"current\":null,\"extra\":[]}")));
        var optional = describe(OptionalFields.class);
        assertFalse(optional.has("required"));
        assertTrue(EndpointGrantResponse.matches(optional, JSON.readTree("{}")));
        assertFalse(EndpointGrantResponse.matches(optional, JSON.readTree("{\"name\":1}")));
    }

    @Test
    void pageChecksEachRowAndRejectsUnexpectedOrMissingFields() {
        var type = ResolvableType.forClassWithGenerics(Page.class, Line.class);
        var schema = EndpointGrantResponse.describe(JSON, type);
        var page = new Page<Line>();
        page.setPageData(List.of(new Line(1, BigDecimal.ONE, true)));
        page.setTotal(1L);
        assertTrue(EndpointGrantResponse.matches(schema, JSON.valueToTree(page)));
        for (String invalid : List.of("[]", "{\"pageData\":[]}", "{\"pageData\":{},\"total\":0}",
                "{\"pageData\":[],\"total\":0,\"extra\":1}",
                "{\"pageData\":[{\"id\":1,\"amount\":2,\"enabled\":true},{}],\"total\":2}",
                "{\"pageData\":[{\"id\":1,\"amount\":2,\"enabled\":0}],\"total\":1}")) {
            assertFalse(EndpointGrantResponse.matches(schema, JSON.readTree(invalid)), invalid);
        }
    }
}
