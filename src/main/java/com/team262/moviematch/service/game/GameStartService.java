package com.team262.moviematch.service.game;

import com.team262.moviematch.dto.room.response.StartGameResponse;
import com.team262.moviematch.model.DeckBuildError;
import com.team262.moviematch.model.Participant;
import com.team262.moviematch.exception.ErrorCode;
import com.team262.moviematch.exception.ex.ConflictException;
import com.team262.moviematch.model.Title;
import com.team262.moviematch.repository.TitleRepository;
import java.util.List;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Limit;
import org.springframework.stereotype.Service;

@Slf4j
@Service
@RequiredArgsConstructor
public class GameStartService {

    private final GameStartTxService tx;
    private final TitleRepository titles;

    public StartGameResponse start(String code, Participant participant) {
        StartPlan plan = tx.claimStart(code, participant);
        try {
            List<Long> titleIds = titles.findRandomDeckIds(plan.contentType(), Title.MIN_DECK_VOTE_COUNT,
                    plan.maxDurationMinutes(), plan.genreIds().isEmpty(), plan.genreIds(),
                    Limit.of(GameStartTxService.DECK_SIZE));
            if (titleIds.size() < GameStartTxService.DECK_SIZE) {
                throw new ConflictException(ErrorCode.NOT_ENOUGH_TITLES,
                        "Fewer than 20 suitable titles match the filters");
            }
            return tx.completeStart(plan, titleIds);
        } catch (RuntimeException e) {
            DeckBuildError reason = e instanceof ConflictException conflict
                    && conflict.getCode() == ErrorCode.NOT_ENOUGH_TITLES
                    ? DeckBuildError.NOT_ENOUGH_TITLES : DeckBuildError.START_FAILED;
            if (markFailedQuietly(plan, reason)) {
                throw GameStartTxService.startTimedOut();
            }
            throw e;
        }
    }

    private boolean markFailedQuietly(StartPlan plan, DeckBuildError reason) {
        try {
            return tx.markBuildFailed(plan, reason);
        } catch (RuntimeException e) {
            log.error("Could not mark deck build as FAILED for room {}", plan.roomId(), e);
            return false;
        }
    }
}
