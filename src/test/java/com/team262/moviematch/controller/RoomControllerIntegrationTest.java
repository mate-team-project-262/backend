package com.team262.moviematch.controller;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.team262.moviematch.MySqlTestConfiguration;
import com.team262.moviematch.dto.room.request.CreateRoomRequest;
import com.team262.moviematch.model.ContentType;
import com.team262.moviematch.model.DeckBuildError;
import com.team262.moviematch.model.DeckBuildStatus;
import com.team262.moviematch.model.Participant;
import com.team262.moviematch.model.Room;
import com.team262.moviematch.model.RoomStatus;
import com.team262.moviematch.model.Title;
import com.team262.moviematch.repository.ParticipantRepository;
import com.team262.moviematch.repository.RoomRepository;
import com.team262.moviematch.repository.RoomTitleRepository;
import com.team262.moviematch.repository.VoteRepository;
import com.team262.moviematch.service.ParticipantTokenService;
import com.team262.moviematch.service.RoomService;
import com.team262.moviematch.repository.TitleRepository;
import com.team262.moviematch.service.deck.TitleCatalogImportJob;
import com.team262.moviematch.service.game.GameStartTxService;
import com.team262.moviematch.service.game.StartPlan;
import com.team262.moviematch.util.RoomCodeGenerator;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {
        "tmdb.base-url=https://example.invalid", "tmdb.api-key=test-placeholder",
        "room.max-participants=5", "title.source=stub", "room.deck-build-recovery-cron=-",
        "title.catalog-import-cron=-"
})
@AutoConfigureMockMvc
@Import(MySqlTestConfiguration.class)
class RoomControllerIntegrationTest {
    @Autowired private MockMvc mvc;
    @Autowired private ObjectMapper json;
    @Autowired private RoomRepository rooms;
    @Autowired private ParticipantRepository participants;
    @Autowired private VoteRepository votes;
    @Autowired private RoomService roomService;
    @Autowired private RoomTitleRepository roomTitles;
    @Autowired private GameStartTxService startTx;
    @MockitoBean private Clock clock;
    @MockitoSpyBean private TitleRepository titles;
    @Autowired private TitleCatalogImportJob catalogImport;
    private final AtomicReference<Instant> time =
            new AtomicReference<>(Instant.parse("2026-12-05T12:00:00Z"));
    @MockitoBean private RoomCodeGenerator codeGenerator;
    @MockitoSpyBean private ParticipantTokenService tokenService;

    @BeforeEach
    void setUp() {
        // Database cascades remove participants and genres from previous committed requests.
        rooms.deleteAllInBatch();
        if (titles.count() == 0) {
            for (int run = 0; run < 3; run++) {
                catalogImport.importNextPages();
            }
        }
        when(clock.instant()).thenAnswer(invocation -> time.get());
        when(codeGenerator.generateCode()).thenReturn("K7M2QX");
    }

    @ParameterizedTest
    @ValueSource(strings = {"{\"displayName\":\"Host\"}",
            "{\"displayName\":\"Host\",\"preferences\":null}"})
    void createsHostWithTokenAndModelDefaults(String request) throws Exception {
        doAnswer(invocation -> {
            Participant host = invocation.getArgument(0);
            assertThat(host.getId()).isNull();
            assertThat(host.getTokenHash()).isNull();
            assertThat(participants.count()).isZero();
            return invocation.callRealMethod();
        }).when(tokenService).issueToken(any());

        JsonNode response = create(request);

        assertThat(response.path("status").asText()).isEqualTo("LOBBY");
        assertThat(response.at("/preferences/contentType").asText()).isEqualTo("MOVIES");
        assertThat(response.at("/preferences/genreIds")).isEmpty();
        assertThat(response.at("/preferences/maxDurationMinutes").isNull()).isTrue();
        assertThat(response.has("currentParticipant")).isFalse();
        assertThat(response.at("/participant/id").asLong()).isPositive();
        assertThat(response.at("/participant/displayName").asText()).isEqualTo("Host");
        assertThat(response.at("/participant/host").asBoolean()).isTrue();
        assertThat(UUID.fromString(token(response)).toString()).isEqualTo(token(response));
        assertThat(response.findValues("tokenHash")).isEmpty();
        Participant stored = participants.findByTokenHash(sha256(token(response))).orElseThrow();
        assertThat(stored.getId()).isEqualTo(response.at("/participant/id").asLong());
        assertThat(stored.getTokenCreatedAt()).isNotNull();
        assertThat(stored.getRoom().getCode()).isEqualTo("K7M2QX");
        assertThat(rooms.count()).isEqualTo(1);
        assertThat(participants.count()).isEqualTo(1);
        verify(tokenService).issueToken(any());
    }

