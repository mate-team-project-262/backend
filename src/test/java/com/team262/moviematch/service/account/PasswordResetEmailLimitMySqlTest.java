package com.team262.moviematch.service.account;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.Mockito.when;

import com.team262.moviematch.MySqlTestConfiguration;
import com.team262.moviematch.exception.ex.ResetRateLimitException;
import java.time.Clock;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

@SpringBootTest(properties = {"title.source=stub", "title.catalog-import-cron=-",
        "room.retention-cron=-", "room.deck-build-recovery-cron=-", "password-reset.limit-cleanup-cron=-"})
@Import(MySqlTestConfiguration.class)
class PasswordResetEmailLimitMySqlTest {
    @Autowired PasswordResetEmailLimit limit;
    @MockitoBean Clock clock;

    @Test
    void concurrentFirstRequestsSerializeAndCooldownExpiresAtSixtySeconds() throws Exception {
        String email = "parallel@example.com";
        when(clock.millis()).thenReturn(100_000L);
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
        when(clock.millis()).thenReturn(160_000L);
        assertThatCode(() -> limit.acquire(email)).doesNotThrowAnyException();
    }
}
