package com.team262.moviematch.repository;

import java.sql.Timestamp;
import java.time.Instant;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
@RequiredArgsConstructor
public class PasswordResetEmailLimitRepository {
    private final JdbcTemplate jdbc;

    public void insertIfAbsent(String email, Instant now) {
        // The upsert also locks an existing key until the transaction completes.
        jdbc.update("""
                INSERT INTO password_reset_email_limits (email, next_allowed_at) VALUES (?, ?)
                ON DUPLICATE KEY UPDATE next_allowed_at = next_allowed_at
                """, email, Timestamp.from(now));
    }

    public Instant findNextAllowedForUpdate(String email) {
        return jdbc.queryForObject("""
                SELECT next_allowed_at FROM password_reset_email_limits WHERE email = ? FOR UPDATE
                """, (rs, rowNum) -> rs.getTimestamp(1).toInstant(), email);
    }

    public void updateNextAllowed(String email, Instant nextAllowed) {
        jdbc.update("UPDATE password_reset_email_limits SET next_allowed_at = ? WHERE email = ?",
                Timestamp.from(nextAllowed), email);
    }

    public void deleteExpired(Instant now) {
        jdbc.update("DELETE FROM password_reset_email_limits WHERE next_allowed_at <= ?", Timestamp.from(now));
    }
}
