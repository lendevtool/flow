package me.lendev.flow.workbench.todo;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.time.Clock;
import java.time.LocalDate;
import java.util.Map;
import java.util.Set;

import me.lendev.flow.calendar.TradingCalendarService;
import me.lendev.flow.common.exception.BadRequestException;
import me.lendev.flow.workbench.todo.TodoModels.Dates;
import me.lendev.flow.workbench.todo.TodoModels.SchedulePreview;
import me.lendev.flow.workbench.todo.TodoModels.Write;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.json.JsonMapper;

/**
 * 使用实际写入模型验证排期模式互斥、日期约束及交易预览确认。
 */
class TodoScheduleTest {
    private static final JsonMapper JSON = new JsonMapper();
    private static final LocalDate BASE = LocalDate.of(2026, 12, 11);
    private final TradingCalendarService calendar = mock(TradingCalendarService.class);
    private final TodoSchedule schedule = new TodoSchedule(calendar, Clock.systemUTC());

    @ParameterizedTest
    @ValueSource(strings = {
            "{\"marketCode\":\"SH\"}", "{\"tradeBaseDate\":\"2026-12-11\"}",
            "{\"startTradeOffset\":0}", "{\"endTradeOffset\":0}", "{\"dueTradeOffset\":0}",
            "{\"dueDate\":\"2026-12-11\"}", "{\"scheduleMode\":\"FIXED\"}",
            "{\"scheduleMode\":\"FIXED\",\"startDate\":\"2026-12-11\"}",
            "{\"scheduleMode\":\"FIXED\",\"endDate\":\"2026-12-11\"}",
            "{\"scheduleMode\":\"FIXED\",\"startDate\":\"2026-12-11\",\"endDate\":\"2026-12-10\"}",
            "{\"scheduleMode\":\"FIXED\",\"dueDate\":\"0999-12-31\"}",
            "{\"scheduleMode\":\"FIXED\",\"dueDate\":\"+10000-01-01\"}",
            "{\"scheduleMode\":\"TRADING\",\"dueDate\":\"2026-12-11\"}",
            "{\"scheduleMode\":\"TRADING\",\"tradeBaseDate\":\"2026-12-11\",\"dueTradeOffset\":1}",
            "{\"scheduleMode\":\"TRADING\",\"marketCode\":\"SH\",\"dueTradeOffset\":1}",
            "{\"scheduleMode\":\"TRADING\",\"marketCode\":\"SH\",\"tradeBaseDate\":\"2026-12-11\"}",
            "{\"scheduleMode\":\"TRADING\",\"marketCode\":\"SH\",\"tradeBaseDate\":\"2026-12-11\",\"startTradeOffset\":0}",
            "{\"scheduleMode\":\"TRADING\",\"marketCode\":\"SH\",\"tradeBaseDate\":\"2026-12-11\",\"endTradeOffset\":0}"
    })
    void invalidCombinationsFailBeforeCalendarLookup(String input) {
        var write = JSON.readValue(input, Write.class);
        var error = assertThrows(BadRequestException.class, () -> schedule.resolve(write));
        assertEquals("error.todo.schedule", error.getMessage());
        verifyNoInteractions(calendar);
    }

    @Test
    void fixedDatesHaveNoTradingCoverage() {
        var input = JSON.readValue("""
                {"scheduleMode":"FIXED","startDate":"1000-01-01","endDate":"9999-12-31"}
                """, Write.class);
        assertEquals(new SchedulePreview(input.startDate(), input.endDate(), null, null, null), schedule.preview(input));
        verifyNoInteractions(calendar);
    }

    @Test
    void previewUsesOneSnapshotAndConfirmationRejectsSubsequentCalendarChange() {
        var input = JSON.readValue("""
                {"scheduleMode":"TRADING","marketCode":"SH","tradeBaseDate":"2026-12-11",
                 "startTradeOffset":-1,"endTradeOffset":1,"dueTradeOffset":1}
                """, Write.class);
        var start = BASE.minusDays(1);
        var end = BASE.plusDays(3);
        var first = new TradingCalendarService.ScheduleOffsets(1, Map.of(-1, start, 1, end));
        var changed = new TradingCalendarService.ScheduleOffsets(1, Map.of(-1, start, 1, end.plusDays(1)));
        when(calendar.scheduleOffsets("SH", BASE, Set.of(-1, 1))).thenReturn(first, changed);
        assertEquals(new SchedulePreview(start, end, end, start, end), schedule.preview(input));
        var confirmed = new Write(null, "确认", null, 7, null, "TRADING", null, null, null,
                "SH", BASE, -1, 1, 1, Map.of(), new Dates(start, end, end), 2L);
        var conflict = assertThrows(TodoConflictException.class, () -> schedule.resolve(confirmed));
        assertEquals("error.todo.schedule-changed", conflict.getMessage());
        verify(calendar, times(2)).scheduleOffsets("SH", BASE, Set.of(-1, 1));
    }
}
