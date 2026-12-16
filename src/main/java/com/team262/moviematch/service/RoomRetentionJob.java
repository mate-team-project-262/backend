package com.team262.moviematch.service;

import com.team262.moviematch.repository.RoomRepository;
import com.team262.moviematch.service.lobby.RoomLobbyChange;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

@Component
@RequiredArgsConstructor
public class RoomRetentionJob {
    private static final int BATCH_SIZE = 100;

    private final RoomRepository rooms;
    private final ApplicationEventPublisher events;
    private final TransactionTemplate transactions;
    private final Clock clock;

    @Scheduled(cron = "${room.retention-cron:0 0 4 * * *}")
    public void deleteExpiredRooms() {
        Instant cutoff = clock.instant().minus(Duration.ofDays(2));
        int deleted;
        do {
            deleted = transactions.execute(status -> {
                // Keep the row locks until deletion and event publication commit together.
                List<Long> ids = rooms.lockExpiredIds(cutoff, BATCH_SIZE);
                rooms.deleteAllByIdInBatch(ids);
                ids.forEach(id -> events.publishEvent(new RoomLobbyChange(id, null, true)));
                return ids.size();
            });
        } while (deleted == BATCH_SIZE);
    }
}
