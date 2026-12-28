package com.team262.moviematch.service.game;

import com.team262.moviematch.dto.room.response.StartGameResponse;
import com.team262.moviematch.exception.ErrorCode;
import com.team262.moviematch.exception.ex.ConflictException;
import com.team262.moviematch.model.ContentType;
import com.team262.moviematch.model.DeckBuildError;
import com.team262.moviematch.model.Participant;
import com.team262.moviematch.model.RoomStatus;
import com.team262.moviematch.repository.TitleRepository;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.stream.LongStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.data.domain.Limit;

import static org.assertj.core.api.AssertionsForClassTypes.assertThat;
import static org.assertj.core.api.AssertionsForClassTypes.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class GameStartServiceTest {

    @Mock
    GameStartTxService tx;
    @Mock
    TitleRepository titles;
    @InjectMocks
    GameStartService service;
    @Mock
    Participant participant;

    private final StartPlan plan = new StartPlan(1L, "attempt", Instant.EPOCH.plusSeconds(120),
            ContentType.MOVIES, Set.of(28), 120);

    @Test
    void success_runsStepsInOrderAndReturnsResponse() {
        List<Long> ids = LongStream.rangeClosed(1, 20).boxed().toList();

        StartGameResponse expected =
                new StartGameResponse("K7M2QX", RoomStatus.VOTING, 20);

        when(tx.claimStart("K7M2QX", participant)).thenReturn(plan);
        when(titles.findRandomDeckIds(any(), anyInt(), any(), anyBoolean(), any(), any()))
                .thenReturn(ids);
        when(tx.completeStart(plan, ids)).thenReturn(expected);

        assertThat(service.start("K7M2QX", participant)).isSameAs(expected);

        InOrder order = inOrder(tx, titles);

        order.verify(tx).claimStart("K7M2QX", participant);
        order.verify(titles).findRandomDeckIds(ContentType.MOVIES, 100, 120, false, Set.of(28),
                Limit.of(20));
        order.verify(tx).completeStart(plan, ids);

        verify(tx, never()).markBuildFailed(any(), any());
    }

    @Test
    void catalogReadFailure_marksFailedAndRethrowsOriginalException() {
        when(tx.claimStart(any(), any())).thenReturn(plan);

        DataAccessResourceFailureException boom = new DataAccessResourceFailureException("db down");

        when(titles.findRandomDeckIds(any(), anyInt(), any(), anyBoolean(), any(), any())).thenThrow(boom);

        assertThatThrownBy(() -> service.start("K7M2QX", participant))
                .isSameAs(boom);

        verify(tx).markBuildFailed(plan, DeckBuildError.START_FAILED);
        verify(tx, never()).completeStart(any(), any());
    }

    @Test
    void failureWhileMarkingFailed_doesNotMaskOriginalError() {
        when(tx.claimStart(any(), any())).thenReturn(plan);

        ConflictException original =
                new ConflictException(ErrorCode.NOT_ENOUGH_TITLES, "x");

        when(titles.findRandomDeckIds(any(), anyInt(), any(), anyBoolean(), any(), any())).thenThrow(original);

        doThrow(new RuntimeException("db down"))
                .when(tx).markBuildFailed(plan, DeckBuildError.NOT_ENOUGH_TITLES);

        assertThatThrownBy(() -> service.start("K7M2QX", participant))
                .isSameAs(original);

        verify(tx).markBuildFailed(plan, DeckBuildError.NOT_ENOUGH_TITLES);
    }


    @Test
    void catalogReadFailureAfterDeadline_returnsStartFailed() {
        when(tx.claimStart(any(), any())).thenReturn(plan);
        when(titles.findRandomDeckIds(any(), anyInt(), any(), anyBoolean(), any(), any())).thenThrow(new DataAccessResourceFailureException("db down"));
        when(tx.markBuildFailed(plan, DeckBuildError.START_FAILED)).thenReturn(true);

        assertThatThrownBy(() -> service.start("K7M2QX", participant))
                .isInstanceOfSatisfying(ConflictException.class,
                        error -> assertThat(error.getCode()).isEqualTo(ErrorCode.START_FAILED));
    }

    @Test
    void claimRejected_doesNotReadCatalog() {
        when(tx.claimStart(any(), any()))
                .thenThrow(new ConflictException(
                        ErrorCode.ROOM_ALREADY_STARTED, "x"));

        assertThatThrownBy(() -> service.start("K7M2QX", participant))
                .isInstanceOf(ConflictException.class);

        verifyNoInteractions(titles);
        verify(tx, never()).markBuildFailed(any(), any());
    }
}