package me.lendev.flow.openapi;

import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * 调用统计的内存容量和调度预算独立于访问授权、配额和历史保留期。
 */
@ConfigurationProperties("flow.open-api.calls")
record OpenApiCallProperties(@DefaultValue("10000") int capacity,
                             @DefaultValue("500") int batchSize,
                             @DefaultValue("1s") Duration flushDelay,
                             @DefaultValue("8") int maxBatches,
                             @DefaultValue("500ms") Duration flushBudget,
                             @DefaultValue("5s") Duration shutdownBudget) {
    OpenApiCallProperties {
        if (batchSize < 1 || batchSize > capacity || maxBatches < 1
                || flushDelay.toMillis() < 1 || flushBudget.toNanos() < 1 || shutdownBudget.toNanos() < 1) {
            throw new IllegalArgumentException("开放 API 调用统计的批量大小不能超过容量，批次数和时间配置必须为正");
        }
    }
}
