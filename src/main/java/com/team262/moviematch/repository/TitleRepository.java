package com.team262.moviematch.repository;

import com.team262.moviematch.model.ContentType;
import com.team262.moviematch.model.Title;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.springframework.data.domain.Limit;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.transaction.annotation.Transactional;

public interface TitleRepository extends JpaRepository<Title, Long> {
    Optional<Title> findByTmdbIdAndMediaType(Long tmdbId, ContentType mediaType);

    @Query("""
            select t.tmdbId from Title t
            where t.mediaType = :mediaType and t.tmdbId in :tmdbIds and t.voteCount >= :minVoteCount
            """)
    Set<Long> findVerifiedTmdbIds(ContentType mediaType, Collection<Long> tmdbIds, int minVoteCount);

    @Modifying
    @Transactional
    @Query("update Title t set t.voteCount = :voteCount where t.id = :id and t.voteCount is null")
    void initializeVoteCount(Long id, int voteCount);

    @Query("""
            select t.id from Title t
            where t.mediaType = :mediaType and t.voteCount >= :minVoteCount
              and trim(t.title) <> '' and trim(t.overview) <> '' and trim(t.posterPath) <> ''
              and (:maxDuration is null or (t.runtimeMinutes > 0 and t.runtimeMinutes <= :maxDuration))
              and (:anyGenre = true or exists (
                  select 1 from Title candidate join candidate.genres genre
                  where candidate.id = t.id and genre.id in :genreIds
              ))
            order by function('rand')
            """)
    List<Long> findRandomDeckIds(ContentType mediaType, int minVoteCount, Integer maxDuration,
                                 boolean anyGenre, Set<Integer> genreIds, Limit limit);
}
