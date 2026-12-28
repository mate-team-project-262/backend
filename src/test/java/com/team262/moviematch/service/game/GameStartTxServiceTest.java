package com.team262.moviematch.service.game;

import com.team262.moviematch.dto.room.response.StartGameResponse;
import com.team262.moviematch.exception.ErrorCode;
import com.team262.moviematch.exception.ex.ConflictException;
import com.team262.moviematch.exception.ex.ForbiddenException;
import com.team262.moviematch.model.ContentType;
import com.team262.moviematch.model.DeckBuildError;
import com.team262.moviematch.model.DeckBuildStatus;
import com.team262.moviematch.model.Participant;
import com.team262.moviematch.model.Room;
import com.team262.moviematch.model.RoomStatus;
import com.team262.moviematch.model.RoomTitle;
import com.team262.moviematch.model.Title;
import com.team262.moviematch.repository.ParticipantRepository;
import com.team262.moviematch.repository.RoomRepository;
import com.team262.moviematch.repository.RoomTitleRepository;
import com.team262.moviematch.repository.TitleRepository;
import com.team262.moviematch.service.ParticipantAccessService;
import com.team262.moviematch.service.lobby.RoomLobbyChange;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.stream.IntStream;
import java.util.stream.LongStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.springframework.context.ApplicationEventPublisher;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

