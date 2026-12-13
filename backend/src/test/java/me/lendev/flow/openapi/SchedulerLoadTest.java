package me.lendev.flow.openapi;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import me.lendev.flow.audit.AuditConfiguration;
import me.lendev.flow.audit.AuditProperties;
import me.lendev.flow.audit.AuditWorker;
import me.lendev.flow.audit.store.AuditStore;
import me.lendev.flow.openapi.mapper.OpenApiAccessMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.scheduling.annotation.Scheduled;

/**
 * 比较维护阻塞下的审计调度，以及固定批量写入替身下的统计刷新和停机排空。
 */
@EnabledIfSystemProperty(named = "flow.load.enabled", matches = "true")
class SchedulerLoadTest {
    private static final boolean REFERENCE = Boolean.getBoolean("flow.load.reference");

    @Test
    void pollDuringMaintenance() throws ClassNotFoundException {
        var runner = new ApplicationContextRunner()
                .withUserConfiguration(AuditConfiguration.class, AuditProperties.class, AuditWorker.class)
                .withPropertyValues("flow.scheduling.maintenance-threads=1", "audit.poll-interval-ms=100");
        if (!REFERENCE) {
            runner = runner.withUserConfiguration(Class.forName("me.lendev.flow.common.scheduling.SchedulingConfiguration"));
        }
        for (int round = 0; round <= 3; round++) {
            var maintenance = new Maintenance();
            var store = mock(AuditStore.class);
            when(store.due()).thenAnswer(invocation -> {
                maintenance.recordPoll();
                return List.of();
            });
            int sample = round;
            runner.withBean(AuditStore.class, () -> store).withBean(Maintenance.class, () -> maintenance)
                    .run(context -> {
                        assertNull(context.getStartupFailure());
                        maintenance.measure(sample);
                    });
        }
    }

    static class Maintenance {
        private final CountDownLatch entered = new CountDownLatch(1);
        private final CountDownLatch release = new CountDownLatch(1);
        private final CountDownLatch resumed = new CountDownLatch(1);
        private final AtomicInteger polls = new AtomicInteger();
        private final AtomicLong first = new AtomicLong();
        private volatile long start;

        @Scheduled(scheduler = "maintenanceScheduler", fixedDelay = 60000)
        void block() throws InterruptedException {
            start = System.nanoTime();
            entered.countDown();
            release.await(10, TimeUnit.SECONDS);
        }

        void recordPoll() {
            if (start == 0) return;
            first.compareAndSet(0, System.nanoTime());
            if (release.getCount() == 0) resumed.countDown();
            else polls.incrementAndGet();
        }

        void measure(int round) throws InterruptedException {
            long blocked;
            try {
                assertTrue(entered.await(5, TimeUnit.SECONDS));
                // 固定观察窗口，不以等待时间推断任务是否恢复。
                assertFalse(release.await(500, TimeUnit.MILLISECONDS));
                blocked = System.nanoTime() - start;
            } finally {
                release.countDown();
            }
            assertTrue(resumed.await(5, TimeUnit.SECONDS));
            assertEquals(REFERENCE, polls.get() == 0);
            System.out.printf(Locale.ROOT, "POLL_LOAD round=%d blockedMs=%.3f polls=%d firstMs=%.3f%n",
                    round, blocked / 1e6, polls.get(), (first.get() - start) / 1e6);
        }
    }

    @Test
    void flushAndShutdown() {
        for (int round = 0; round <= 3; round++) {
            var mapper = mock(OpenApiAccessMapper.class);
            var written = new AtomicInteger();
            when(mapper.insertCalls(anyList())).thenAnswer(invocation -> {
                List<?> rows = invocation.getArgument(0);
                assertTrue(rows.size() <= 500);
                written.addAndGet(rows.size());
                return rows.size();
            });
            var properties = new OpenApiProperties(true, "test", "http://localhost", 1800, 60, 30, 30, Set.of());
            var limits = new OpenApiCallProperties(10000, 500, Duration.ofSeconds(1), 8, Duration.ofMillis(500), Duration.ofSeconds(5));
            var calls = new OpenApiCalls(mapper, properties, limits, Clock.systemUTC());
            calls.flush();
            verifyNoInteractions(mapper);
            long start = System.nanoTime();
            for (int i = 0; i < 10001; i++) {
                var context = calls.start("test-" + i, "127.0.0.1");
                context.application(1, "app");
                calls.finish(context, 200);
            }
            long beforeFlush = System.nanoTime();
            calls.flush();
            long beforeShutdown = System.nanoTime();
            int flushed = written.get();
            calls.shutdown();
            long finished = System.nanoTime();
            assertEquals(REFERENCE ? 500 : 4000, flushed);
            assertEquals(REFERENCE ? 1000 : 10000, written.get());
            System.out.printf(Locale.ROOT, "QUEUE_LOAD round=%d submitMs=%.3f flushMs=%.3f flushed=%d shutdownMs=%.3f written=%d%n",
                    round, (beforeFlush - start) / 1e6, (beforeShutdown - beforeFlush) / 1e6, flushed,
                    (finished - beforeShutdown) / 1e6, written.get());
        }
    }
}
