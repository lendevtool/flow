package me.lendev.flow.openapi;

import jakarta.annotation.PreDestroy;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.LongSupplier;

import lombok.extern.slf4j.Slf4j;
import me.lendev.flow.openapi.mapper.OpenApiAccessMapper;
import me.lendev.flow.openapi.mapper.OpenApiAccessMapper.Call;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 已识别应用的尽力写入统计。请求线程只负责入队，不等待数据库写入。
 */
@Slf4j
@Component
class OpenApiCalls {
    private static final int CLEANUP_BATCH_SIZE = 500;
    private final OpenApiAccessMapper mapper;
    private final OpenApiProperties properties;
    private final OpenApiCallProperties limits;
    private final Clock clock;
    private final LongSupplier nanos;
    private final ArrayBlockingQueue<Pending> queue;
    private final Object admission = new Object();
    private final ReentrantLock consumer = new ReentrantLock();
    private volatile boolean closed;
    private volatile int inFlight;
    private volatile int timedOutQueued;
    private volatile int timedOutInFlight;
    private final AtomicLong accepted = new AtomicLong();
    private final AtomicLong full = new AtomicLong();
    private final AtomicLong fullSinceFlush = new AtomicLong();
    private final AtomicLong written = new AtomicLong();
    private final AtomicLong unconfirmed = new AtomicLong();
    private final AtomicLong late = new AtomicLong();

    private record Pending(Call call, long enqueued) {
    }

    /**
     * 退出超时的两项为当时快照，不能与之后可能完成的在途写入重复相加。
     */
    record Stats(long accepted, long full, long written, long unconfirmed, long late, int queued, int inFlight,
                 int timedOutQueued, int timedOutInFlight, long oldestWaitMs) {
    }

    @Autowired
    OpenApiCalls(OpenApiAccessMapper mapper, OpenApiProperties properties, OpenApiCallProperties limits, Clock clock) {
        this(mapper, properties, limits, clock, System::nanoTime);
    }

    OpenApiCalls(OpenApiAccessMapper mapper, OpenApiProperties properties, OpenApiCallProperties limits,
                 Clock clock, LongSupplier nanos) {
        this.mapper = mapper;
        this.properties = properties;
        this.limits = limits;
        this.clock = clock;
        this.nanos = nanos;
        this.queue = new ArrayBlockingQueue<>(limits.capacity());
    }

    Context start(String requestId, String sourceIp) {
        return new Context(requestId, sourceIp, LocalDateTime.now(clock), nanos.getAsLong());
    }

    void finish(Context context, int status) {
        if (context.clientId == null) return;
        long now = nanos.getAsLong();
        var call = new Call(context.requestId, context.appId, context.clientId, context.endpointId, context.endpointCode,
                context.occurredAt, TimeUnit.NANOSECONDS.toMillis(now - context.started), status, context.errorCode, context.sourceIp);
        synchronized (admission) {
            if (closed) {
                late.incrementAndGet();
            } else if (queue.offer(new Pending(call, now))) {
                accepted.incrementAndGet();
            } else {
                full.incrementAndGet();
                fullSinceFlush.incrementAndGet();
            }
        }
    }

    Stats stats() {
        var first = queue.peek();
        long age = first == null ? 0 : TimeUnit.NANOSECONDS.toMillis(nanos.getAsLong() - first.enqueued());
        return new Stats(accepted.get(), full.get(), written.get(), unconfirmed.get(), late.get(), queue.size(),
                inFlight, timedOutQueued, timedOutInFlight, age);
    }

    /**
     * 固定延迟轮询。并发触发时直接跳过，单轮受批数和时间双重限制。
     */
    @Scheduled(scheduler = "openApiScheduler", fixedDelayString = "${flow.open-api.calls.flush-delay:1s}")
    void flush() {
        if (closed || !consumer.tryLock()) return;
        try {
            if (!closed) {
                long start = nanos.getAsLong();
                int batches = drain(start, limits.flushBudget().toNanos(), false);
                if (batches > 0) {
                    log.debug("开放 API 调用统计刷新，batches={} elapsedMs={} stats={}", batches, elapsedMs(start), stats());
                }
                warnFull();
            }
        } finally {
            consumer.unlock();
        }
    }

    private int drain(long start, long budget, boolean stopping) {
        int batches = 0;
        while (!queue.isEmpty() && (stopping || (!closed && batches < limits.maxBatches()))
                && nanos.getAsLong() - start < budget) {
            var pending = new ArrayList<Pending>(limits.batchSize());
            queue.drainTo(pending, limits.batchSize());
            inFlight = pending.size();
            batches++;
            try {
                if (!write(pending.stream().map(Pending::call).toList())) break;
            } finally {
                inFlight = 0;
            }
        }
        return batches;
    }