import static org.assertj.core.api.AssertionsForClassTypes.assertThatThrownBy;
import static org.assertj.core.api.AssertionsForInterfaceTypes.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class GameStartTxServiceTest {

    @Mock
    ParticipantAccessService accessService;
    @Mock
    RoomRepository roomRepository;
    @Mock
    ParticipantRepository participantRepository;
    @Mock
    RoomTitleRepository roomTitleRepository;
    @Mock
    TitleRepository titleRepository;
    @Mock
    Clock clock;
    @Mock
    ApplicationEventPublisher events;
    @InjectMocks
    GameStartTxService service;

    private static final Instant NOW = Instant.parse("2026-12-05T12:00:00Z");
    private static final Instant DEADLINE = NOW.plusSeconds(120);
    private static final List<Long> TITLE_IDS = LongStream.rangeClosed(1, 20).boxed().toList();
    private final StartPlan plan = new StartPlan(1L, "attempt-a", DEADLINE, ContentType.MOVIES, Set.of(), null);

    private Room room() {
        Room room = new Room("K7M2QX");
        ReflectionTestUtils.setField(room, "id", 1L);
        return room;
    }

    private Participant participant(Room room, boolean host) {
        return new Participant(room, "Anna", host, "tok", LocalDateTime.now());
    }

    private ErrorCode codeOf(Throwable t) {
        if (t instanceof ConflictException e) return e.getCode();
        if (t instanceof ForbiddenException e) return e.getCode();
        throw new AssertionError(t);
    }

    @Test
    void nonHost_isForbidden() {
        Room room = room();
        Participant p = participant(room, false);

        when(accessService.requireRoomMembershipForUpdate("K7M2QX", p))
                .thenReturn(p);

        assertThatThrownBy(() -> service.claimStart("K7M2QX", p))
                .satisfies(t -> assertThat(codeOf(t))
                        .isEqualTo(ErrorCode.NOT_HOST));

        assertThat(room.getDeckBuildStatus()).isEqualTo(DeckBuildStatus.IDLE);
    }

    @Test
    void roomAlreadyVoting_isConflict() {
        Room room = room();
        room.setStatus(RoomStatus.VOTING);

        Participant p = participant(room, true);

        when(accessService.requireRoomMembershipForUpdate("K7M2QX", p))
                .thenReturn(p);

        assertThatThrownBy(() -> service.claimStart("K7M2QX", p))
                .satisfies(t -> assertThat(codeOf(t))
                        .isEqualTo(ErrorCode.ROOM_ALREADY_STARTED));
    }

    @Test
    void singleParticipant_isConflict() {
        Room room = room();
        Participant p = participant(room, true);

        when(accessService.requireRoomMembershipForUpdate("K7M2QX", p))
                .thenReturn(p);

        when(participantRepository.countByRoom(room))
                .thenReturn(1L);

        assertThatThrownBy(() -> service.claimStart("K7M2QX", p))
                .satisfies(t -> assertThat(codeOf(t))
                        .isEqualTo(ErrorCode.NOT_ENOUGH_PARTICIPANTS));
    }

    @Test
    void activeClaim_isConflict() {
        Room room = room();
        Participant p = participant(room, true);

        when(accessService.requireRoomMembershipForUpdate("K7M2QX", p))
                .thenReturn(p);

        when(participantRepository.countByRoom(room))
                .thenReturn(2L);

        room.beginDeckBuild(plan.token(), DEADLINE);
        when(clock.instant()).thenReturn(NOW);

        assertThatThrownBy(() -> service.claimStart("K7M2QX", p))
                .satisfies(t -> assertThat(codeOf(t))
                        .isEqualTo(ErrorCode.ROOM_ALREADY_STARTED));
    }

    @Test
    void successfulClaim_returnsPreferencesSnapshot() {
        Room room = room();
        room.setContentType(ContentType.TV_SERIES);
        room.setMaxDurationMinutes(60);
        room.getGenreIds().add(18);

        Participant p = participant(room, true);

        when(accessService.requireRoomMembershipForUpdate("K7M2QX", p))
                .thenReturn(p);

        when(participantRepository.countByRoom(room))
                .thenReturn(2L);

        when(clock.instant()).thenReturn(NOW);

        StartPlan plan = service.claimStart("K7M2QX", p);

        assertThat(plan.roomId()).isEqualTo(1L);
        assertThat(plan.expiresAt()).isEqualTo(DEADLINE);
        assertThat(plan.token()).isNotBlank().isEqualTo(room.getDeckBuildToken());
        assertThat(room.getDeckBuildStatus()).isEqualTo(DeckBuildStatus.BUILDING);
        assertThat(room.getStatus()).isEqualTo(RoomStatus.LOBBY);
        assertThat(plan.contentType()).isEqualTo(ContentType.TV_SERIES);
        assertThat(plan.genreIds()).containsExactly(18);
        assertThat(plan.maxDurationMinutes()).isEqualTo(60);
        verify(events).publishEvent(new RoomLobbyChange(1L));
    }

    @Test
    void completeStart_savesTwentyCardsAndSwitchesToVoting() {
        Room room = room();
        room.beginDeckBuild(plan.token(), DEADLINE);
        when(clock.instant()).thenReturn(NOW);

        when(roomRepository.findLockedById(1L))
                .thenReturn(Optional.of(room));

        when(titleRepository.getReferenceById(anyLong()))
                .thenAnswer(inv ->
                        new Title(inv.getArgument(0), ContentType.MOVIES, "t"));

        StartGameResponse response = service.completeStart(plan, TITLE_IDS);

        assertThat(response.status()).isEqualTo(RoomStatus.VOTING);
        assertThat(response.deckSize()).isEqualTo(20);
        assertThat(room.getDeckBuildStatus()).isEqualTo(DeckBuildStatus.READY);
        assertThat(room.getStartedAt()).isNotNull();
        assertThat(room.getGameSessionId()).isNotBlank();

        ArgumentCaptor<List<RoomTitle>> captor =
                ArgumentCaptor.forClass(List.class);

        verify(roomTitleRepository).saveAll(captor.capture());

        assertThat(captor.getValue())
                .extracting(RoomTitle::getPosition)
                .containsExactlyElementsOf(
                        IntStream.range(0, 20).boxed().toList());
    }

    @Test
    void completeStart_whenNotBuilding_isConflict() {
        Room room = room();

        when(roomRepository.findLockedById(1L))
                .thenReturn(Optional.of(room));

        when(clock.instant()).thenReturn(NOW);
        assertThatThrownBy(() -> service.completeStart(plan, TITLE_IDS))
                .satisfies(t -> assertThat(codeOf(t))
                        .isEqualTo(ErrorCode.ROOM_ALREADY_STARTED));

        verify(roomTitleRepository, never()).saveAll(any());
    }

    @Test
    void deadlineRejectsSuccessAndAllowsFailureToBeRecordedSeparately() {
        Room room = room();
        room.beginDeckBuild(plan.token(), DEADLINE);
        when(roomRepository.findLockedById(1L)).thenReturn(Optional.of(room));
        when(clock.instant()).thenReturn(DEADLINE);

        assertThatThrownBy(() -> service.completeStart(plan, TITLE_IDS))
                .isInstanceOfSatisfying(ConflictException.class,
                        error -> assertThat(error.getCode()).isEqualTo(ErrorCode.START_FAILED));
        verify(roomTitleRepository, never()).saveAll(any());
        assertThat(room.getDeckBuildStatus()).isEqualTo(DeckBuildStatus.BUILDING);

        assertThat(service.markBuildFailed(plan, DeckBuildError.START_FAILED)).isTrue();
        assertThat(room.getDeckBuildStatus()).isEqualTo(DeckBuildStatus.FAILED);
        assertThat(room.deckBuildErrorAt(DEADLINE)).isEqualTo(DeckBuildError.TIMEOUT);
        assertThat(room.getDeckBuildToken()).isNull();
        verify(events).publishEvent(new RoomLobbyChange(1L));
        assertThat(room.getStatus()).isEqualTo(RoomStatus.LOBBY);
    }

    @Test
    void legacyFailureWithoutReasonUsesGenericError() {
        Room room = room();
        room.setDeckBuildStatus(DeckBuildStatus.FAILED);
        assertThat(room.deckBuildErrorAt(NOW)).isEqualTo(DeckBuildError.START_FAILED);
        room.beginDeckBuild(plan.token(), DEADLINE);
        assertThat(room.deckBuildErrorAt(NOW)).isNull();
    }

    @Test
    void staleTokenCannotCompleteOrFailAnotherBuild() {
        Room room = room();
        room.beginDeckBuild("attempt-b", DEADLINE.plusSeconds(10));
        when(roomRepository.findLockedById(1L)).thenReturn(Optional.of(room));
        when(clock.instant()).thenReturn(NOW);

        assertThatThrownBy(() -> service.completeStart(plan, TITLE_IDS))
                .isInstanceOfSatisfying(ConflictException.class,
                        error -> assertThat(error.getCode()).isEqualTo(ErrorCode.ROOM_ALREADY_STARTED));
        assertThat(service.markBuildFailed(plan, DeckBuildError.START_FAILED)).isFalse();
        verify(roomTitleRepository, never()).saveAll(any());
        assertThat(room.getStatus()).isEqualTo(RoomStatus.LOBBY);
        assertThat(room.getDeckBuildStatus()).isEqualTo(DeckBuildStatus.BUILDING);
        assertThat(room.getDeckBuildToken()).isEqualTo("attempt-b");
        assertThat(room.deckBuildErrorAt(NOW)).isNull();
        verifyNoInteractions(events);
    }
}
