package me.lendev.flow.workbench.todo;

import static org.junit.jupiter.api.Assertions.*;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import me.lendev.flow.support.ApiTestBase;
import me.lendev.flow.support.MysqlLockRace;
import me.lendev.flow.support.MysqlSandbox;
import me.lendev.flow.workbench.todo.TodoModels.Status;
import me.lendev.flow.workbench.todo.TodoModels.Todo;
import me.lendev.flow.workbench.todo.TodoModels.Write;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 验证流程父事务并发关闭、分派同一节点时对最新状态的检查。
 */
@EnabledIfEnvironmentVariable(named = "RUN_FLOW_OPTIMIZATION_IT", matches = "true")
@ContextConfiguration(initializers = MysqlSandbox.class)
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class MysqlTodoIT extends ApiTestBase {
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private TransactionTemplate transactions;
    @Autowired
    private TodoService todos;

    @Test
    void bothLockOrdersMatchSerialCommands() throws Exception {
        String token = loginAsAdmin();
        data(postJson("/user", token, map("username", "node_assignee", "roleIds", List.of(2))));
        int assignee = jdbc.queryForObject("SELECT id FROM `user` WHERE username=?", Integer.class, "node_assignee");
        assertNotEquals(1, assignee);
        int rounds = MysqlSandbox.rounds();
        for (int i = 0; i <= rounds; i++) {
            for (boolean closeFirst : List.of(true, false)) {
                try {
                    checkOrder(i, closeFirst, assignee);
                } catch (Exception | AssertionError failure) {
                    throw new AssertionError("待办轮次=" + i + " 先关闭=" + closeFirst, failure);
                }
            }
        }
        System.out.printf("TODO_LOCK closeFirst=%d assignFirst=%d controls=2%n", rounds, rounds);
    }

    private void checkOrder(int round, boolean closeFirst, int assignee) throws Exception {
        long flow = 10000L + 2L * round + (closeFirst ? 0 : 1);
        String key = "node-" + flow;
        var request = new Write(key, "节点", null, 1, "NORMAL", "FIXED", null, null, LocalDate.of(2099, 12, 31),
                null, null, null, null, null, Map.of(), null, null);
        Todo before = transactions.execute(tx -> todos.createFlowNode(flow, key, 1, "Admin", request));
        assertNotNull(before);
        long id = before.id();
        Runnable close = () -> transactions.executeWithoutResult(tx ->
                todos.closeFlowNode(flow, key, id, Status.DONE, 1, ""));
        Runnable assign = () -> transactions.executeWithoutResult(tx -> todos.assignFlowNode(flow, key, id, assignee));
        Runnable first = closeFirst ? close : assign;
        Runnable second = closeFirst ? () -> assertThrows(TodoConflictException.class, assign::run) : close;
        if (round == 0) {
            first.run();
            second.run();
        } else {
            new MysqlLockRace(transactions, jdbc).run("wb_todo", first::run, second::run);
        }
        Todo saved = transactions.execute(tx -> todos.readFlowNode(flow, key, id));
        assertNotNull(saved);
        assertEquals(Status.DONE, saved.status());
        assertNotNull(saved.closedAt());
        assertEquals(closeFirst ? 1 : assignee, saved.assigneeUserId());
        assertEquals(before.version() + (closeFirst ? 1 : 2), saved.version());
        assertEquals(before.businessId(), saved.businessId());
        assertEquals(key, saved.requestKey());
        close.run();
        assertEquals(saved, transactions.execute(tx -> todos.readFlowNode(flow, key, id)));
    }
}
