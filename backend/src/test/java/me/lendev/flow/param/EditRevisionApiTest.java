package me.lendev.flow.param;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

import java.sql.DriverManager;
import java.util.List;
import java.util.Map;

import me.lendev.flow.support.ApiTestBase;
import me.lendev.flow.support.ConcurrentPair;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.init.ScriptUtils;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;

/**
 * 独立数据库提交夹具，两个线程各自经 HTTP 入口开启业务事务。
 */
@TestPropertySource(properties = {
        "spring.datasource.url=jdbc:h2:mem:edit_revision;MODE=MySQL;DATABASE_TO_LOWER=TRUE;LOCK_TIMEOUT=5000",
        "flow.edit-revision.required=true", "document.cleanup.enabled=false"
})
@DirtiesContext
class EditRevisionApiTest extends ApiTestBase {
    private static final String GROUPS = "/param/groups";

    @Autowired
    private JdbcTemplate jdbc;

    String freshRevisionMetadata(String h2Query) {
        return h2Query;
    }

    @Test
    void migrationPreservesExistingRowsAndMatchesTheFreshSchema() throws Exception {
        var tables = Map.of("sys_param_group", "参数分类编辑版本", "sys_param_item", "参数明细编辑版本",
                "sys_field_definition", "字段定义编辑版本");
        String metadata = """
                SELECT UPPER(data_type), is_nullable, column_default, remarks FROM information_schema.columns
                WHERE table_name = ? AND column_name = 'editrevision'
                """;
        try (var connection = DriverManager.getConnection("jdbc:h2:mem:upgrade;MODE=MySQL;DATABASE_TO_LOWER=TRUE");
             var statement = connection.createStatement()) {
            for (String table : tables.keySet()) {
                statement.execute("CREATE TABLE " + table + " (id BIGINT PRIMARY KEY, version BIGINT)");
                statement.execute("INSERT INTO " + table + " VALUES (1, 42)");
            }
            ScriptUtils.executeSqlScript(connection, new ClassPathResource("db/migration/2026-12-12-edit-revision.sql"));
            for (var entry : tables.entrySet()) {
                try (var result = statement.executeQuery("SELECT version, editRevision FROM " + entry.getKey())) {
                    assertTrue(result.next());
                    assertEquals(42, result.getLong(1));
                    assertEquals(0L, result.getObject(2));
                }
                var expected = List.of("BIGINT", "NO", "0", entry.getValue());
                assertEquals(expected, jdbc.queryForObject(freshRevisionMetadata(metadata), (rs, i) ->
                        List.of(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4)), entry.getKey()));
                try (var query = connection.prepareStatement(metadata)) {
                    query.setString(1, entry.getKey());
                    try (var rs = query.executeQuery()) {
                        assertTrue(rs.next());
                        assertEquals(expected, List.of(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4)));
                    }
                }
            }
        }
    }

    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    void serialReplayOfAnOldRevisionCannotChangeStateOrAddSuccessAudit() throws Exception {
        verifyWriters(loginAsAdmin(), "serial", false);
    }

    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    void onlyOneWriterAndItsAuditWinForEachKindOfRecord() throws Exception {
        String token = loginAsAdmin();
        String field = null;
        for (int i = 0; i < editRounds(); i++) {
            try {
                field = verifyWriters(token, Integer.toString(i), true);
            } catch (Exception | AssertionError error) {
                throw new AssertionError("编辑冲突失败，轮次=" + (i + 1), error);
            }
        }
        data(postJson("/auth/current-role/switch/ROLE_QA", token, map()));
        code(getJson(field + "/edit", token), 11003);
        System.out.printf("EDIT_RACE rounds=%d%n", editRounds());
    }

    int editRounds() {
        return 1;
    }

    private String verifyWriters(String token, String round, boolean concurrent) throws Exception {
        var group = data(postJson(GROUPS, token, map("code", "race_group" + round, "name", "分类")));
        String path = GROUPS + "/" + group.get("id").asLong();
        assertEquals(0, group.get("editRevision").asLong());
        checkWrites(concurrent, path, token, "race_group" + round, "system.param.group.update");
        var item = data(postJson(path + "/items", token, map("code", "race_item" + round, "name", "明细")));
        assertEquals(0, item.get("editRevision").asLong());
        checkWrites(concurrent, path + "/items/" + item.get("id").asLong(), token, "race_item" + round, "system.param.item.update");
        var current = data(getJson(path, token));
        assertEquals(1, current.get("editRevision").asLong());
        assertEquals(group.get("version").asLong() + 3, current.get("version").asLong());

        long id = data(postJson("/field-definition", token, form("race_field" + round, "字段", true))).asLong();
        String field = "/field-definition/" + id;
        var snapshot = data(getJson(field + "/edit", token));
        assertEquals(3, snapshot.size());
        assertEquals(0, snapshot.get("editRevision").asLong());
        assertEquals(id, snapshot.get("id").asLong());
        checkWrites(concurrent, field, token, "race_field" + round, "system.field.update");
        assertFalse(data(getJson(field, token)).toString().contains("editRevision"));
        return field;
    }

    private Map<String, Object> form(String code, String name, boolean field) {
        var input = map("code", code, "name", name);
        if (field) input.putAll(map("dataType", "BOOLEAN", "enable", true, "nameEn", "Flag"));
        return input;
    }

    private void checkWrites(boolean concurrent, String path, String token, String code, String operation)
            throws Exception {
        long before = jdbc.queryForObject("SELECT COALESCE(MAX(id),0) FROM sys_audit_outbox", Long.class);
        boolean field = path.startsWith("/field-definition/");
        var left = saveRequest(path, token, "甲", code, field);
        var right = saveRequest(path, token, "乙", code, field);
        var result = concurrent
                ? ConcurrentPair.run(() -> mockMvc.perform(left), () -> mockMvc.perform(right))
                : new ConcurrentPair<>(mockMvc.perform(left), mockMvc.perform(right));
        var a = result.left();
        var b = result.right();
        boolean first = a.andReturn().getResponse().getStatus() == 200;
        if (!concurrent) assertTrue(first);
        String winner = first ? "甲" : "乙";
        var saved = data(first ? a : b);
        if (!field) assertEquals(1, saved.get("editRevision").asLong());
        var conflict = body(first ? b : a, 409);
        assertEquals(409, conflict.get("code").asInt());
        assertTrue(conflict.get("message").asString().contains("Reload"));

        var row = data(getJson(field ? path + "/edit" : path, token));
        assertEquals(1, row.get("editRevision").asLong());
        assertEquals(winner, (field ? row.get("config") : row).get("name").asString());
        var successes = jdbc.queryForList("SELECT payload FROM sys_audit_outbox WHERE operationCode=? AND id>?",
                        String.class, operation, before).stream().map(payload -> objectMapper.readTree(payload))
                .filter(event -> "SUCCESS".equals(event.path("result").asString())).toList();
        assertEquals(1, successes.size());
        var event = successes.getFirst();
        assertFalse(event.toString().contains("editRevision"));
        assertEquals(winner, event.path("objects").get(0).path("afterData").path("name").path("value").asString());
    }

    private MockHttpServletRequestBuilder saveRequest(String path, String token, String name, String code, boolean field)
            throws Exception {
        return (field ? put(path) : patch(path)).queryParam("expectedRevision", "0")
                .header("Authorization", bearer(token)).header("Accept-Language", "en-US")
                .contentType("application/json").content(writeJson(form(code, name, field)));
    }

    @Test
    void requiresOneValidRevisionAndIgnoresRevisionsInBody() throws Exception {
        String token = loginAsAdmin();
        var input = map("code", "strict_group", "name", "分类", "editRevision", 99);
        var group = data(postJson(GROUPS, token, input));
        String path = GROUPS + "/" + group.get("id").asLong();
        input.put("name", "新名称");
        for (String suffix : List.of("", "?expectedRevision=", "?expectedRevision=-1", "?expectedRevision=x",
                "?expectedRevision=9223372036854775808", "?expectedRevision=0&expectedRevision=0")) {
            body(patchJson(path + suffix, token, input), 400);
        }
        assertEquals(group, data(getJson(path, token)));
        var saved = data(patchJson(path + "?expectedRevision=0", token, input));
        assertEquals(1, saved.get("editRevision").asLong());
    }

    @Test
    void itemWritesInvalidateTheCacheButOnlyReorderedRowsConflict() throws Exception {
        String token = loginAsAdmin();
        var group = data(postJson(GROUPS, token, map("code", "separate", "name", "分类")));
        String path = GROUPS + "/" + group.get("id").asLong();
        String items = path + "/items";
        var a = map("code", "first", "name", "首项", "sort", 1);
        var b = map("code", "second", "name", "第二项", "sort", 5);
        long first = data(postJson(items, token, a)).get("id").asLong();
        long second = data(postJson(items, token, b)).get("id").asLong();
        long before = data(getJson(path, token)).get("version").asLong();
        a.put("name", "甲");
        b.put("name", "乙");
        data(patchJson(items + "/" + first + "?expectedRevision=0", token, a));
        data(patchJson(items + "/" + second + "?expectedRevision=0", token, b));
        assertEquals(before + 2, data(getJson(path, token)).get("version").asLong());
        var sort = map("ids", List.of(first, second));
        data(patchJson(path + "/sort", token, sort));
        data(patchJson(path + "/sort", token, sort));
        body(patchJson(items + "/" + second + "?expectedRevision=1", token, b), 409);
        var rows = data(getJson(items, token)).get("pageData");
        assertEquals(1, rows.get(0).get("editRevision").asLong());
        assertEquals(2, rows.get(1).get("editRevision").asLong());
        assertEquals(2, rows.get(1).get("sort").asInt());
        var after = data(getJson(path, token));
        assertEquals(before + 3, after.get("version").asLong());
        assertEquals(0, after.get("editRevision").asLong());
    }
}
