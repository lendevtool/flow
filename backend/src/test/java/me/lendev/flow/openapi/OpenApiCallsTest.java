package me.lendev.flow.openapi;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import me.lendev.flow.openapi.mapper.OpenApiAccessMapper;
import me.lendev.flow.openapi.mapper.OpenApiAccessMapper.Call;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.dao.DataAccessResourceFailureException;

class OpenApiCallsTest {
    private static final Clock UTC = Clock.fixed(Instant.EPOCH, ZoneOffset.UTC);
    private static final Duration SECOND = Duration.ofSeconds(1);
    private final OpenApiAccessMapper mapper = mock(OpenApiAccessMapper.class);
    private final OpenApiProperties properties = new OpenApiProperties(true, "test", "http://localhost",
            1800, 60, 30, 30, Set.of());
    private final AtomicLong now = new AtomicLong();

    private OpenApiCalls calls(Duration shutdown) {
        var limits = new OpenApiCallProperties(10000, 500, SECOND, 8, Duration.ofMillis(500), shutdown);
        return new OpenApiCalls(mapper, properties, limits, UTC, now::get);
    }

    private void enqueue(OpenApiCalls calls, int count) {
        for (int i = 0; i < count; i++) {
            var context = calls.start("test-" + i, "127.0.0.1");
            context.application(1, "app");
            calls.finish(context, 200);
        }
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 1, 500, 501, 4001, 10000, 10001})
    void boundedFlushThenDrainAllOnShutdown(int size) {
        var calls = calls(SECOND);
        when(mapper.insertCalls(anyList())).thenAnswer(invocation -> {
            List<Call> batch = invocation.getArgument(0);
            assertTrue(batch.size() <= 500);
            assertEquals(LocalDateTime.of(1970, 1, 1, 0, 0), batch.getFirst().occurredAt());
            return batch.size();
        });
        enqueue(calls, size);
        now.addAndGet(SECOND.toNanos());
        calls.flush();
        int accepted = Math.min(size, 10000);
        var stats = calls.stats();
        assertEquals(accepted, stats.accepted());
        assertEquals(size - accepted, stats.full());
        assertEquals(Math.min(4000, size), stats.written());
        assertEquals(accepted - stats.written(), stats.queued());
        assertEquals(size > 4000 ? 1000 : 0, stats.oldestWaitMs());
        calls.shutdown();
        enqueue(calls, 1);
        calls.shutdown();
        calls.flush();
        assertEquals(accepted, calls.stats().written());
        assertEquals(size - accepted, calls.stats().full());
        assertEquals(1, calls.stats().late());
        assertEquals(0, calls.stats().queued());
        verify(mapper, times((accepted + 499) / 500)).insertCalls(anyList());
    }

    @Test
    void failedBatchIsUnconfirmedAndNeverReplayed() {
        var calls = calls(SECOND);
        enqueue(calls, 1001);
        when(mapper.insertCalls(anyList())).thenReturn(500).thenThrow(new DataAccessResourceFailureException("test"))
                .thenAnswer(invocation -> {
                    List<Call> batch = invocation.getArgument(0);
                    assertEquals("test-1000", batch.getFirst().requestId());
                    return batch.size();
                });
        calls.flush();
        assertEquals(500, calls.stats().unconfirmed());
        assertEquals(1, calls.stats().queued());
        calls.flush();
        assertEquals(501, calls.stats().written());
        assertEquals(500, calls.stats().unconfirmed());
    }

    @Test
    void neitherBudgetStartsAnotherBatchAfterDeadline() {
        var calls = calls(SECOND);
        enqueue(calls, 2000);
        when(mapper.insertCalls(anyList())).thenAnswer(invocation -> {
            now.addAndGet(SECOND.toNanos());
            return 500;
        });
        calls.flush();
        assertEquals(1500, calls.stats().queued());
        calls.shutdown();
        assertEquals(1000, calls.stats().timedOutQueued());
        assertEquals(0, calls.stats().timedOutInFlight());
    }

    @Test
    void blockedConsumerDoesNotBlockAdmissionAndIsNeverDuplicated() throws Exception {
        var calls = new OpenApiCalls(mapper, properties,
                new OpenApiCallProperties(10000, 500, SECOND, 8, SECOND, Duration.ofMillis(50)), UTC);
        var started = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        when(mapper.insertCalls(anyList())).thenAnswer(invocation -> {
            started.countDown();
            assertTrue(release.await(5, TimeUnit.SECONDS));
            return 500;
        });
        enqueue(calls, 500);
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var active = pool.submit(calls::flush);
            try {
                assertTrue(started.await(3, TimeUnit.SECONDS));
                pool.submit(() -> enqueue(calls, 1)).get(1, TimeUnit.SECONDS);
                calls.flush();
                pool.submit(calls::shutdown).get(2, TimeUnit.SECONDS);
                assertEquals(500, calls.stats().timedOutInFlight());
                assertEquals(1, calls.stats().timedOutQueued());
            } finally {
                release.countDown();
            }
            active.get(2, TimeUnit.SECONDS);
        }
        assertEquals(500, calls.stats().written());
        assertEquals(1, calls.stats().queued());
        verify(mapper).insertCalls(anyList());
    }

    @Test
    void shutdownDoesNotReplayAnAmbiguousWriteOrDeleteHistoryAfterClosing() {
        var calls = calls(SECOND);
        enqueue(calls, 501);
        when(mapper.insertCalls(anyList())).thenReturn(0);
        calls.shutdown();
        calls.flush();
        calls.removeExpired();
        assertEquals(500, calls.stats().unconfirmed());
        assertEquals(1, calls.stats().queued());
        verify(mapper).insertCalls(anyList());
        verifyNoMoreInteractions(mapper);
    }

    @Test
    void contextCloseDrainsBeyondNormalBatchLimit() {
        var calls = calls(SECOND);
        when(mapper.insertCalls(anyList())).thenReturn(500);
        try (var context = new AnnotationConfigApplicationContext()) {
            context.registerBean(OpenApiCalls.class, () -> calls);
            context.refresh();
            enqueue(calls, 5000);
        }
        assertEquals(5000, calls.stats().written());
    }

    @Test
    void rejectsInvalidConfigurationAndKeepsRetentionBatchIndependent() {
        assertThrows(IllegalArgumentException.class, () -> new OpenApiCallProperties(1, 2, SECOND, 1, SECOND, SECOND));
        assertThrows(IllegalArgumentException.class, () -> new OpenApiCallProperties(1, 1, SECOND, 0, SECOND, SECOND));
        assertThrows(IllegalArgumentException.class, () -> new OpenApiCallProperties(1, 1, SECOND, 1, Duration.ZERO, SECOND));
        var calls = new OpenApiCalls(mapper, properties, new OpenApiCallProperties(1, 1, SECOND, 1, SECOND, SECOND), UTC);
        calls.removeExpired();
        verify(mapper).expiredCalls(LocalDateTime.of(1970, 1, 1, 0, 0).minusDays(30), 500);
    }
}
