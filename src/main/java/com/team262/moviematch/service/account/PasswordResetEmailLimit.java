package com.team262.moviematch.service.account;

import com.team262.moviematch.exception.ex.ResetRateLimitException;
import java.time.Clock;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class PasswordResetEmailLimit {
    private final JdbcTemplate jdbc;
    private final Clock clock;

    @Transactional
    public void acquire(String email) {
        // The upsert also locks an existing key until this transaction completes.
        jdbc.update("""
                INSERT INTO password_reset_email_limits (email, next_allowed_ms) VALUES (?, 0)
                ON DUPLICATE KEY UPDATE next_allowed_ms = next_allowed_ms
                """, email);
        long nextAllowed = jdbc.queryForObject("""
                SELECT next_allowed_ms FROM password_reset_email_limits WHERE email = ? FOR UPDATE
                """, Long.class, email);
        long now = clock.millis();
        if (nextAllowed > now) {
            throw new ResetRateLimitException(Math.ceilDiv(nextAllowed - now, 1000L));
        }
        jdbc.update("UPDATE password_reset_email_limits SET next_allowed_ms = ? WHERE email = ?",
                now + 60_000, email);
    }

    @Scheduled(cron = "${password-reset.limit-cleanup-cron:0 15 4 * * *}")
    public void deleteExpired() {
        jdbc.update("DELETE FROM password_reset_email_limits WHERE next_allowed_ms <= ?", clock.millis());
    }
}
