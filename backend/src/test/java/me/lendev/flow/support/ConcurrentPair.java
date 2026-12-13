package me.lendev.flow.support;

import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * 两个独立请求同时开始，保留双方结果（包括领取失败的 null）和第一条失败原因。
 */
public record ConcurrentPair<T>(T left, T right) {
    public static <T> ConcurrentPair<T> run(Callable<T> left, Callable<T> right) throws Exception {
        var gate = new CyclicBarrier(2);
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var a = pool.submit(() -> {
                gate.await(10, TimeUnit.SECONDS);
                return left.call();
            });
            var b = pool.submit(() -> {
                gate.await(10, TimeUnit.SECONDS);
                return right.call();
            });
            return new ConcurrentPair<>(a.get(30, TimeUnit.SECONDS), b.get(30, TimeUnit.SECONDS));
        }
    }
}
