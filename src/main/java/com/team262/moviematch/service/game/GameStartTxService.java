package com.team262.moviematch.service.game;

import com.team262.moviematch.dto.room.response.StartGameResponse;
import com.team262.moviematch.exception.ErrorCode;
import com.team262.moviematch.exception.ex.ConflictException;
import com.team262.moviematch.exception.ex.ForbiddenException;
import com.team262.moviematch.exception.ex.NotFoundException;
import com.team262.moviematch.model.DeckBuildError;
import com.team262.moviematch.model.DeckBuildStatus;
import com.team262.moviematch.model.Participant;
import com.team262.moviematch.model.Room;
import com.team262.moviematch.model.RoomStatus;
import com.team262.moviematch.model.RoomTitle;
import com.team262.moviematch.repository.ParticipantRepository;
import com.team262.moviematch.repository.RoomRepository;
import com.team262.moviematch.repository.RoomTitleRepository;
import com.team262.moviematch.repository.TitleRepository;
import com.team262.moviematch.service.ParticipantAccessService;
import com.team262.moviematch.service.lobby.RoomLobbyChange;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.HashSet;
import java.util.List;
import java.util.UUID;
import java.util.stream.IntStream;
import lombok.RequiredArgsConstructor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class GameStartTxService {
    static final int MIN_PARTICIPANTS = 2;
    static final int DECK_SIZE = 20;
    private static final Duration BUILD_TIMEOUT = Duration.ofMinutes(2);

    private final ParticipantAccessService accessService;
    private final RoomRepository roomRepository;
    private final ParticipantRepository participantRepository;
    private final RoomTitleRepository roomTitleRepository;
    private final TitleRepository titleRepository;
    private final Clock clock;
    private final ApplicationEventPublisher events;

    @Transactional
    public StartPlan claimStart(String code, Participant participant) {
        Participant current = accessService.requireRoomMembershipForUpdate(code, participant);
        Room room = current.getRoom();
        if (!current.isHost()) {
            throw new ForbiddenException(ErrorCode.NOT_HOST, "Only the host can start the game");
        }
        if (room.getStatus() != RoomStatus.LOBBY) {
            throw alreadyStarted();
        }
        if (participantRepository.countByRoom(room) < MIN_PARTICIPANTS) {
            throw new ConflictException(ErrorCode.NOT_ENOUGH_PARTICIPANTS,
                    "At least " + MIN_PARTICIPANTS + " participants are required");
        }
        HashSet<Integer> genreIds = new HashSet<>(room.getGenreIds());
        Instant now = clock.instant();
        DeckBuildStatus status = room.deckBuildStatusAt(now);
        if (status != DeckBuildStatus.IDLE && status != DeckBuildStatus.FAILED) {
            throw alreadyStarted();
        }
        String token = UUID.randomUUID().toString();
        Instant expiresAt = now.plus(BUILD_TIMEOUT).truncatedTo(ChronoUnit.MICROS);
        room.beginDeckBuild(token, expiresAt);
        events.publishEvent(new RoomLobbyChange(room.getId()));
        return new StartPlan(room.getId(), token, expiresAt, room.getContentType(),
                genreIds, room.getMaxDurationMinutes());
    }

    @Transactional(timeout = 10)
    public StartGameResponse completeStart(StartPlan plan, List<Long> titleIds) {
        Room room = roomRepository.findLockedById(plan.roomId()).orElse(null);
        Instant now = clock.instant();
        if (plan.isExpiredAt(now)) {
            throw startTimedOut();
        }
        if (room == null) {
            throw new NotFoundException(ErrorCode.ROOM_NOT_FOUND, "Room not found");
        }
        if (!isCurrentBuild(room, plan)) {
            throw alreadyStarted();
        }
        if (room.deckBuildStatusAt(now) == DeckBuildStatus.FAILED) {
            throw startTimedOut();
        }
        if (titleIds.size() != DECK_SIZE) {
            throw new IllegalStateException("Deck must have " + DECK_SIZE + " titles");
        }
        List<RoomTitle> cards = IntStream.range(0, titleIds.size())
                .mapToObj(position -> new RoomTitle(room,
                        titleRepository.getReferenceById(titleIds.get(position)), position))
                .toList();
        roomTitleRepository.saveAll(cards);

        room.setStatus(RoomStatus.VOTING);
        room.finishDeckBuild(DeckBuildStatus.READY, null);
        room.setStartedAt(now);
        room.setGameSessionId(UUID.randomUUID().toString());     // analytics: one id per started game
        events.publishEvent(new RoomLobbyChange(room.getId()));
        return new StartGameResponse(room.getCode(), room.getStatus(), cards.size());
    }

    @Transactional
    public boolean markBuildFailed(StartPlan plan, DeckBuildError reason) {
        Room room = roomRepository.findLockedById(plan.roomId()).orElse(null);
        Instant now = clock.instant();
        if (room == null || !isCurrentBuild(room, plan)) {
            return plan.isExpiredAt(now);
        }
        boolean expired = room.deckBuildStatusAt(now) == DeckBuildStatus.FAILED || plan.isExpiredAt(now);
        failBuild(room, expired ? DeckBuildError.TIMEOUT : reason);
        return expired;
    }

    @Scheduled(cron = "${room.deck-build-recovery-cron:*/15 * * * * *}")
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void recoverExpiredBuilds() {
        for (Room room : roomRepository.findLockedExpiredDeckBuilds(clock.instant())) {
            failBuild(room, DeckBuildError.TIMEOUT);
        }
    }

    private void failBuild(Room room, DeckBuildError reason) {
        room.finishDeckBuild(DeckBuildStatus.FAILED, reason);
        events.publishEvent(new RoomLobbyChange(room.getId()));
    }

    private boolean isCurrentBuild(Room room, StartPlan plan) {
        return room.getStatus() == RoomStatus.LOBBY
                && room.getDeckBuildStatus() == DeckBuildStatus.BUILDING
                && plan.token().equals(room.getDeckBuildToken());
    }

    static ConflictException startTimedOut() {
        return new ConflictException(ErrorCode.START_FAILED, "Deck preparation timed out. Please retry");
    }

    private ConflictException alreadyStarted() {
        return new ConflictException(ErrorCode.ROOM_ALREADY_STARTED,
                "Game has already started or is being started");
    }
}