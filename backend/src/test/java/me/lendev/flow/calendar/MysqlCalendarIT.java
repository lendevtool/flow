package me.lendev.flow.calendar;

import static org.junit.jupiter.api.Assertions.*;

import java.sql.SQLException;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import me.lendev.flow.calendar.TradingCalendarModels.Source;
import me.lendev.flow.calendar.TradingCalendarRepository.Delta;
import me.lendev.flow.calendar.TradingCalendarRepository.Values;
import me.lendev.flow.support.ApiTestBase;
import me.lendev.flow.support.MysqlLockRace;
import me.lendev.flow.support.MysqlSandbox;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.NestedExceptionUtils;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 复验市场锁后的预览指纹检查、提交审计和混合批处理回滚。
 */
@EnabledIfEnvironmentVariable(named = "RUN_FLOW_OPTIMIZATION_IT", matches = "true")
@ContextConfiguration(initializers = MysqlSandbox.class)
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class MysqlCalendarIT extends ApiTestBase {
    private static final String BATCH = "/trading-calendar/batch/";
    private static final LocalDate START = LocalDate.of(2090, 1, 1);
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private TransactionTemplate transactions;
    @Autowired
    private TradingCalendarService calendar;
    @Autowired
    private TradingCalendarRepository repository;

    @Test
    void waitingWriterRechecksTheCommittedCalendarBeforeApplying() throws Exception {
        var token = loginAsAdmin();
        int rounds = MysqlSandbox.rounds();
        for (int i = 0; i <= rounds; i++) {
            for (boolean trading : List.of(true, false)) {
                var date = START.plusDays(2L * i + (trading ? 0 : 1));
                try {
                    checkOrder(token, date, trading, i == 0);
                } catch (Exception | AssertionError failure) {
                    throw new AssertionError("日历轮次=" + i + " 日期=" + date + " 先交易=" + trading, failure);
                }
            }
        }
        System.out.printf("CALENDAR_LOCK tradingFirst=%d holidayFirst=%d controls=2%n", rounds, rounds);
    }

    private void checkOrder(String token, LocalDate date, boolean trading, boolean serial) throws Exception {
        var first = preview(token, date, trading);
        var stale = preview(token, date, !trading);
        long cursor = jdbc.queryForObject("SELECT COALESCE(MAX(id),0) FROM sys_audit_outbox", Long.class);
        if (serial) {
            data(postJson(BATCH + "apply", token, first));
            body(postJson(BATCH + "apply", token, stale), 409);
        } else {
            new MysqlLockRace(transactions, jdbc).run("sys_param_group",
                    () -> data(postJson(BATCH + "apply", token, first)),
                    () -> body(postJson(BATCH + "apply", token, stale), 409));
        }
        var day = calendar.status("CN", date);
        assertEquals(trading, day.isTradingDay());
        assertEquals(trading ? null : "休市", day.holidayName());
        var events = jdbc.queryForList("""
                SELECT payload FROM sys_audit_outbox
                WHERE operationCode='system.trading-calendar.batch' AND id>?
                """, String.class, cursor).stream().map(json -> objectMapper.readTree(json)).toList();
        assertEquals(List.of("FAILURE", "SUCCESS"), events.stream()
                .map(e -> e.path("result").asString()).sorted().toList());
        var conflict = events.stream().filter(e -> "FAILURE".equals(e.path("result").asString())).findFirst().orElseThrow();
        assertEquals("CONFLICT", conflict.path("errorCode").asString());
        if (serial) {
            data(postJson(BATCH + "apply", token, preview(token, date, !trading)));
            assertEquals(!trading, calendar.status("CN", date).isTradingDay());
        }
    }

    private Map<String, Object> preview(String token, LocalDate date, boolean trading) throws Exception {
        var request = map("marketCodes", List.of("CN"), "dates", List.of(date.toString()),
                "isTradingDay", trading, "holidayMode", trading ? "KEEP" : "SET", "holidayName", trading ? null : "休市");
        var result = data(postJson(BATCH + "preview", token, request));
        assertTrue(result.path("errors").isEmpty());
        request.put("fingerprint", result.path("fingerprint").asString());
        return request;
    }

    @Test
    void rejectedUpdateRollsBackEarlierInsertInSameBatch() {
        var market = repository.markets().stream().filter(m -> "CN".equals(m.market().code())).findFirst().orElseThrow();
        var date = START.minusDays(2);
        var initial = new Values(true, null, Source.INIT, null);
        transactions.executeWithoutResult(tx -> repository.apply(List.of(new Delta(market, date, null, initial)), 1));
        var before = repository.selected(market.id(), List.of(date), false).getFirst();
        var mixed = List.of(new Delta(market, date.plusDays(1), null, initial),
                new Delta(market, date, before, new Values(false, "X".repeat(101), Source.MANUAL, null)));
        var failure = assertThrows(RuntimeException.class,
                () -> transactions.executeWithoutResult(tx -> repository.apply(mixed, 1)));
        var sql = assertInstanceOf(SQLException.class, NestedExceptionUtils.getMostSpecificCause(failure));
        assertEquals(1406, sql.getErrorCode());
        assertEquals(List.of(before), repository.range(market.id(), date, date.plusDays(1), true));
    }
}
