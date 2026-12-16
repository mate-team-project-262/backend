package com.team262.moviematch.repository;

import com.team262.moviematch.model.Room;
import jakarta.persistence.LockModeType;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface RoomRepository extends JpaRepository<Room, Long> {
    @Query(value = """
            select id from rooms where created_at < :cutoff
            order by created_at, id limit :batchSize for update
            """, nativeQuery = true)
    List<Long> lockExpiredIds(@Param("cutoff") Instant cutoff, @Param("batchSize") int batchSize);

    Optional<Room> findByCodeIgnoreCase(String code);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    Optional<Room> findLockedById(Long id);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    Optional<Room> findLockedByCodeIgnoreCase(String code);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("""
        select r from Room r
        where r.status = com.team262.moviematch.model.RoomStatus.LOBBY
          and r.deckBuildStatus = com.team262.moviematch.model.DeckBuildStatus.BUILDING
          and (r.deckBuildToken is null or r.deckBuildExpiresAt is null
               or r.deckBuildExpiresAt <= :now)
        order by r.id
        """)
    List<Room> findLockedExpiredDeckBuilds(@Param("now") Instant now);
}
