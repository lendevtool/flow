package me.lendev.flow.workbench.series;

import static org.junit.jupiter.api.Assertions.assertEquals;

import me.lendev.flow.audit.AuditSystemContext;
import me.lendev.flow.support.ApiTestBase;
import me.lendev.flow.support.ConcurrentPair;
import me.lendev.flow.support.MysqlSandbox;
import me.lendev.flow.workbench.todo.TodoSchedule;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 同一条到期规则由两个独立事务驱动，每轮只允许一个待办落库。
 */
@EnabledIfEnvironmentVariable(named = "RUN_FLOW_OPTIMIZATION_IT", matches = "true")
@ContextConfiguration(initializers = MysqlSandbox.class)
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class MysqlSeriesIT extends ApiTestBase {
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private TodoSchedule schedule;
    @Autowired
    private SeriesService series;

    @Test
    void concurrentGeneratorsKeepOneOccurrence() throws Exception {
        var token = loginAsAdmin();
        var today = schedule.today();
        int rounds = MysqlSandbox.rounds();
        for (int i = 0; i <= rounds; i++) {
            var input = map("title", "并发规则 " + i, "frequency", "DAILY", "intervalValue", 1,
                    "anchorDate", today, "untilDate", today, "dueOffsetDays", 0);
            long id = data(postJson("/workbench/todo-series", token, input)).path("id").asLong();
            if (i == 0) {
                generate(id);
            } else {
                ConcurrentPair.run(() -> generate(id), () -> generate(id));
            }
            assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM wb_todo WHERE seriesId=? AND occurrenceDate=?",
                    Integer.class, id, today), "轮次 " + i);
        }
        System.out.printf("SERIES_RACE rounds=%d%n", rounds);
    }

    private boolean generate(long id) {
        try (var ignored = AuditSystemContext.open("周期规则测试")) {
            series.generate(id);
            return true;
        }
    }
}
