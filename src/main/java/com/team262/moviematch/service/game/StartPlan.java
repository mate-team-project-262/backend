package com.team262.moviematch.service.game;

import com.team262.moviematch.model.ContentType;
import java.time.Instant;
import java.util.Set;

public record StartPlan(
        Long roomId,
        String token,
        Instant expiresAt,
        ContentType contentType,
        Set<Integer> genreIds,
        Integer maxDurationMinutes
) {
    boolean isExpiredAt(Instant now) {
        return !now.isBefore(expiresAt);
    }
}
