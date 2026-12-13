package me.lendev.flow.common.scheduling;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import me.lendev.flow.audit.AuditConfiguration;
import me.lendev.flow.audit.AuditProperties;
import me.lendev.flow.audit.AuditWorker;
import me.lendev.flow.audit.store.AuditStore;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.scheduling.annotation.Scheduled;

/**
 * 使用真实的 Spring 调度注册机制，确认维护池被占满时其余三类任务仍独立运行。
 */
class SchedulingIsolationTest {
    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withUserConfiguration(AuditConfiguration.class, SchedulingConfiguration.class);

    @Test
    void maintenanceDoesNotStarveOtherSchedulers() {
        var probe = new Probe();
        var store = mock(AuditStore.class);
        doAnswer(invocation -> {
            probe.tick();
            return null;
        }).when(store).recoverExpired();
        runner.withPropertyValues("flow.scheduling.maintenance-threads=1", "flow.scheduling.open-api-threads=1",
                        "audit.poll-interval-ms=100")
                .withUserConfiguration(AuditProperties.class, AuditWorker.class)
                .withBean(AuditStore.class, () -> store)
                .withBean(Probe.class, () -> probe).run(context -> {
                    assertNull(context.getStartupFailure());
                    try {
                        assertTrue(probe.progress.await(5, TimeUnit.SECONDS));
                        assertEquals(Set.of("flow-audit-1", "flow-business-1", "flow-open-api-1"), probe.threads);
                        assertTrue(probe.maintenance.startsWith("flow-maintenance-"));
                    } finally {
                        probe.release.countDown();
                    }
                });
    }

    @Test
    void disabledWorkersDoNotWriteOrRegisterConditionalJobs() throws ClassNotFoundException {
        var store = mock(AuditStore.class);
        var series = Class.forName("me.lendev.flow.workbench.series.SeriesWorker");
        var maintenance = Class.forName("me.lendev.flow.docgen.DocumentGenerationMaintenance");
        runner.withPropertyValues("audit.worker-enabled=false", "workbench.todo-series.worker-enabled=false",
                        "document.generation.maintenance-enabled=false")
                .withUserConfiguration(AuditProperties.class, AuditWorker.class, series, maintenance)
                .withBean(AuditStore.class, () -> store).run(context -> {
                    context.getBean(AuditWorker.class).poll();
                    verifyNoInteractions(store);
                    assertTrue(context.getBeansOfType(series).isEmpty());
                    assertTrue(context.getBeansOfType(maintenance).isEmpty());
                });
    }

    @Test
    void invalidPoolSizePreventsStartup() {
        runner.withPropertyValues("flow.scheduling.open-api-threads=0").run(context ->
                assertNotNull(context.getStartupFailure()));
    }

    static class Probe {
        final CountDownLatch release = new CountDownLatch(1);
        final CountDownLatch progress = new CountDownLatch(3);
        final Set<String> threads = ConcurrentHashMap.newKeySet();
        volatile String maintenance;

        @Scheduled(scheduler = "maintenanceScheduler", fixedDelay = 60000)
        void block() throws InterruptedException {
            maintenance = Thread.currentThread().getName();
            release.await(10, TimeUnit.SECONDS);
        }

        @Scheduled(scheduler = "businessScheduler", fixedDelay = 10)
        @Scheduled(scheduler = "openApiScheduler", fixedDelay = 10)
        void tick() {
            if (maintenance != null && release.getCount() > 0 && threads.add(Thread.currentThread().getName()))
                progress.countDown();
        }
    }
}
