package me.lendev.flow.workbench.series;

import static me.lendev.flow.workbench.series.SeriesRuleDates.MonthDayMode.ANCHOR;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.util.Map;

import me.lendev.flow.common.exception.BadRequestException;
import me.lendev.flow.workbench.series.SeriesModels.Write;
import me.lendev.flow.workbench.todo.TodoAccess;
import me.lendev.flow.workbench.todo.TodoService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * 通过写入模型验证周期、日程和维度的组合约束，避免仅由 HTTP 校验提前拦截。
 */
class SeriesDefinitionsTest {
    private static final JsonMapper JSON = new JsonMapper();
    private static final String DAILY = """
            {"title":" daily ","anchorDate":"2026-01-01","frequency":"DAILY","intervalValue":1,"durationDays":1}
            """;
    private static final String TRADE = """
            {"title":"trade","anchorDate":"2026-01-01","frequency":"TRADING_DAILY","intervalValue":1,
             "marketCode":" sh ","dueTradeOffset":0}
            """;
    private final SeriesRepository repository = mock(SeriesRepository.class);
    private final TodoService todos = mock(TodoService.class);
    private final SeriesDefinitions definitions = new SeriesDefinitions(repository, todos);

    private static Write write(String base, String changes) {
        var node = (ObjectNode) JSON.readTree(base);
        node.setAll((ObjectNode) JSON.readTree(changes));
        return JSON.treeToValue(node, Write.class);
    }

    private void rejected(Write input, String key) {
        var error = assertThrows(BadRequestException.class, () -> definitions.normalize(input, null, false));
        assertEquals(key, error.getMessage());
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "{\"title\":null}", "{\"title\":\" \"}", "{\"frequency\":null}", "{\"intervalValue\":null}",
            "{\"intervalValue\":0}", "{\"anchorDate\":null}", "{\"anchorDate\":\"0999-12-31\"}",
            "{\"untilDate\":\"+10000-01-01\"}", "{\"untilDate\":\"2025-12-31\"}",
            "{\"frequency\":\"WEEKLY\"}", "{\"frequency\":\"WEEKLY\",\"weekdaysMask\":0}",
            "{\"frequency\":\"WEEKLY\",\"weekdaysMask\":128}", "{\"weekdaysMask\":1}",
            "{\"monthDayMode\":\"ANCHOR\"}", "{\"marketCode\":\"SH\"}", "{\"startTradeOffset\":0}",
            "{\"endTradeOffset\":0}", "{\"dueTradeOffset\":0}", "{\"durationDays\":null}",
            "{\"durationDays\":0}", "{\"priority\":\"UNKNOWN\"}"
    })
    void rejectsInvalidCalendarRules(String changes) {
        try (var access = mockStatic(TodoAccess.class)) {
            access.when(TodoAccess::viewer).thenReturn(7);
            rejected(write(DAILY, changes), "error.todo.series.rule");
            verifyNoInteractions(repository);
        }
    }

    @Test
    void rejectsMissingDefinitionAndExcessiveTextBeforeResolvingAssignee() {
        rejected(null, "error.todo.series.rule");
        rejected(write(DAILY, "{\"title\":\"" + "x".repeat(201) + "\"}"), "error.todo.series.rule");
        rejected(write(DAILY, "{\"description\":\"" + "x".repeat(10001) + "\"}"), "error.todo.series.rule");
        verifyNoInteractions(todos);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "{\"marketCode\":null}", "{\"intervalValue\":367}", "{\"durationDays\":1}", "{\"dueOffsetDays\":0}",
            "{\"startTradeOffset\":0}", "{\"endTradeOffset\":0}", "{\"dueTradeOffset\":null}",
            "{\"startTradeOffset\":2,\"endTradeOffset\":1}", "{\"startTradeOffset\":-367,\"endTradeOffset\":1}",
            "{\"startTradeOffset\":0,\"endTradeOffset\":367}", "{\"dueTradeOffset\":-2147483648}"
    })
    void rejectsTradingConflictsBeforeMarketLookup(String changes) {
        try (var access = mockStatic(TodoAccess.class)) {
            access.when(TodoAccess::viewer).thenReturn(7);
            rejected(write(TRADE, changes), "error.todo.series.rule");
            verifyNoInteractions(repository);
        }
    }

    @Test
    void resolvesMarketAndAllowsInclusiveTradingBounds() {
        try (var access = mockStatic(TodoAccess.class)) {
            access.when(TodoAccess::viewer).thenReturn(7);
            when(repository.activeMarket("SH")).thenReturn(null);
            rejected(write(TRADE, "{}"), "error.trading-calendar.market");
            when(repository.activeMarket("SH")).thenReturn(42L);
            var result = definitions.normalize(write(TRADE, """
                    {"intervalValue":366,"startTradeOffset":-366,"endTradeOffset":366,"dueTradeOffset":null}
                    """), null, true);
            assertEquals(42L, result.marketItemId());
            assertEquals("SH", result.write().marketCode());
            assertEquals(7, result.write().assigneeUserId());
        }
    }

    @Test
    void retainsAssigneeAndDimensionsUnlessExplicitlyReplaced() {
        try (var access = mockStatic(TodoAccess.class)) {
            access.when(TodoAccess::viewer).thenReturn(7);
            var previous = write(DAILY, """
                    {"assigneeUserId":8,"dimensions":{"5":9}}
                    """);
            var retained = definitions.normalize(write(DAILY, """
                    {"frequency":"YEARLY","description":" ","anchorDate":"1000-01-01","untilDate":"9999-12-31"}
                    """), previous, false).write();
            assertEquals("daily", retained.title());
            assertNull(retained.description());
            assertEquals(ANCHOR, retained.monthDayMode());
            assertEquals(8, retained.assigneeUserId());
            assertEquals(Map.of(5, 9L), retained.dimensions());
            verify(todos).requireActiveUser(8);
            var changed = definitions.normalize(write(DAILY, """
                    {"assigneeUserId":9,"frequency":"WEEKLY","weekdaysMask":127,"durationDays":null,
                     "dueOffsetDays":0,"description":"note","dimensions":{"1":12,"5":null}}
                    """), previous, true).write();
            assertEquals(Map.of(1, 12L), changed.dimensions());
            assertEquals("note", changed.description());
            verify(todos).requireActiveUser(9);
            access.verify(() -> TodoAccess.permit(anyString()), never());
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"{\"0\":1}", "{\"6\":1}", "{\"1\":0}"})
    void rejectsOutOfRangeDimensions(String dimensions) {
        try (var access = mockStatic(TodoAccess.class)) {
            access.when(TodoAccess::viewer).thenReturn(7);
            rejected(write(DAILY, "{\"dimensions\":" + dimensions + "}"), "error.todo.dimension.slot");
        }
    }
}