    @Test
    void lobbyReturnsPreferencesStatusAndParticipantsWithoutTokens() throws Exception {
        JsonNode created = create("""
                {"displayName":"Host","preferences":{"contentType":"TV_SERIES",
                 "genreIds":[28,35],"maxDurationMinutes":120}}
                """);
        Room room = rooms.findByCodeIgnoreCase("K7M2QX").orElseThrow();
        Participant guest = new Participant(room, "Guest", false, null, null);
        String guestToken = tokenService.issueToken(guest);
        room.setStatus(RoomStatus.VOTING);
        rooms.save(room);

        String body = mvc.perform(get("/rooms/k7m2qx").header("X-Participant-Token", guestToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value("K7M2QX"))
                .andExpect(jsonPath("$.status").value("VOTING"))
                .andExpect(jsonPath("$.preferences.contentType").value("TV_SERIES"))
                .andExpect(jsonPath("$.preferences.maxDurationMinutes").value(120))
                .andExpect(jsonPath("$.participantCount").value(2))
                .andExpect(jsonPath("$.maxParticipants").value(5))
                .andExpect(jsonPath("$.participants.length()").value(2))
                .andExpect(jsonPath("$.participants[0].displayName").value("Host"))
                .andExpect(jsonPath("$.participants[0].host").value(true))
                .andExpect(jsonPath("$.participants[1].id").value(guest.getId()))
                .andExpect(jsonPath("$.participants[1].host").value(false))
                .andReturn().getResponse().getContentAsString();

        JsonNode details = json.readTree(body);
        assertThat(details.at("/preferences/genreIds")).containsExactlyInAnyOrder(
                json.valueToTree(28), json.valueToTree(35));
        assertThat(details.findValues("token")).isEmpty();
        assertThat(body).doesNotContain(token(created), guestToken, "tokenCreatedAt", "tokenHash");
    }

    @Test
    void nullGenresBecomeEmpty() throws Exception {
        JsonNode response = create("""
                {"displayName":"Host","preferences":{"contentType":"MOVIES","genreIds":null}}
                """);
        assertThat(response.at("/preferences/genreIds")).isEmpty();
        mvc.perform(get("/rooms/K7M2QX").header("X-Participant-Token", token(response)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.deckBuildStatus").value("IDLE"))
                .andExpect(jsonPath("$.participantCount").value(1))
                .andExpect(jsonPath("$.preferences.genreIds").isEmpty());
    }

    @ParameterizedTest
    @ValueSource(strings = {"{}", "{\"displayName\":\"  \"}",
            "{\"displayName\":\"ab\"}", "{\"displayName\":\"123456789012345678901\"}",
            "{\"displayName\":\"Host\",\"preferences\":{}}",
            "{\"displayName\":\"Host\",\"preferences\":{\"contentType\":\"MOVIES\",\"genreIds\":[null]}}"})
    void rejectsInvalidRequestsWithoutWrites(String request) throws Exception {
        mvc.perform(post("/rooms").contentType(MediaType.APPLICATION_JSON).content(request))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));
        assertThat(rooms.count()).isZero();
        assertThat(participants.count()).isZero();
    }

    @ParameterizedTest
    @ValueSource(strings = {"", " ", "unknown-token"})
    void rejectsMissingBlankAndUnknownTokens(String token) throws Exception {
        mvc.perform(get("/rooms/K7M2QX").header("X-Participant-Token", token))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("INVALID_TOKEN"));
    }

