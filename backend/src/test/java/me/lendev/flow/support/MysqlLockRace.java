package me.lendev.flow.support;

import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.*;

import java.time.Duration;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.function.Executable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 在一次性 MySQL 上用真实行锁等待确定提交顺序。调用者必须在事务外。
 */
public record MysqlLockRace(TransactionTemplate transactions, JdbcTemplate jdbc) {
    private static final String BLOCKED = """
            SELECT EXISTS (
                SELECT 1 FROM performance_schema.data_lock_waits w
                JOIN performance_schema.data_locks l ON l.ENGINE=w.ENGINE
                    AND l.ENGINE_LOCK_ID=w.REQUESTING_ENGINE_LOCK_ID
                WHERE w.BLOCKING_THREAD_ID=PS_CURRENT_THREAD_ID()
                    AND w.REQUESTING_THREAD_ID<>w.BLOCKING_THREAD_ID
                    AND l.OBJECT_SCHEMA=DATABASE() AND l.OBJECT_NAME=?
                    AND l.LOCK_TYPE='RECORD' AND l.LOCK_STATUS='WAITING'
            )
            """;

    /**
     * 首条命令持锁至另一连接在目标表阻塞。父事务提交或回滚后才能等待工作线程退出。
     */
    public void run(String table, Executable first, Executable second) throws Exception {
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var pending = transactions.execute(status -> {
                assertTrue(status.isNewTransaction());
                assertDoesNotThrow(first);
                var worker = executor.submit(() -> assertDoesNotThrow(second));
                await().alias("等待行锁 " + table).pollInSameThread()
                        .pollDelay(Duration.ZERO).pollInterval(Duration.ofMillis(3))
                        .atMost(Duration.ofSeconds(8)).until(() -> {
                            if (worker.isDone()) {
                                worker.get();
                                fail("第二条命令没有等待目标行锁 " + table);
                            }
                            return jdbc.queryForObject(BLOCKED, Boolean.class, table);
                        });
                return worker;
            });
            assertNotNull(pending);
            pending.get(15, TimeUnit.SECONDS);
        }
    }
}
