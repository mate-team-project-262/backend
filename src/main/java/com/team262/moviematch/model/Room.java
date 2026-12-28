package com.team262.moviematch.model;

import jakarta.persistence.CollectionTable;
import jakarta.persistence.Column;
import jakarta.persistence.ElementCollection;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import org.hibernate.proxy.HibernateProxy;
import lombok.Getter;
import lombok.Setter;

@Entity
@Table(name = "rooms")
public class Room {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, unique = true, length = 6)
    private String code;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private RoomStatus status = RoomStatus.LOBBY;

    @Enumerated(EnumType.STRING)
    @Column(name = "content_type", nullable = false, length = 16)
    private ContentType contentType = ContentType.MOVIES;

    @Column(name = "max_duration_minutes")
    private Integer maxDurationMinutes;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt = Instant.now();

    @Column(name = "started_at")
    private Instant startedAt;

    /** Identifies one started game (analytics). A new value is set every time the deck is saved and voting starts. */
    @Column(name = "game_session_id", length = 36)
    private String gameSessionId;

    @Getter
    @Setter
    @Column(name = "result_participant_count")
    private Integer resultParticipantCount;

    @Getter
    @Setter
    @Enumerated(EnumType.STRING)
    @Column(name = "deck_build_status", nullable = false, length = 16)
    private DeckBuildStatus deckBuildStatus = DeckBuildStatus.IDLE;

    @Enumerated(EnumType.STRING)
    @Column(name = "deck_build_error", length = 32)
    private DeckBuildError deckBuildError;

    @Getter
    @Column(name = "deck_build_token", length = 36)
    private String deckBuildToken;

    @Getter
    @Column(name = "deck_build_expires_at")
    private Instant deckBuildExpiresAt;

    @ElementCollection
    @CollectionTable(name = "room_genres", joinColumns = @JoinColumn(name = "room_id"))
    @Column(name = "genre_id", nullable = false)
    private Set<Integer> genreIds = new HashSet<>();

    protected Room() {
    }

    public Room(String code) {
        setCode(code);
    }

    public Long getId() {
        return id;
    }

    public String getCode() {
        return code;
    }

    public void setCode(String code) {
        this.code = code == null ? null : code.toUpperCase(Locale.ROOT);
    }

    public RoomStatus getStatus() {
        return status;
    }

    public void setStatus(RoomStatus status) {
        this.status = status;
    }

    public ContentType getContentType() {
        return contentType;
    }

    public void setContentType(ContentType contentType) {
        this.contentType = contentType;
    }

    public Integer getMaxDurationMinutes() {
        return maxDurationMinutes;
    }

    public void setMaxDurationMinutes(Integer maxDurationMinutes) {
        this.maxDurationMinutes = maxDurationMinutes;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public void setCreatedAt(Instant createdAt) {
        this.createdAt = createdAt;
    }

    public Set<Integer> getGenreIds() {
        return genreIds;
    }

    public DeckBuildStatus deckBuildStatusAt(Instant now) {
        if (deckBuildStatus == DeckBuildStatus.BUILDING
                && (deckBuildToken == null || deckBuildExpiresAt == null
                    || !now.isBefore(deckBuildExpiresAt))) {
            return DeckBuildStatus.FAILED;
        }
        return deckBuildStatus;
    }

    public DeckBuildError deckBuildErrorAt(Instant now) {
        if (deckBuildStatusAt(now) != DeckBuildStatus.FAILED) {
            return null;
        }
        if (deckBuildStatus == DeckBuildStatus.BUILDING) {
            return DeckBuildError.TIMEOUT;
        }
        return deckBuildError == null ? DeckBuildError.START_FAILED : deckBuildError;
    }

    public void beginDeckBuild(String token, Instant expiresAt) {
        deckBuildStatus = DeckBuildStatus.BUILDING;
        deckBuildError = null;
        deckBuildToken = token;
        deckBuildExpiresAt = expiresAt;
    }

    public void finishDeckBuild(DeckBuildStatus result, DeckBuildError error) {
        deckBuildStatus = result;
        deckBuildError = error;
        deckBuildToken = null;
        deckBuildExpiresAt = null;
    }

    public Instant getStartedAt() {
        return startedAt;
    }

    public void setStartedAt(Instant startedAt) {
        this.startedAt = startedAt;
    }

    public String getGameSessionId() {
        return gameSessionId;
    }

    public void setGameSessionId(String gameSessionId) {
        this.gameSessionId = gameSessionId;
    }

    @Override
    public final boolean equals(Object other) {
        if (this == other) {
            return true;
        }
        if (other == null || persistentClass(this) != persistentClass(other)) {
            return false;
        }
        Room room = (Room) other;
        return getId() != null && getId().equals(room.getId());
    }

    @Override
    public final int hashCode() {
        return persistentClass(this).hashCode();
    }

    @Override
    public final String toString() {
        return "Room{id=" + getId() + "}";
    }

    private static Class<?> persistentClass(Object value) {
        return value instanceof HibernateProxy proxy
                ? proxy.getHibernateLazyInitializer().getPersistentClass() : value.getClass();
    }
}