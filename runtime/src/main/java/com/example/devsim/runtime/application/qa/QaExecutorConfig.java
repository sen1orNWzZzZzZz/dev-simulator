package com.example.devsim.runtime.application.qa;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

import java.util.concurrent.ThreadPoolExecutor;

/**
 * 答疑轮次执行线程池（ADR-002 P3）：有界 + AbortPolicy——拒收映射 503 QA_BUSY
 * （调用方先 failBestEffort 已提交的 RUNNING 行）。关闭不等任务完结：崩溃遗留的
 * RUNNING 轮次由 begin 内的 5 分钟孤儿清理兜底（P6 reaper 前的 interim 保护）。
 */
@Configuration
@Profile("!cli")
public class QaExecutorConfig {

    @Bean
    public ThreadPoolTaskExecutor qaTurnExecutor(
            @Value("${devsim.qa.executor.core-size:2}") int coreSize,
            @Value("${devsim.qa.executor.max-size:4}") int maxSize,
            @Value("${devsim.qa.executor.queue-capacity:32}") int queueCapacity) {
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setThreadNamePrefix("qa-turn-");
        executor.setCorePoolSize(coreSize);
        executor.setMaxPoolSize(maxSize);
        executor.setQueueCapacity(queueCapacity);
        executor.setRejectedExecutionHandler(new ThreadPoolExecutor.AbortPolicy());
        executor.setWaitForTasksToCompleteOnShutdown(false);
        return executor;
    }
}
