package com.example.devsim.runtime.application.qa;

import com.example.devsim.shared.error.ApiException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 答疑限流（ADR-002 P5，RFC §14.1"每用户/session 限流"）：单副本内存滑动窗口
 *（60s），per-user 与 per-session（按实例键）双维度。超窗抛 429
 * QA_RATE_LIMITED（details 带 retryAfterSeconds）。
 *
 * 只在新轮次受理后计数（幂等重放/409 不占额度）；check 与 record 不原子，
 * 并发下允许轻微超额（限流是防耗尽不是精确配额，token 配额待真实模型接入）。
 * 多副本部署需外置共享存储（M4 观测里程碑再评估）。
 */
@Component
@Profile("!cli")
public class QaRateLimiter {

    private static final long WINDOW_MS = 60_000;

    private final boolean enabled;
    private final int userPerMinute;
    private final int sessionPerMinute;
    private final Clock clock;
    private final ConcurrentHashMap<String, Deque<Long>> hits = new ConcurrentHashMap<>();

    @Autowired // 双构造（测试用 Clock 构造）必须显式指定候选，否则 Spring 回落无参构造
    public QaRateLimiter(
            @Value("${devsim.qa.rate-limit.enabled:true}") boolean enabled,
            @Value("${devsim.qa.rate-limit.user-per-minute:10}") int userPerMinute,
            @Value("${devsim.qa.rate-limit.session-per-minute:5}") int sessionPerMinute) {
        this(enabled, userPerMinute, sessionPerMinute, Clock.systemUTC());
    }

    /** 测试用：可控时钟。 */
    QaRateLimiter(boolean enabled, int userPerMinute, int sessionPerMinute, Clock clock) {
        this.enabled = enabled;
        this.userPerMinute = userPerMinute;
        this.sessionPerMinute = sessionPerMinute;
        this.clock = clock;
    }

    /** 受理前预检（QaTurnService.ask 在 TX-A 前调用）。 */
    public void checkUser(String userId) {
        check("u:" + userId, userPerMinute);
    }

    /** session 键即实例键（会话业务键 = user+instance+policyVersion）。 */
    public void checkSession(UUID instanceId) {
        check("s:" + instanceId, sessionPerMinute);
    }

    /** 新轮次受理成功后计数（重放不占额度）。 */
    public void record(String userId, UUID instanceId) {
        if (!enabled) {
            return;
        }
        long now = clock.millis();
        add("u:" + userId, now);
        add("s:" + instanceId, now);
    }

    /** 空闲键驱逐（窗口外全过期即回收，防内存膨胀）。 */
    @Scheduled(fixedDelay = 300_000)
    public void evictIdle() {
        long now = clock.millis();
        hits.entrySet().removeIf(entry -> {
            Deque<Long> deque = entry.getValue();
            synchronized (deque) {
                evictOld(deque, now);
                return deque.isEmpty();
            }
        });
    }

    private void check(String key, int limit) {
        if (!enabled) {
            return;
        }
        long now = clock.millis();
        Deque<Long> deque = hits.get(key);
        if (deque == null) {
            return;
        }
        synchronized (deque) {
            evictOld(deque, now);
            if (deque.size() >= limit) {
                long retryAfterMs = WINDOW_MS - (now - deque.peekFirst());
                throw new ApiException("QA_RATE_LIMITED", HttpStatus.TOO_MANY_REQUESTS,
                        "提问过于频繁，请稍后再试",
                        Map.of("retryAfterSeconds", Math.max(1, (retryAfterMs + 999) / 1000)));
            }
        }
    }

    private void add(String key, long now) {
        Deque<Long> deque = hits.computeIfAbsent(key, k -> new ArrayDeque<>());
        synchronized (deque) {
            evictOld(deque, now);
            deque.addLast(now);
        }
    }

    private void evictOld(Deque<Long> deque, long now) {
        while (!deque.isEmpty() && now - deque.peekFirst() >= WINDOW_MS) {
            deque.pollFirst();
        }
    }
}
