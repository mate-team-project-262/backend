package com.team262.moviematch.service.account;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.when;

import com.team262.moviematch.MySqlTestConfiguration;
import com.team262.moviematch.exception.ex.ResetRateLimitException;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

@SpringBootTest(properties = {"title.source=stub", "title.catalog-import-cron=-",
        "room.retention-cron=-", "room.deck-build-recovery-cron=-", "password-reset.limit-cleanup-cron=-"})
@Import(MySqlTestConfiguration.class)
class PasswordResetEmailLimitMySqlTest {
    private static final Instant NOW = Instant.parse("2026-01-01T12:00:00.123456Z");

    @Autowired PasswordResetEmailLimit limit;
    @Autowired PasswordResetService resets;
    @Autowired JdbcTemplate jdbc;
    @MockitoBean Clock clock;

    @Test
    void concurrentFirstRequestsSerializeAndCooldownExpiresAtSixtySeconds() throws Exception {
        String email = "parallel@example.com";
        when(clock.instant()).thenReturn(NOW);
        var start = new CyclicBarrier(2);
        Callable<Long> request = () -> {
            start.await(10, TimeUnit.SECONDS);
            try {
                limit.acquire(email);
                return 0L;
            } catch (ResetRateLimitException blocked) {
                return blocked.getRetryAfter();
            }
        };
        try (var pool = Executors.newFixedThreadPool(2)) {
            var first = pool.submit(request);
            var second = pool.submit(request);
            assertThat(List.of(first.get(10, TimeUnit.SECONDS), second.get(10, TimeUnit.SECONDS)))
                    .containsExactlyInAnyOrder(0L, 60L);
        }
        when(clock.instant()).thenReturn(NOW.plusSeconds(60).minusNanos(1_000));
        assertThatThrownBy(() -> limit.acquire(email))
                .isInstanceOfSatisfying(ResetRateLimitException.class,
                        blocked -> assertThat(blocked.getRetryAfter()).isEqualTo(1L));
        when(clock.instant()).thenReturn(NOW.plusSeconds(60));
        assertThatCode(() -> limit.acquire(email)).doesNotThrowAnyException();
    }

    @Test
    void rejectedIpRollsBackEmailCooldown() {
        when(clock.instant()).thenReturn(NOW);
        resets.request("ip-first@example.com", "192.0.2.1");
        String email = "ip-rejected@example.com";
        assertThatThrownBy(() -> resets.request(email, "192.0.2.1"))
                .isInstanceOf(ResetRateLimitException.class);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM password_reset_email_limits WHERE email = ?",
                Long.class, email)).isZero();
        assertThatCode(() -> resets.request(email, "192.0.2.2")).doesNotThrowAnyException();
    }

    @Test
    void cleanupRemovesExpiredButKeepsActiveLimits() {
        when(clock.instant()).thenReturn(NOW);
        String expired = "expired@example.com";
        String active = "active@example.com";
        limit.acquire(expired);
        when(clock.instant()).thenReturn(NOW.plusSeconds(1));
        limit.acquire(active);
        when(clock.instant()).thenReturn(NOW.plusSeconds(60));
        limit.deleteExpired();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM password_reset_email_limits WHERE email = ?",
                Long.class, expired)).isZero();
        assertThatThrownBy(() -> limit.acquire(active))
                .isInstanceOfSatisfying(ResetRateLimitException.class,
                        blocked -> assertThat(blocked.getRetryAfter()).isEqualTo(1L));
    }
}
