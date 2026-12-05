package com.team262.moviematch.service.game;

import com.team262.moviematch.dto.room.response.StartGameResponse;
import com.team262.moviematch.model.Participant;
import com.team262.moviematch.service.deck.DeckCandidateSelector;
import com.team262.moviematch.service.deck.TitleStoreService;
import com.team262.moviematch.source.DiscoverFilters;
import com.team262.moviematch.source.TmdbTitle;
import java.util.List;
import java.util.concurrent.ThreadLocalRandom;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

@Slf4j
@Service
@RequiredArgsConstructor
public class GameStartService {

    static final int MIN_VOTE_COUNT = 100;

    private final GameStartTxService tx;
    private final DeckCandidateSelector selector;
    private final TitleStoreService titleStore;

    public StartGameResponse start(String code, Participant participant) {
        StartPlan plan = tx.claimStart(code, participant);
        try {
            DiscoverFilters filters = new DiscoverFilters(
                    plan.genreIds(), plan.maxDurationMinutes(), MIN_VOTE_COUNT);
            List<TmdbTitle> cards = selector.select(
                    plan.contentType(), filters, ThreadLocalRandom.current());
            List<Long> titleIds = titleStore.storeAll(cards);
            return tx.completeStart(plan, titleIds);
        } catch (RuntimeException e) {
            if (markFailedQuietly(plan)) {
                throw GameStartTxService.startTimedOut();
            }
            throw e;
        }
    }

    private boolean markFailedQuietly(StartPlan plan) {
        try {
            return tx.markBuildFailed(plan);
        } catch (RuntimeException e) {
            log.error("Could not mark deck build as FAILED for room {}", plan.roomId(), e);
            return false;
        }
    }
}
