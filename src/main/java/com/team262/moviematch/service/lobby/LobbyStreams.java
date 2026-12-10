package com.team262.moviematch.service.lobby;

import com.team262.moviematch.exception.ErrorCode;
import com.team262.moviematch.exception.ex.UnauthorizedException;
import com.team262.moviematch.model.Participant;
import com.team262.moviematch.repository.ParticipantRepository;
import com.team262.moviematch.service.ParticipantAccessService;
import com.team262.moviematch.service.ParticipantTokenService;
import jakarta.annotation.PreDestroy;
import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import lombok.RequiredArgsConstructor;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

@Service
@RequiredArgsConstructor
public class LobbyStreams {
    private final ParticipantAccessService access;
    private final ParticipantRepository participants;
    private final ParticipantTokenService tokens;
    private final Clock clock;

    private final ConcurrentMap<Long, Set<Subscription>> rooms = new ConcurrentHashMap<>();
    private final ThreadPoolExecutor writers = new ThreadPoolExecutor(4, 4, 0, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(128),
            Thread.ofPlatform().name("lobby-sse-", 1).inheritInheritableThreadLocals(false).factory());

    public SseEmitter subscribe(String code, Participant participant) throws IOException {
        long roomId = access.requireRoomMembership(code, participant).getId();
        Instant expiresAt = tokens.expiresAt(participant);
        Duration remaining = Duration.between(clock.instant(), expiresAt);
        if (remaining.isNegative() || remaining.isZero()) {
            throw new UnauthorizedException(ErrorCode.INVALID_TOKEN, "Participant token has expired");
        }

        SseEmitter emitter = new SseEmitter(Math.max(1, remaining.toMillis()));
        Subscription subscription = new Subscription(roomId, participant.getId(), expiresAt, emitter);
        emitter.onCompletion(() -> remove(subscription));
        emitter.onTimeout(() -> remove(subscription));
        emitter.onError(error -> remove(subscription));
        // MVC buffers this first frame until it initializes the response.
        emitter.send(SseEmitter.event().name("ready").data("{}"));
        rooms.compute(roomId, (id, subscriptions) -> {
            Set<Subscription> active = subscriptions == null ? ConcurrentHashMap.newKeySet() : subscriptions;
            active.add(subscription);
            return active;
        });

        // A leave can commit between token lookup and registration. Register first so
        // that a later commit can always find the subscription to close it.
        boolean stillMember = false;
        try {
            stillMember = participants.existsById(participant.getId());
            if (!stillMember) {
                throw new UnauthorizedException(ErrorCode.INVALID_TOKEN, "Invalid participant token");
            }
            return emitter;
        } finally {
            if (!stillMember) {
                remove(subscription);
            }
        }
    }

    @TransactionalEventListener
    public void onRoomChange(RoomLobbyChange change) {
        Set<Subscription> subscriptions = rooms.get(change.roomId());
        if (subscriptions == null) {
            return;
        }
        for (Subscription subscription : subscriptions) {
            if (change.roomDeleted()) {
                subscription.closeMode = CloseMode.ROOM_DELETED;
            } else if (subscription.participantId.equals(change.departedParticipantId())) {
                subscription.closeMode = CloseMode.PARTICIPANT_LEFT;
            } else {
                subscription.changed.set(true);
            }
            schedule(subscription);
        }
    }

    @Scheduled(fixedRate = 15, initialDelay = 15, timeUnit = TimeUnit.SECONDS)
    void heartbeat() {
        for (Set<Subscription> subscriptions : rooms.values()) {
            for (Subscription subscription : subscriptions) {
                subscription.heartbeat.set(true);
                schedule(subscription);
            }
        }
    }

    private void schedule(Subscription subscription) {
        if (!subscription.queued.compareAndSet(false, true)) {
            return;
        }
        try {
            writers.execute(() -> send(subscription));
        } catch (RejectedExecutionException saturated) {
            // Pending work stays coalesced per subscription and is retried by the heartbeat.
            subscription.queued.set(false);
        }
    }

    private void send(Subscription subscription) {
        try {
            if (!registered(subscription)) {
                return;
            }
            CloseMode closeMode = subscription.closeMode;
            boolean expired = !clock.instant().isBefore(subscription.expiresAt);
            if (closeMode != null || expired) {
                if (closeMode == CloseMode.ROOM_DELETED && !expired) {
                    sendRoomChanged(subscription.emitter);
                }
                remove(subscription);
                subscription.emitter.complete();
                return;
            }
            boolean changed = subscription.changed.getAndSet(false);
            boolean heartbeat = subscription.heartbeat.getAndSet(false);
            if (changed) {
                sendRoomChanged(subscription.emitter);
            } else if (heartbeat) {
                subscription.emitter.send(SseEmitter.event().comment("heartbeat"));
            }
        } catch (IOException disconnected) {
            // The servlet container completes the async request after a write failure.
            remove(subscription);
        } catch (IllegalStateException failed) {
            remove(subscription);
            subscription.emitter.completeWithError(failed);
        } finally {
            subscription.queued.set(false);
            if (registered(subscription) && (subscription.closeMode != null
                    || subscription.changed.get() || subscription.heartbeat.get())) {
                schedule(subscription);
            }
        }
    }

    private void sendRoomChanged(SseEmitter emitter) throws IOException {
        emitter.send(SseEmitter.event().name("room.changed").data("{}"));
    }

    private boolean registered(Subscription subscription) {
        Set<Subscription> subscriptions = rooms.get(subscription.roomId);
        return subscriptions != null && subscriptions.contains(subscription);
    }

    private void remove(Subscription subscription) {
        rooms.computeIfPresent(subscription.roomId, (id, subscriptions) -> {
            subscriptions.remove(subscription);
            return subscriptions.isEmpty() ? null : subscriptions;
        });
    }

    @PreDestroy
    void shutDownWriters() {
        writers.shutdownNow();
    }

    private enum CloseMode {
        PARTICIPANT_LEFT, ROOM_DELETED
    }

    @RequiredArgsConstructor
    private static class Subscription {
        private final long roomId;
        private final Long participantId;
        private final Instant expiresAt;
        private final SseEmitter emitter;
        private final AtomicBoolean queued = new AtomicBoolean();
        private final AtomicBoolean changed = new AtomicBoolean();
        private final AtomicBoolean heartbeat = new AtomicBoolean();
        private volatile CloseMode closeMode;
    }
}
