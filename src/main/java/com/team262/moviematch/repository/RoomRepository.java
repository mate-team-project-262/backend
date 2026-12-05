package com.team262.moviematch.repository;

import com.team262.moviematch.model.Room;
import jakarta.persistence.LockModeType;
import java.time.Instant;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface RoomRepository extends JpaRepository<Room, Long> {
    Optional<Room> findByCodeIgnoreCase(String code);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    Optional<Room> findLockedById(Long id);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    Optional<Room> findLockedByCodeIgnoreCase(String code);

    @Modifying
    @Query("""
        update Room r
        set r.deckBuildStatus = com.team262.moviematch.model.DeckBuildStatus.FAILED,
            r.deckBuildToken = null, r.deckBuildExpiresAt = null
        where r.status = com.team262.moviematch.model.RoomStatus.LOBBY
          and r.deckBuildStatus = com.team262.moviematch.model.DeckBuildStatus.BUILDING
          and (r.deckBuildToken is null or r.deckBuildExpiresAt is null
               or r.deckBuildExpiresAt <= :now)
        """)
    void expireDeckBuilds(@Param("now") Instant now);
}
