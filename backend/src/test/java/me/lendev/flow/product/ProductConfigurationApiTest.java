package me.lendev.flow.product;

import static org.junit.jupiter.api.Assertions.*;

import java.util.LinkedHashMap;
import java.util.Map;

import me.lendev.flow.support.ApiTestBase;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

@Transactional(propagation = Propagation.NOT_SUPPORTED)
@TestPropertySource(properties = "spring.datasource.url=jdbc:h2:mem:product_configuration_api;MODE=MySQL;DATABASE_TO_LOWER=TRUE")
@Sql("/db/seed/product-lifecycle-uat-01-configuration.sql")
class ProductConfigurationApiTest extends ApiTestBase {

    private static final String CONFIGS = "/workbench/product-lifecycle-definitions";

    @Test
    void copiesDraftValidatesOrderPublishesAndRetiresWithoutChangingOldRevision() throws Exception {
        String manager = login("pcl_config", "PclUat!2026");
        var published = data(getJson(CONFIGS, manager)).path("pageData").get(0);
        assertFalse(data(getJson(CONFIGS + "/fields", manager)).isEmpty());
        assertFalse(data(getJson(CONFIGS + "/roles", manager)).isEmpty());

        Map<String, Object> request = new LinkedHashMap<>();
        request.put("code", published.path("code").asString());
        request.put("name", "商品配置测试新版本");
        ArrayNode nodes = ((ArrayNode) published.path("nodes")).deepCopy();
        request.put("nodes", nodes);
        request.put("operations", published.path("operations"));
        var draft = data(postJson(CONFIGS, manager, request));
        String id = draft.path("id").asString();
        assertEquals("DRAFT", draft.path("status").asString());

        ((ObjectNode) nodes.get(0)).put("order", 25);
        request.put("version", draft.path("version").asLong());
        draft = data(patchJson(CONFIGS + "/" + id, manager, request));
        body(postJson(CONFIGS + "/" + id + "/publish", manager, map("version", draft.path("version").asLong())), 400);

        ((ObjectNode) nodes.get(0)).put("order", published.path("nodes").get(0).path("order").asInt());
        request.put("version", draft.path("version").asLong());
        draft = data(patchJson(CONFIGS + "/" + id, manager, request));
        var newRevision = data(postJson(CONFIGS + "/" + id + "/publish", manager, map("version", draft.path("version").asLong())));
        assertEquals("PUBLISHED", newRevision.path("status").asString());
        assertEquals(published.path("revision").asInt() + 1, newRevision.path("revision").asInt());
        assertTrue(newRevision.path("operations").valueStream().filter(op -> op.path("enabled").asBoolean())
                .map(op -> op.path("templateId")).allMatch(value -> value.isString() && value.asLong() > 0));
        var retired = data(postJson(CONFIGS + "/" + id + "/retire", manager, map("version", newRevision.path("version").asLong())));
        assertEquals("RETIRED", retired.path("status").asString());
        assertEquals("PUBLISHED", data(getJson(CONFIGS + "/" + published.path("id").asString(), manager)).path("status").asString());
    }
}
