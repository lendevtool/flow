package me.lendev.flow.performance;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.management.ManagementFactory;
import java.util.Arrays;
import java.util.Locale;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.LongAccumulator;
import java.util.concurrent.atomic.LongAdder;
import java.util.stream.IntStream;

import com.zaxxer.hikari.HikariDataSource;

/**
 * 统一预热、并发起跑、逐请求延迟及 SQL 计数，单次请求异常时整轮失败。
 */
final class ReadLoad {
    private ReadLoad() {
    }

    @FunctionalInterface
    interface Request {
        int execute() throws Exception;
    }

    static void run(String label, HikariDataSource pool, Request request) throws Exception {
        int requests = setting("requests", 1000, 10000);
        int rounds = setting("rounds", 3, 10);
        for (int concurrency : new int[]{1, 8, 16}) {
            measure(label, pool, request, 0, Math.min(requests, 100), concurrency);
            for (int round = 1; round <= rounds; round++) {
                measure(label, pool, request, round, requests, concurrency);
            }
        }
    }

    static int setting(String name, int defaultValue, int max) {
        int value = Integer.parseInt(System.getProperty("flow.load." + name, Integer.toString(defaultValue)));
        if (value < 1 || value > max) throw new IllegalArgumentException("压测参数超出范围 " + name);
        return value;
    }

    private static void measure(String label, HikariDataSource pool, Request request,
                                int round, int count, int concurrency) throws Exception {
        long[] elapsed = new long[count];
        var sql = new LongAdder();
        var heap = new LongAccumulator(Long::max, 0);
        var waiting = new LongAccumulator(Long::max, 0);
        var barrier = new CyclicBarrier(concurrency + 1);
        long start;
        long gc = gcMillis();
        try (var threads = Executors.newFixedThreadPool(concurrency)) {
            var jobs = IntStream.range(0, concurrency).mapToObj(worker -> threads.submit(() -> {
                barrier.await(15, TimeUnit.SECONDS);
                for (int i = worker; i < count; i += concurrency) {
                    long before = System.nanoTime();
                    sql.add(request.execute());
                    elapsed[i] = System.nanoTime() - before;
                    heap.accumulate(Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory());
                    waiting.accumulate(pool.getHikariPoolMXBean().getThreadsAwaitingConnection());
                }
                return true;
            })).toList();
            start = System.nanoTime();
            barrier.await(15, TimeUnit.SECONDS);
            for (var job : jobs) job.get(180, TimeUnit.SECONDS);
        }
        double seconds = (System.nanoTime() - start) / 1e9;
        Arrays.sort(elapsed);
        assertTrue(elapsed[0] > 0);
        System.out.printf(Locale.ROOT, "%s_LOAD round=%d c=%d n=%d rps=%.1f p50=%.3f p95=%.3f p99=%.3f "
                        + "sql=%d gcMs=%d heapMiB=%d waiting=%d%n",
                label, round, concurrency, count, count / seconds, percentile(elapsed, 50), percentile(elapsed, 95),
                percentile(elapsed, 99), sql.sum(), gcMillis() - gc, heap.get() >> 20, waiting.get());
    }

    private static double percentile(long[] sorted, int percent) {
        return sorted[Math.ceilDiv(sorted.length * percent, 100) - 1] / 1e6;
    }

    private static long gcMillis() {
        return ManagementFactory.getGarbageCollectorMXBeans().stream()
                .mapToLong(bean -> Math.max(0, bean.getCollectionTime())).sum();
    }
}