    @Test
    void rejectsAbsentTokenHeader() throws Exception {
        mvc.perform(get("/rooms/K7M2QX"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("INVALID_TOKEN"));
    }

    @Test
    void rejectsExpiredToken() throws Exception {
        JsonNode response = create("{\"displayName\":\"Host\"}");
        Participant host = participants.findByTokenHash(sha256(token(response))).orElseThrow();
        host.setTokenCreatedAt(LocalDateTime.ofInstant(time.get(), ZoneId.systemDefault()).minusHours(25));
        participants.save(host);
        mvc.perform(get("/rooms/K7M2QX").header("X-Participant-Token", token(response)))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("INVALID_TOKEN"));
    }

    @Test
    void rejectsValidTokenForDifferentRoom() throws Exception {
        JsonNode first = create("{\"displayName\":\"Host\"}");
        when(codeGenerator.generateCode()).thenReturn("ABCD23");
        create("{\"displayName\":\"Other\"}", "ABCD23");
        mvc.perform(get("/rooms/ABCD23").header("X-Participant-Token", token(first)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("WRONG_ROOM"))
                .andExpect(jsonPath("$.participants").doesNotExist());
    }

    @Test
    void returnsNotFoundWithValidToken() throws Exception {
        JsonNode response = create("{\"displayName\":\"Host\"}");
        mvc.perform(get("/rooms/ABCD23").header("X-Participant-Token", token(response)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("ROOM_NOT_FOUND"));
    }

    @Test
    void retriesCodeCollisionInFreshTransaction() throws Exception {
        rooms.saveAndFlush(new Room("K7M2QX"));
        when(codeGenerator.generateCode()).thenReturn("K7M2QX", "ABCD23");
        JsonNode response = create("{\"displayName\":\"Host\"}", "ABCD23");
        assertThat(response.path("code").asText()).isEqualTo("ABCD23");
        assertThat(rooms.count()).isEqualTo(2);
        assertThat(participants.count()).isEqualTo(1);
        verify(codeGenerator, times(2)).generateCode();
        verify(tokenService).issueToken(any());
    }

    @Test
    void stopsAfterFiveCollisionsWithoutCreatingHost() throws Exception {
        rooms.saveAndFlush(new Room("K7M2QX"));
        mvc.perform(post("/rooms").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"displayName\":\"Host\"}"))
                .andExpect(status().isServiceUnavailable());
        verify(codeGenerator, times(5)).generateCode();
        verify(tokenService, times(0)).issueToken(any());
        assertThat(rooms.count()).isEqualTo(1);
        assertThat(participants.count()).isZero();
    }

    @Test
    void rollsBackRoomAndHostWhenTokenIssuanceFailsAfterSaving() {
        doAnswer(invocation -> {
            invocation.callRealMethod();
            throw new IllegalStateException("Token issuance failed");
        }).when(tokenService).issueToken(any());

        assertThrows(IllegalStateException.class,
                () -> roomService.createRoom(new CreateRoomRequest("Host", null)));
        assertThat(rooms.count()).isZero();
        assertThat(participants.count()).isZero();
    }

    @Test
    void doesNotRetryOtherIntegrityErrors() {
        doThrow(new DataIntegrityViolationException("Unrelated constraint"))
                .when(tokenService).issueToken(any());
        assertThrows(DataIntegrityViolationException.class,
                () -> roomService.createRoom(new CreateRoomRequest("Host", null)));
        verify(codeGenerator).generateCode();
        assertThat(rooms.count()).isZero();
        assertThat(participants.count()).isZero();
    }

    @Test
    void guestCanLeaveAndTheirNameCanBeReusedWithANewToken() throws Exception {
        String host = token(create("{\"displayName\":\"Host\"}"));
        String guest = join("Guest");

        mvc.perform(get("/rooms/K7M2QX").header("X-Participant-Token", guest))
                .andExpect(status().isOk());
        mvc.perform(post("/rooms/K7M2QX/leave").header("X-Participant-Token", guest))
                .andExpect(status().isNoContent()).andExpect(content().string(""));
        assertThat(participants.findByTokenHash(sha256(guest))).isEmpty();
        mvc.perform(post("/rooms/K7M2QX/leave").header("X-Participant-Token", guest))
                .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("INVALID_TOKEN"));
        mvc.perform(get("/rooms/K7M2QX").header("X-Participant-Token", guest))
                .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("INVALID_TOKEN"));
        mvc.perform(get("/rooms/K7M2QX").header("X-Participant-Token", host))
                .andExpect(jsonPath("$.participantCount").value(1));
        assertThat(join("Guest")).isNotEqualTo(guest);
    }

    @Test
    void lowestIdTakesOverAndCanStartTheGame() throws Exception {
        String host = token(create("{\"displayName\":\"Host\"}"));
        String next = join("Next");
        join("Later");

        mvc.perform(post("/rooms/K7M2QX/start").header("X-Participant-Token", next))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("NOT_HOST"));
        mvc.perform(post("/rooms/K7M2QX/leave").header("X-Participant-Token", host))
                .andExpect(status().isNoContent());
        mvc.perform(get("/rooms/K7M2QX").header("X-Participant-Token", next))
                .andExpect(jsonPath("$.participants[0].displayName").value("Next"))
                .andExpect(jsonPath("$.participants[0].host").value(true))
                .andExpect(jsonPath("$.participants[1].host").value(false));
        mvc.perform(post("/rooms/K7M2QX/start").header("X-Participant-Token", next))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("VOTING"));
        mvc.perform(post("/rooms/K7M2QX/join").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"displayName\":\"Another\"}"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("ROOM_NOT_JOINABLE"))
                .andExpect(jsonPath("$.message").value("Joining is closed because the game has started or is starting"));
    }

    @Test
    void lastHostDeletesRoomAndTheirTokenStopsWorking() throws Exception {
        String host = token(create("{\"displayName\":\"Host\"}"));
        mvc.perform(post("/rooms/ABCD23/leave").header("X-Participant-Token", host))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("ROOM_NOT_FOUND"));
        mvc.perform(post("/rooms/K7M2QX/leave").header("X-Participant-Token", host))
                .andExpect(status().isNoContent());
        assertThat(rooms.findByCodeIgnoreCase("K7M2QX")).isEmpty();
        assertThat(participants.findByTokenHash(sha256(host))).isEmpty();
        mvc.perform(post("/rooms/K7M2QX/leave").header("X-Participant-Token", host))
                .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("INVALID_TOKEN"));
    }

    @Test
    void leaveRejectsMissingTokenAndTokenFromAnotherRoom() throws Exception {
        String host = token(create("{\"displayName\":\"Host\"}"));
        when(codeGenerator.generateCode()).thenReturn("ABCD23");
        create("{\"displayName\":\"Other\"}", "ABCD23");

        mvc.perform(post("/rooms/K7M2QX/leave"))
                .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("INVALID_TOKEN"));
        mvc.perform(post("/rooms/ABCD23/leave").header("X-Participant-Token", host))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("WRONG_ROOM"));
        assertThat(rooms.count()).isEqualTo(2);
        assertThat(participants.count()).isEqualTo(2);
    }

    @Test
    void leavingRemovesVotesAndFinishesVoting() throws Exception {
        String host = token(create("{\"displayName\":\"Host\"}"));
        String guest = join("Guest");
        Participant leaving = participants.findByTokenHash(sha256(guest)).orElseThrow();
        mvc.perform(post("/rooms/K7M2QX/start").header("X-Participant-Token", host))
                .andExpect(status().isOk());
        String deck = mvc.perform(get("/rooms/K7M2QX/deck").header("X-Participant-Token", host))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        JsonNode cards = json.readTree(deck).path("cards");
        for (JsonNode card : cards) {
            vote(host, card.path("roomTitleId").asLong());
        }
        vote(guest, cards.get(0).path("roomTitleId").asLong());
        Long roomId = leaving.getRoom().getId();
        assertThat(votes.countByParticipantIdAndRoomTitleRoomId(leaving.getId(), roomId)).isEqualTo(1);
        mvc.perform(get("/rooms/K7M2QX/progress").header("X-Participant-Token", host))
                .andExpect(status().isOk()).andExpect(jsonPath("$.allFinished").value(false));

        mvc.perform(post("/rooms/K7M2QX/leave").header("X-Participant-Token", guest))
                .andExpect(status().isNoContent());

        assertThat(votes.countByParticipantIdAndRoomTitleRoomId(leaving.getId(), roomId)).isZero();
        assertThat(votes.count()).isEqualTo(cards.size());
        mvc.perform(get("/rooms/K7M2QX/progress").header("X-Participant-Token", host))
                .andExpect(status().isOk()).andExpect(jsonPath("$.allFinished").value(true));
        mvc.perform(get("/rooms/K7M2QX").header("X-Participant-Token", host))
                .andExpect(jsonPath("$.status").value("FINISHED"));
        mvc.perform(post("/rooms/K7M2QX/leave").header("X-Participant-Token", host))
                .andExpect(status().isNoContent());
        assertThat(rooms.findByCodeIgnoreCase("K7M2QX")).isEmpty();
        assertThat(votes.count()).isZero();
    }

    @Test
    void concurrentLeaveJoinAndStartKeepOneHostAndAConsistentRoom() throws Exception {
        String host = token(create("{\"displayName\":\"Host\"}"));
        String next = join("Next");
        join("Later");
        CountDownLatch startTogether = new CountDownLatch(1);
        try (var requests = Executors.newFixedThreadPool(3)) {
            var leave = requests.submit(() -> {
                startTogether.await();
                return mvc.perform(post("/rooms/K7M2QX/leave").header("X-Participant-Token", host))
                        .andReturn().getResponse().getStatus();
            });
            var join = requests.submit(() -> {
                startTogether.await();
                return mvc.perform(post("/rooms/K7M2QX/join").contentType(MediaType.APPLICATION_JSON)
                                .content("{\"displayName\":\"Another\"}"))
                        .andReturn().getResponse().getStatus();
            });
            var start = requests.submit(() -> {
                startTogether.await();
                return mvc.perform(post("/rooms/K7M2QX/start").header("X-Participant-Token", host))
                        .andReturn().getResponse().getStatus();
            });
            startTogether.countDown();
            assertThat(leave.get(15, TimeUnit.SECONDS)).isEqualTo(204);
            int joinStatus = join.get(15, TimeUnit.SECONDS);
            int startStatus = start.get(15, TimeUnit.SECONDS);
            assertThat(startStatus).isIn(200, 401);
            assertThat(joinStatus).isIn(201, 409);
            if (startStatus == 401) {
                assertThat(joinStatus).isEqualTo(201);
            }
            Room room = rooms.findByCodeIgnoreCase("K7M2QX").orElseThrow();
            assertThat(room.getStatus()).isEqualTo(startStatus == 200 ? RoomStatus.VOTING : RoomStatus.LOBBY);
            var remaining = participants.findAllByRoomIdOrderByIdAsc(room.getId());
            assertThat(remaining).hasSize(joinStatus == 201 ? 3 : 2);
            assertThat(remaining.stream().filter(Participant::isHost).map(Participant::getId))
                    .containsExactly(tokenService.requireParticipant(next).getId());
            assertThat(participants.findByTokenHash(sha256(host))).isEmpty();
        }
    }

    @Test
    void persistedClaimExpiresInGetAndCanBeRetriedBeforeRecoveryRuns() throws Exception {
        String host = prepareGame();
        StartPlan abandoned = startTx.claimStart("K7M2QX", participants.findByTokenHash(sha256(host)).orElseThrow());

        assertThat(currentRoom().getDeckBuildExpiresAt()).isEqualTo(abandoned.expiresAt());
        assertThat(currentRoom().getDeckBuildToken()).isEqualTo(abandoned.token());
        assertThat(roomTitles.countByRoomId(abandoned.roomId())).isZero();
        expectLobbyStatus(host, "BUILDING", null);

        time.set(abandoned.expiresAt());
        expectLobbyStatus(host, "FAILED", "TIMEOUT");
        assertThat(currentRoom().getDeckBuildStatus()).isEqualTo(DeckBuildStatus.BUILDING);

        start(host).andExpect(status().isOk()).andExpect(jsonPath("$.deckSize").value(20));
        mvc.perform(get("/rooms/K7M2QX").header("X-Participant-Token", host))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("VOTING"))
                .andExpect(jsonPath("$.deckBuildStatus").value("READY"))
                .andExpect(jsonPath("$.deckBuildError").hasJsonPath())
                .andExpect(jsonPath("$.deckBuildError").value(org.hamcrest.Matchers.nullValue()));
        assertThat(roomTitles.countByRoomId(abandoned.roomId())).isEqualTo(20);
        assertThat(currentRoom().getDeckBuildToken()).isNull();
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void recoveryFailsExpiredAndIncompleteClaims(boolean missingToken) throws Exception {
        String host = prepareGame();
        StartPlan abandoned = startTx.claimStart("K7M2QX", participants.findByTokenHash(sha256(host)).orElseThrow());
        startTx.recoverExpiredBuilds();
        assertThat(currentRoom().getDeckBuildStatus()).isEqualTo(DeckBuildStatus.BUILDING);

        Room legacy = new Room("ABCD23");
        legacy.beginDeckBuild(missingToken ? null : "legacy",
                missingToken ? abandoned.expiresAt().plusSeconds(120) : null);
        rooms.saveAndFlush(legacy);

        time.set(abandoned.expiresAt());
        startTx.recoverExpiredBuilds();
        for (Long roomId : List.of(abandoned.roomId(), legacy.getId())) {
            Room recovered = rooms.findById(roomId).orElseThrow();
            assertThat(recovered.getStatus()).isEqualTo(RoomStatus.LOBBY);
            assertThat(recovered.getDeckBuildStatus()).isEqualTo(DeckBuildStatus.FAILED);
            assertThat(recovered.deckBuildErrorAt(abandoned.expiresAt())).isEqualTo(DeckBuildError.TIMEOUT);
            assertThat(recovered.getDeckBuildToken()).isNull();
        }
    }

    @Test
    void timeoutFromLateSuccessCommitsFailureBeforeReturningConflict() throws Exception {
        String host = prepareGame();
        List<Long> titleIds = localMovieDeckIds();
        doAnswer(invocation -> {
            time.updateAndGet(now -> now.plusSeconds(120));
            return titleIds;
        }).when(titles).findRandomDeckIds(any(), anyInt(), any(), anyBoolean(), any(), any());

        start(host).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("START_FAILED"))
                .andExpect(jsonPath("$.fieldErrors").isEmpty());
        assertThat(currentRoom().getDeckBuildStatus()).isEqualTo(DeckBuildStatus.FAILED);
        expectLobbyStatus(host, "FAILED", "TIMEOUT");
        assertThat(roomTitles.countByRoomId(currentRoom().getId())).isZero();
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void lateCatalogReadCannotChangeRetry(boolean catalogReadFails) throws Exception {
        String host = prepareGame();
        List<Long> titleIds = localMovieDeckIds();
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        doAnswer(invocation -> {
            entered.countDown();
            assertThat(release.await(10, TimeUnit.SECONDS)).isTrue();
            if (catalogReadFails) {
                throw new DataAccessResourceFailureException("catalog unavailable");
            }
            return titleIds;
        }).when(titles).findRandomDeckIds(any(), anyInt(), any(), anyBoolean(), any(), any());

        try (var requests = Executors.newSingleThreadExecutor()) {
            var original = requests.submit(() -> start(host));
            StartPlan retry;
            try {
                assertThat(entered.await(10, TimeUnit.SECONDS)).isTrue();
                String originalToken = currentRoom().getDeckBuildToken();
                assertThat(originalToken).isNotBlank();
                time.updateAndGet(now -> now.plusSeconds(120));
                retry = startTx.claimStart("K7M2QX", participants.findByTokenHash(sha256(host)).orElseThrow());
                assertThat(retry.token()).isNotEqualTo(originalToken);
            } finally {
                release.countDown();
            }

            original.get(10, TimeUnit.SECONDS).andExpect(status().isConflict())
                    .andExpect(jsonPath("$.code").value("START_FAILED"));
            assertThat(currentRoom().getDeckBuildToken()).isEqualTo(retry.token());
            expectLobbyStatus(host, "BUILDING", null);
            assertThat(roomTitles.countByRoomId(retry.roomId())).isZero();
        }
    }

    @Test
    void parallelStartsSaveOneDeck() throws Exception {
        String host = prepareGame();
        List<Long> titleIds = localMovieDeckIds();
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        doAnswer(invocation -> {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            entered.countDown();
            assertThat(release.await(10, TimeUnit.SECONDS)).isTrue();
            return titleIds;
        }).when(titles).findRandomDeckIds(any(), anyInt(), any(), anyBoolean(), any(), any());

        try (var requests = Executors.newSingleThreadExecutor()) {
            var first = requests.submit(() -> start(host));
            try {
                assertThat(entered.await(10, TimeUnit.SECONDS)).isTrue();
                start(host).andExpect(status().isConflict())
                        .andExpect(jsonPath("$.code").value("ROOM_ALREADY_STARTED"));
            } finally {
                release.countDown();
            }
            first.get(10, TimeUnit.SECONDS).andExpect(status().isOk());
        }

        verify(titles).findRandomDeckIds(any(), anyInt(), any(), anyBoolean(), any(), any());
        assertThat(currentRoom().getStatus()).isEqualTo(RoomStatus.VOTING);
        assertThat(roomTitles.countByRoomId(currentRoom().getId())).isEqualTo(20);
    }

    @Test
    void tooFewLocalTitlesLeavesLobbyWithoutPartialDeck() throws Exception {
        String host = token(create("""
                {"displayName":"Host","preferences":{
                    "contentType":"MOVIES","genreIds":[28],"maxDurationMinutes":120
                }}
                """));
        join("Guest");

        start(host).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("NOT_ENOUGH_TITLES"));
        expectLobbyStatus(host, "FAILED", "NOT_ENOUGH_TITLES");
        assertThat(roomTitles.countByRoomId(currentRoom().getId())).isZero();
    }

    private List<Long> localMovieDeckIds() {
        return titles.findAll().stream().filter(title -> title.getMediaType() == ContentType.MOVIES)
                .map(Title::getId).limit(20).toList();
    }

    private String prepareGame() throws Exception {
        String host = token(create("{\"displayName\":\"Host\"}"));
        join("Guest");
        return host;
    }

    private Room currentRoom() {
        return rooms.findByCodeIgnoreCase("K7M2QX").orElseThrow();
    }

    private ResultActions start(String host) throws Exception {
        return mvc.perform(post("/rooms/K7M2QX/start").header("X-Participant-Token", host));
    }

    private void expectLobbyStatus(String host, String buildStatus, String error) throws Exception {
        mvc.perform(get("/rooms/K7M2QX").header("X-Participant-Token", host))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("LOBBY"))
                .andExpect(jsonPath("$.deckBuildStatus").value(buildStatus))
                .andExpect(jsonPath("$.deckBuildError").hasJsonPath())
                .andExpect(jsonPath("$.deckBuildError").value(error));
    }

    private String join(String name) throws Exception {
        String response = mvc.perform(post("/rooms/K7M2QX/join").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"displayName\":\"%s\"}".formatted(name)))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        JsonNode joined = json.readTree(response);
        String rawToken = joined.at("/currentParticipant/token").asText();
        assertThat(UUID.fromString(rawToken).toString()).isEqualTo(rawToken);
        assertThat(joined.findValues("tokenHash")).isEmpty();
        assertThat(participants.findByTokenHash(sha256(rawToken)))
                .map(Participant::getId)
                .contains(joined.at("/currentParticipant/id").asLong());
        return rawToken;
    }

    private static String sha256(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException exception) {
            throw new AssertionError(exception);
        }
    }

    private void vote(String token, long cardId) throws Exception {
        mvc.perform(post("/rooms/K7M2QX/votes").header("X-Participant-Token", token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"roomTitleId\":%d,\"isLiked\":true}".formatted(cardId)))
                .andExpect(status().isOk());
    }

    private JsonNode create(String request) throws Exception {
        return create(request, "K7M2QX");
    }

    private JsonNode create(String request, String expectedCode) throws Exception {
        String response = mvc.perform(post("/rooms").contentType(MediaType.APPLICATION_JSON)
                        .content(request))
                .andExpect(status().isCreated())
                .andExpect(header().string("Location", "/rooms/" + expectedCode))
                .andReturn().getResponse().getContentAsString();
        return json.readTree(response);
    }

    private String token(JsonNode response) {
        return response.at("/participant/token").asText();
    }
}