    /**
     * 提交结果不明时不重放，以免重复记账。未取出的批次留给下轮。
     */
    private boolean write(List<Call> batch) {
        try {
            if (mapper.insertCalls(batch) == batch.size()) {
                written.addAndGet(batch.size());
                return true;
            }
            log.warn("开放 API 调用统计写入行数异常，batchSize={}", batch.size());
        } catch (RuntimeException failure) {
            log.warn("开放 API 调用统计写入未确认，environment={} batchSize={} firstRequestId={} errorType={}",
                    properties.environment(), batch.size(), batch.getFirst().requestId(), failure.getClass().getSimpleName());
        }
        unconfirmed.addAndGet(batch.size());
        return false;
    }

    private void warnFull() {
        long rejected = fullSinceFlush.getAndSet(0);
        if (rejected > 0) {
            log.warn("开放 API 调用统计队列已满，environment={} rejected={} stats={}", properties.environment(), rejected, stats());
        }
    }

    /**
     * 关闭入口后与定时刷新共用消费者。等待、逐批排空共享预算，已发起的 JDBC 操作由驱动超时控制。
     */
    @PreDestroy
    void shutdown() {
        synchronized (admission) {
            if (closed) return;
            closed = true;
        }
        long start = nanos.getAsLong();
        long budget = limits.shutdownBudget().toNanos();
        long before = unconfirmed.get();
        boolean acquired = false;
        try {
            acquired = consumer.tryLock(budget, TimeUnit.NANOSECONDS);
            if (acquired) drain(start, budget, true);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        } finally {
            if (acquired) consumer.unlock();
            warnFull();
            if (!acquired || nanos.getAsLong() - start >= budget) {
                timedOutQueued = queue.size();
                timedOutInFlight = inFlight;
                log.warn("开放 API 调用统计退出等待中断或超时，elapsedMs={} stats={}", elapsedMs(start), stats());
            } else if (!queue.isEmpty() || unconfirmed.get() > before) {
                log.warn("开放 API 调用统计退出写入未确认，elapsedMs={} stats={}", elapsedMs(start), stats());
            } else {
                log.info("开放 API 调用统计已排空，elapsedMs={} stats={}", elapsedMs(start), stats());
            }
        }
    }

    private long elapsedMs(long start) {
        return TimeUnit.NANOSECONDS.toMillis(nanos.getAsLong() - start);
    }

    @Scheduled(scheduler = "openApiScheduler", fixedDelay = 60_000, initialDelay = 60_000)
    void removeExpired() {
        if (closed || !properties.enabled()) {
            return;
        }
        var cutoff = LocalDateTime.now(clock).minusDays(properties.callRetentionDays());
        try {
            for (int batch = 0; batch < 10 && !closed; batch++) {
                var ids = mapper.expiredCalls(cutoff, CLEANUP_BATCH_SIZE);
                if (ids.isEmpty()) {
                    return;
                }
                mapper.deleteCalls(ids);
            }
        } catch (DataAccessException exception) {
            log.warn("开放 API 调用历史清理失败，下轮会继续，请检查数据库删除权限和历史记录增长，environment={} cutoffUtc={} retentionDays={} errorType={}",
                    properties.environment(), cutoff, properties.callRetentionDays(), exception.getClass().getSimpleName());
        }
    }

    static final class Context {
        private final String requestId;
        private final String sourceIp;
        private final LocalDateTime occurredAt;
        private final long started;
        private long appId;
        private String clientId;
        private Long endpointId;
        private String endpointCode;
        private String errorCode;

        Context(String requestId, String sourceIp, LocalDateTime occurredAt, long started) {
            this.occurredAt = occurredAt;
            this.started = started;
            this.requestId = requestId;
            this.sourceIp = sourceIp;
        }

        String requestId() {
            return requestId;
        }

        Long appId() {
            return clientId == null ? null : appId;
        }

        String endpointCode() {
            return endpointCode;
        }

        void application(long appId, String clientId) {
            this.appId = appId;
            this.clientId = clientId;
        }

        void endpoint(Long endpointId, String endpointCode) {
            this.endpointId = endpointId;
            this.endpointCode = endpointCode;
        }

        void failed(String errorCode) {
            this.errorCode = errorCode;
        }
    }
}
