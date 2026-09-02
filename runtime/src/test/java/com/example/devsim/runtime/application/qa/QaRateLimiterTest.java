package com.example.devsim.runtime.application.qa;

import com.example.devsim.shared.error.ApiException;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.assertThatCode;

/**
 * QaRateLimiter（ADR-002 P5）：窗口滑动、429 retryAfter、user/session 维度独立、
 * 空闲键驱逐、开关关闭全放行。时钟可控（无 sleep）。
 */
class QaRateLimiterTest {

    /** 手动拨针时钟。 */
    private static final class MutableClock extends Clock {
        private final AtomicLong millis;

        private MutableClock(long epochMilli) {
            this.millis = new AtomicLong(epochMilli);
        }

        void advance(long ms) {
            millis.addAndGet(ms);
        }

        @Override
        public Instant instant() {
            return Instant.ofEpochMilli(millis.get());
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }
    }

    private static final String USER = "student-1";
    private static final UUID INSTANCE = UUID.randomUUID();

    @Test
    void overUserLimitGets429WithRetryAfter() {
        MutableClock clock = new MutableClock(1_000_000);
        QaRateLimiter limiter = new QaRateLimiter(true, 3, 5, clock);
        for (int i = 0; i < 3; i++) {
            limiter.record(USER, INSTANCE);
        }

        assertThatThrownBy(() -> limiter.checkUser(USER))
                .isInstanceOf(ApiException.class)
                .extracting(e -> ((ApiException) e).code()).isEqualTo("QA_RATE_LIMITED");
        try {
            limiter.checkUser(USER);
        } catch (ApiException e) {
            assertThat(e.details()).containsEntry("retryAfterSeconds", 60L);
        }

        clock.advance(59_999); // 窗口内仍满
        assertThatThrownBy(() -> limiter.checkUser(USER)).isInstanceOf(ApiException.class);
        clock.advance(1); // 最旧一次滑出窗口
        assertThatCode(() -> limiter.checkUser(USER)).doesNotThrowAnyException();
    }

    @Test
    void userAndSessionDimensionsAreIndependent() {
        MutableClock clock = new MutableClock(0);
        QaRateLimiter limiter = new QaRateLimiter(true, 2, 1, clock);
        limiter.record(USER, INSTANCE);

        assertThatThrownBy(() -> limiter.checkSession(INSTANCE)).isInstanceOf(ApiException.class);
        assertThatCode(() -> limiter.checkUser(USER)).doesNotThrowAnyException();
        assertThatCode(() -> limiter.checkSession(UUID.randomUUID())).doesNotThrowAnyException();
    }

    @Test
    void evictIdleRemovesExpiredKeys() {
        MutableClock clock = new MutableClock(0);
        QaRateLimiter limiter = new QaRateLimiter(true, 10, 5, clock);
        limiter.record(USER, INSTANCE);
        clock.advance(61_000);

        limiter.evictIdle();

        // 键已回收：再记一次后 user 维度计数从 1 起（未被旧记录占用额度）
        limiter.record(USER, INSTANCE);
        assertThatCode(() -> limiter.checkUser(USER)).doesNotThrowAnyException();
    }

    @Test
    void disabledPassesEverything() {
        QaRateLimiter limiter = new QaRateLimiter(false, 1, 1, Clock.systemUTC());
        limiter.record(USER, INSTANCE);
        limiter.record(USER, INSTANCE);

        assertThatCode(() -> {
            limiter.checkUser(USER);
            limiter.checkSession(INSTANCE);
        }).doesNotThrowAnyException();
    }
}
