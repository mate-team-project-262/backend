package com.team262.moviematch.service.deck;

import com.team262.moviematch.exception.ex.ExternalServiceException;
import com.team262.moviematch.model.ContentType;
import com.team262.moviematch.model.Title;
import com.team262.moviematch.repository.TitleRepository;
import com.team262.moviematch.source.DiscoverFilters;
import com.team262.moviematch.source.DiscoverPage;
import com.team262.moviematch.source.TitleCandidate;
import com.team262.moviematch.source.TitleSource;
import com.team262.moviematch.source.TmdbTitle;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

@Slf4j
@Component
@RequiredArgsConstructor
public class TitleCatalogImportJob {
    private static final int MAX_DISCOVER_PAGE = 500;
    private static final DiscoverFilters ALL_LENGTHS =
            new DiscoverFilters(Set.of(), null, Title.MIN_DECK_VOTE_COUNT);
    private static final DiscoverFilters SHORT_TITLES =
            new DiscoverFilters(Set.of(), 90, Title.MIN_DECK_VOTE_COUNT);

    private final TitleSource source;
    private final TitleRepository titles;
    private final TitleStoreService titleStore;
    private final Map<ContentType, Integer> nextBroadPage = new EnumMap<>(ContentType.class);
    private final Map<ContentType, Integer> nextShortPage = new EnumMap<>(ContentType.class);
    private boolean shortRun;

    @Scheduled(cron = "${title.catalog-import-cron:0 * * * * *}")
    public void importNextPages() {
        DiscoverFilters filters = shortRun ? SHORT_TITLES : ALL_LENGTHS;
        Map<ContentType, Integer> pages = shortRun ? nextShortPage : nextBroadPage;
        shortRun = !shortRun;
        for (ContentType type : ContentType.values()) {
            int page = pages.getOrDefault(type, 1);
            DiscoverPage result;
            try {
                result = source.discover(type, filters, page);
            } catch (ExternalServiceException e) {
                log.warn("Title catalog discovery failed for {} on page {} (max duration {}): {}",
                        type, page, filters.maxDurationMinutes(), e.getMessage());
                continue;
            }
            pages.put(type, page < Math.min(result.totalPages(), MAX_DISCOVER_PAGE) ? page + 1 : 1);
            importPage(type, result);
        }
    }

    private void importPage(ContentType type, DiscoverPage page) {
        List<Long> ids = page.items().stream()
                .filter(item -> StringUtils.hasText(item.posterPath()) && StringUtils.hasText(item.overview()))
                .map(TitleCandidate::tmdbId).distinct().toList();
        if (ids.isEmpty()) {
            return;
        }
        Set<Long> verifiedIds = titles.findVerifiedTmdbIds(type, ids, Title.MIN_DECK_VOTE_COUNT);
        for (Long id : ids) {
            if (verifiedIds.contains(id)) {
                continue;
            }
            TmdbTitle title;
            try {
                title = source.getDetails(type, id);
            } catch (ExternalServiceException e) {
                log.warn("Title catalog details failed for {} with TMDB ID {}: {}", type, id, e.getMessage());
                continue;
            }
            if (title.voteCount() != null && title.voteCount() >= Title.MIN_DECK_VOTE_COUNT
                    && StringUtils.hasText(title.title()) && StringUtils.hasText(title.posterPath())
                    && StringUtils.hasText(title.overview())) {
                titleStore.findOrCreate(title);
            }
        }
    }
}
