package me.lendev.flow.performance;

import java.sql.Connection;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import org.apache.ibatis.executor.statement.StatementHandler;
import org.apache.ibatis.plugin.Interceptor;
import org.apache.ibatis.plugin.Intercepts;
import org.apache.ibatis.plugin.Invocation;
import org.apache.ibatis.plugin.Signature;

/**
 * 只采集预编译语句，不读取参数。常规测试按请求线程隔离，压测可以传入并发计数器。
 */
@Intercepts(@Signature(type = StatementHandler.class, method = "prepare", args = {Connection.class, Integer.class}))
public class SqlProbe implements Interceptor {
    // Flex 在不同测试上下文间复用投影映射，统一按执行线程收集，结束时立即移除。
    private static final ThreadLocal<Observer> CURRENT = new ThreadLocal<>();

    public Sample start() {
        var sample = new Sample();
        register(sample::onStatement);
        return sample;
    }

    static AutoCloseable observe(Observer observer) {
        register(observer);
        return CURRENT::remove;
    }

    private static void register(Observer observer) {
        if (CURRENT.get() != null) throw new IllegalStateException("不能嵌套统计");
        CURRENT.set(observer);
    }

    @Override
    public Object intercept(Invocation invocation) throws Throwable {
        var observer = CURRENT.get();
        if (observer != null) {
            String sql = ((StatementHandler) invocation.getTarget()).getBoundSql().getSql().stripLeading()
                    .toLowerCase(Locale.ROOT).replace("`", "").replace("\"", "");
            observer.onStatement(sql);
        }
        return invocation.proceed();
    }

    interface Observer {
        void onStatement(String statement);
    }

    public static final class Sample implements AutoCloseable {
        private final List<String> selects = new ArrayList<>();
        private final long start = System.nanoTime();
        private final long before = allocated();

        private void onStatement(String sql) {
            if (sql.startsWith("select")) selects.add(sql.replaceAll("\\s+", " "));
        }

        private static long allocated() {
            var bean = java.lang.management.ManagementFactory.getThreadMXBean();
            return bean instanceof com.sun.management.ThreadMXBean metrics && metrics.isThreadAllocatedMemoryEnabled()
                    ? metrics.getCurrentThreadAllocatedBytes() : -1;
        }

        public int total() {
            return selects.size();
        }

        public List<String> reads(String tablePrefix) {
            return selects.stream().filter(sql -> sql.contains("from " + tablePrefix)).toList();
        }

        @Override
        public void close() {
            CURRENT.remove();
            System.out.printf(Locale.ROOT, "SQL_SAMPLE %.2f ms, total=%d doc=%d product=%d flow=%d inbox=%d todo=%d bytes=%d%n",
                    (System.nanoTime() - start) / 1e6, selects.size(), reads("biz_doc_").size(), reads("wb_product").size(),
                    reads("wf_").size(), reads("sys_in_app_message").size(), reads("wb_todo").size(), before < 0 ? -1 : allocated() - before);
        }
    }
}
