package com.team262.moviematch.service.account;

import com.team262.moviematch.exception.ex.ResetRateLimitException;
import com.team262.moviematch.repository.PasswordResetEmailLimitRepository;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import lombok.RequiredArgsConstructor;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class PasswordResetEmailLimit {
    private final PasswordResetEmailLimitRepository repository;
    private final Clock clock;

    @Transactional
    public void acquire(String email) {
        repository.insertIfAbsent(email, clock.instant().truncatedTo(ChronoUnit.MICROS));
        Instant nextAllowed = repository.findNextAllowedForUpdate(email);
        Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        if (nextAllowed.isAfter(now)) {
            Duration remaining = Duration.between(now, nextAllowed);
            throw new ResetRateLimitException(Math.ceilDiv(remaining.toNanos(), 1_000_000_000L));
        }
        repository.updateNextAllowed(email, now.plusSeconds(60));
    }

    @Scheduled(cron = "${password-reset.limit-cleanup-cron:0 15 4 * * *}")
    public void deleteExpired() {
        repository.deleteExpired(clock.instant().truncatedTo(ChronoUnit.MICROS));
    }
}
