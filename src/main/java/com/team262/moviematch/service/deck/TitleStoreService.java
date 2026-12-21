package com.team262.moviematch.service.deck;

import com.team262.moviematch.model.Title;
import com.team262.moviematch.repository.TitleRepository;
import com.team262.moviematch.source.TmdbTitle;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
public class TitleStoreService {

    private final TitleRepository titleRepository;
    private final TitleWriter titleWriter;

    public Long findOrCreate(TmdbTitle title) {
        return titleRepository.findByTmdbIdAndMediaType(title.tmdbId(), title.mediaType())
                .map(existing -> {
                    if (existing.getVoteCount() == null && title.voteCount() != null) {
                        titleRepository.initializeVoteCount(existing.getId(), title.voteCount());
                    }
                    return existing.getId();
                })
                .orElseGet(() -> createOrReadWinner(title));
    }

    private Long createOrReadWinner(TmdbTitle title) {
        try {
            return titleWriter.create(title);
        } catch (DataIntegrityViolationException e) {
            return titleRepository.findByTmdbIdAndMediaType(title.tmdbId(), title.mediaType())
                    .map(Title::getId)
                    .orElseThrow(() -> e);
        }
    }
}
