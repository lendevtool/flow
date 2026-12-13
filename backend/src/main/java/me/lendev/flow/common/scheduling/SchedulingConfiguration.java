package me.lendev.flow.common.scheduling;

import jakarta.validation.constraints.Positive;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.validation.annotation.Validated;

/**
 * 隔离四类轮询任务。调度注册和 UTC 时钟沿用审计配置，跨节点协调仍由业务事务负责。
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(SchedulingConfiguration.Pools.class)
class SchedulingConfiguration {

    @Validated
    @ConfigurationProperties("flow.scheduling")
    record Pools(@DefaultValue("1") @Positive int auditThreads,
                 @DefaultValue("1") @Positive int businessThreads,
                 @DefaultValue("2") @Positive int maintenanceThreads,
                 @DefaultValue("2") @Positive int openApiThreads) {
    }

    @Bean(defaultCandidate = false)
    ThreadPoolTaskScheduler auditScheduler(Pools pools) {
        return scheduler("flow-audit-", pools.auditThreads());
    }

    @Bean(defaultCandidate = false)
    ThreadPoolTaskScheduler businessScheduler(Pools pools) {
        return scheduler("flow-business-", pools.businessThreads());
    }

    @Bean(defaultCandidate = false)
    ThreadPoolTaskScheduler maintenanceScheduler(Pools pools) {
        return scheduler("flow-maintenance-", pools.maintenanceThreads());
    }

    @Bean(defaultCandidate = false)
    ThreadPoolTaskScheduler openApiScheduler(Pools pools) {
        return scheduler("flow-open-api-", pools.openApiThreads());
    }

    private ThreadPoolTaskScheduler scheduler(String prefix, int threads) {
        var scheduler = new ThreadPoolTaskScheduler();
        scheduler.setThreadNamePrefix(prefix);
        scheduler.setPoolSize(threads);
        return scheduler;
    }
}
