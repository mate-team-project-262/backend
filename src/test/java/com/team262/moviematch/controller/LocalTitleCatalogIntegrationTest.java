package com.team262.moviematch.controller;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.team262.moviematch.exception.ex.ExternalServiceException;
import com.team262.moviematch.model.ContentType;
import com.team262.moviematch.model.StoredGenre;
import com.team262.moviematch.model.Title;
import com.team262.moviematch.repository.RoomRepository;
import com.team262.moviematch.repository.RoomTitleRepository;
import com.team262.moviematch.repository.TitleRepository;
import com.team262.moviematch.service.deck.TitleCatalogImportJob;
import com.team262.moviematch.source.TitleSource;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.domain.Limit;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {
        "title.source=stub", "title.catalog-import-cron=-", "room.deck-build-recovery-cron=-",
        "spring.liquibase.change-log=classpath:db/changelog/account-h2.yaml",
        "spring.jpa.hibernate.ddl-auto=none", "spring.datasource.driver-class-name=org.h2.Driver",
        "spring.datasource.url=jdbc:h2:mem:title-catalog;MODE=MySQL;DB_CLOSE_DELAY=-1",
        "spring.datasource.username=sa", "spring.datasource.password="
})
@AutoConfigureMockMvc
class LocalTitleCatalogIntegrationTest {
    private static final String TOKEN = "X-Participant-Token";

    @Autowired private MockMvc mvc;
    @Autowired private ObjectMapper json;
    @Autowired private TitleCatalogImportJob importer;
    @Autowired private TitleRepository titles;
    @Autowired private RoomRepository rooms;
    @Autowired private RoomTitleRepository roomTitles;
    @MockitoSpyBean private TitleSource source;

    @Test
    void importsAndStartsWithMatchingLocalCardsDuringProviderOutage() throws Exception {
        Title legacy = saveMovie(9000001L, null);
        assertThat(count(ContentType.MOVIES, 18, 90)).isZero();

        doThrow(new ExternalServiceException()).doCallRealMethod()
                .when(source).getDetails(ContentType.MOVIES, 9000002L);
        importer.importNextPages();
        assertThat(titles.findByTmdbIdAndMediaType(9000002L, ContentType.MOVIES)).isEmpty();
        assertThat(titles.findByTmdbIdAndMediaType(9000003L, ContentType.MOVIES)).isPresent();
        assertThat(titles.count()).isEqualTo(39);
        for (int run = 0; run < 4; run++) {
            importer.importNextPages();
        }
        assertThat(titles.count()).isEqualTo(48);
        verify(source, times(2)).getDetails(ContentType.MOVIES, 9000002L);
        verify(source, times(49)).getDetails(any(), anyLong());

        Title backfilled = titles.findByTmdbIdAndMediaType(legacy.getTmdbId(), ContentType.MOVIES).orElseThrow();
        assertThat(backfilled.getId()).isEqualTo(legacy.getId());
        assertThat(backfilled.getVoteCount()).isEqualTo(200);
        saveMovie(9000100L, null);
        saveMovie(9000101L, 99);

        assertThat(count(ContentType.MOVIES, 18, 90)).isEqualTo(3);
        assertThat(count(ContentType.MOVIES, 18, 120)).isEqualTo(15);
        assertThat(count(ContentType.MOVIES, 18, 150)).isEqualTo(24);
        assertThat(count(ContentType.MOVIES, 35, 150)).isEqualTo(8);
        assertThat(count(ContentType.TV_SERIES, 18, 90)).isEqualTo(24);
        assertThat(count(ContentType.TV_SERIES, 35, 90)).isEqualTo(8);

        doThrow(new ExternalServiceException()).when(source).discover(any(), any(), anyInt());
        importer.importNextPages();
        assertThat(titles.count()).isEqualTo(50);
        clearInvocations(source);

        JsonNode created = create("TV_SERIES", "[35,18]", 90);
        String code = created.path("code").asText();
        String host = created.at("/participant/token").asText();
        String guest = join(code);
        assertThat(roomTitles.countByRoomId(roomId(code))).isZero();

        start(code, host).andExpect(status().isOk()).andExpect(jsonPath("$.deckSize").value(20));
        JsonNode cards = deck(code, host);
        assertThat(cards.size()).isEqualTo(20);
        assertThat(cards).isEqualTo(deck(code, guest));
        assertThat(roomTitles.findAllByRoomIdOrderByPositionAsc(roomId(code)))
                .extracting(card -> card.getTitle().getId()).doesNotHaveDuplicates();
        assertThat(roomTitles.findAllByRoomIdOrderByPositionAsc(roomId(code)))
                .allSatisfy(card -> {
                    Title stored = card.getTitle();
                    assertThat(stored.getMediaType()).isEqualTo(ContentType.TV_SERIES);
                    assertThat(stored.getRuntimeMinutes()).isBetween(1, 90);
                    assertThat(stored.getVoteCount()).isGreaterThanOrEqualTo(100);
                });

        JsonNode shortPool = create("MOVIES", "[18]", 90);
        String shortCode = shortPool.path("code").asText();
        String shortHost = shortPool.at("/participant/token").asText();
        join(shortCode);
        start(shortCode, shortHost).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("NOT_ENOUGH_TITLES"));
        mvc.perform(get("/rooms/{code}", shortCode).header(TOKEN, shortHost)).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("LOBBY"))
                .andExpect(jsonPath("$.deckBuildStatus").value("FAILED"))
                .andExpect(jsonPath("$.deckBuildError").value("NOT_ENOUGH_TITLES"));
        assertThat(roomTitles.countByRoomId(roomId(shortCode))).isZero();
        verifyNoInteractions(source);
    }

    private Title saveMovie(long tmdbId, Integer votes) {
        Title title = new Title(tmdbId, ContentType.MOVIES, "Existing card");
        title.setVoteCount(votes);
        title.setRuntimeMinutes(85);
        title.setPosterPath("/existing.jpg");
        title.setOverview("Existing overview");
        title.getGenres().add(new StoredGenre(18, "Drama"));
        return titles.save(title);
    }

    private int count(ContentType type, int genre, int duration) {
        return titles.findRandomDeckIds(type, 100, duration, false, Set.of(genre), Limit.of(100)).size();
    }

    private JsonNode create(String type, String genres, int duration) throws Exception {
        return body(mvc.perform(post("/rooms").contentType(MediaType.APPLICATION_JSON).content("""
                {"displayName":"Host","preferences":{
                    "contentType":"%s","genreIds":%s,"maxDurationMinutes":%d
                }}
                """.formatted(type, genres, duration))).andExpect(status().isCreated()));
    }

    private String join(String code) throws Exception {
        return body(mvc.perform(post("/rooms/{code}/join", code).contentType(MediaType.APPLICATION_JSON)
                .content("{\"displayName\":\"Guest\"}")).andExpect(status().isCreated()))
                .at("/currentParticipant/token").asText();
    }

    private ResultActions start(String code, String host) throws Exception {
        return mvc.perform(post("/rooms/{code}/start", code).header(TOKEN, host));
    }

    private JsonNode deck(String code, String token) throws Exception {
        return body(mvc.perform(get("/rooms/{code}/deck", code).header(TOKEN, token))
                .andExpect(status().isOk())).path("cards");
    }

    private Long roomId(String code) {
        return rooms.findByCodeIgnoreCase(code).orElseThrow().getId();
    }

    private JsonNode body(ResultActions result) throws Exception {
        return json.readTree(result.andReturn().getResponse().getContentAsString());
    }
}
