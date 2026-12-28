package com.team262.moviematch.service.lobby;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.team262.moviematch.dto.room.request.JoinRoomRequest;
import com.team262.moviematch.model.ContentType;
import com.team262.moviematch.model.DeckBuildError;
import com.team262.moviematch.model.DeckBuildStatus;
import com.team262.moviematch.model.Participant;
import com.team262.moviematch.model.Room;
import com.team262.moviematch.model.Title;
import com.team262.moviematch.repository.RoomRepository;
import com.team262.moviematch.repository.TitleRepository;
import com.team262.moviematch.security.ParticipantTokenFilter;
import com.team262.moviematch.service.ParticipantTokenService;
import com.team262.moviematch.service.RoomService;
import com.team262.moviematch.service.game.GameStartTxService;
import com.team262.moviematch.service.game.StartPlan;
import jakarta.servlet.AsyncEvent;
import jakarta.servlet.AsyncListener;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.LongStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockAsyncContext;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.support.TransactionTemplate;

@SpringBootTest(properties = {
        "title.source=stub", "title.catalog-import-cron=-", "room.deck-build-recovery-cron=-",
        "spring.datasource.url=jdbc:h2:mem:lobby-streams;MODE=MySQL;DB_CLOSE_DELAY=-1",
        "spring.datasource.driver-class-name=org.h2.Driver",
        "spring.datasource.username=sa", "spring.datasource.password=",
        "spring.jpa.hibernate.ddl-auto=none",
        "spring.liquibase.change-log=classpath:db/changelog/account-h2.yaml"
})
@AutoConfigureMockMvc
class LobbyStreamsIntegrationTest {
    private static final Instant NOW = Instant.parse("2026-12-08T12:00:00Z");
    private static final String READY = "event:ready\ndata:{}\n\n";
    private static final String CHANGED = "event:room.changed\ndata:{}\n\n";
    private static final String HEARTBEAT = ":heartbeat\n\n";
    private static final String TOKEN_HEADER = ParticipantTokenFilter.HEADER;

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired RoomRepository rooms;
    @MockitoSpyBean TitleRepository titles;
    @Autowired RoomService roomService;
    @Autowired GameStartTxService startTx;
    @Autowired TransactionTemplate transactions;
    @Autowired LobbyStreams streams;
    @MockitoSpyBean ParticipantTokenService tokens;
    @MockitoBean Clock clock;

    private final List<MockAsyncContext> openRequests = new ArrayList<>();

    @BeforeEach
    void setUp() {
        when(clock.instant()).thenReturn(NOW);
        rooms.deleteAllInBatch();
    }

    @AfterEach
    void closeRequests() {
        openRequests.forEach(MockAsyncContext::complete);
    }

    @Test
    void rejectsInvalidMembershipBeforeOpeningTheStream() throws Exception {
        accessError(events("ABC234"), 401, "INVALID_TOKEN");
        accessError(events("ABC234").header(TOKEN_HEADER, "unknown"), 401, "INVALID_TOKEN");

        String host = host("ABC234");
        host("DEF456");
        accessError(events("DEF456").header(TOKEN_HEADER, host), 403, "WRONG_ROOM");
        accessError(events("XXX999").header(TOKEN_HEADER, host), 404, "ROOM_NOT_FOUND");

        Instant expiresAt = tokens.expiresAt(tokens.requireParticipant(host));
        when(clock.instant()).thenReturn(expiresAt);
        accessError(events("ABC234").header(TOKEN_HEADER, host), 401, "INVALID_TOKEN");
    }

    @Test
    void deliversCommittedChangesAndClosesEveryTabOfTheDepartingHost() throws Exception {
        String host = host("ABC234");
        String guest = join("ABC234", "Guest");
        String other = host("DEF456");
        MvcResult hostStream = subscribe("ABC234", host);
        MvcResult secondHostStream = subscribe("ABC234", host);
        MvcResult guestStream = subscribe("ABC234", guest);
        MvcResult otherStream = subscribe("DEF456", other);

        transactions.executeWithoutResult(transaction -> {
            roomService.joinRoom("ABC234", new JoinRoomRequest("Rolled back"));
            transaction.setRollbackOnly();
        });
        streams.heartbeat();
        awaitBody(hostStream, READY + HEARTBEAT);
        awaitBody(guestStream, READY + HEARTBEAT);
        awaitBody(secondHostStream, READY + HEARTBEAT);
        awaitBody(otherStream, READY + HEARTBEAT);

        join("ABC234", "Next");
        awaitBody(guestStream, READY + HEARTBEAT + CHANGED);
        awaitBody(hostStream, READY + HEARTBEAT + CHANGED);
        awaitBody(secondHostStream, READY + HEARTBEAT + CHANGED);
        assertThat(body(otherStream)).isEqualTo(READY + HEARTBEAT);
        mvc.perform(get("/rooms/ABC234").header(TOKEN_HEADER, guest))
                .andExpect(status().isOk()).andExpect(jsonPath("$.participantCount").value(3));

        mvc.perform(post("/rooms/ABC234/leave").header(TOKEN_HEADER, host))
                .andExpect(status().isNoContent());
        expectClosed(hostStream);
        expectClosed(secondHostStream);
        assertThat(body(hostStream)).isEqualTo(READY + HEARTBEAT + CHANGED);
        assertThat(body(secondHostStream)).isEqualTo(READY + HEARTBEAT + CHANGED);
        awaitBody(guestStream, READY + HEARTBEAT + CHANGED + CHANGED);
        accessError(events("ABC234").header(TOKEN_HEADER, host), 401, "INVALID_TOKEN");
        mvc.perform(get("/rooms/ABC234").header(TOKEN_HEADER, guest))
                .andExpect(status().isOk()).andExpect(jsonPath("$.participants[0].displayName").value("Guest"))
                .andExpect(jsonPath("$.participants[0].host").value(true));
    }

    @Test
    void sendsFinalChangeBeforeClosingEveryTabOnRoomDeletion() throws Exception {
        String host = host("ABC234");
        String other = host("DEF456");
        MvcResult firstTab = subscribe("ABC234", host);
        MvcResult secondTab = subscribe("ABC234", host);
        MvcResult otherStream = subscribe("DEF456", other);

        mvc.perform(post("/rooms/ABC234/leave").header(TOKEN_HEADER, host))
                .andExpect(status().isNoContent());
        expectClosed(firstTab);
        expectClosed(secondTab);
        assertThat(body(firstTab)).isEqualTo(READY + CHANGED);
        assertThat(body(secondTab)).isEqualTo(READY + CHANGED);
        assertThat(rooms.findByCodeIgnoreCase("ABC234")).isEmpty();

        streams.heartbeat();
        awaitBody(otherStream, READY + HEARTBEAT);
        accessError(get("/rooms/ABC234").header(TOKEN_HEADER, host), 401, "INVALID_TOKEN");
        accessError(get("/rooms/ABC234").header(TOKEN_HEADER, other), 404, "ROOM_NOT_FOUND");
    }

    @Test
    void sendsVotingChangeAndReconnectReadsCurrentState() throws Exception {
        String host = host("ABC234");
        String guest = join("ABC234", "Guest");
        MvcResult hostStream = subscribe("ABC234", host);
        MvcResult guestStream = subscribe("ABC234", guest);
        ((MockAsyncContext) guestStream.getRequest().getAsyncContext()).complete();

        List<Long> titleIds = titles.saveAll(LongStream.rangeClosed(1, 20)
                .mapToObj(id -> new Title(id, ContentType.MOVIES, "Movie " + id)).toList())
                .stream().map(Title::getId).toList();
        Participant participant = tokens.requireParticipant(host);
        StartPlan plan = startTx.claimStart("ABC234", participant);
        awaitBody(hostStream, READY + CHANGED);
        expectDeckBuildStatus("ABC234", guest, "BUILDING", null);

        startTx.completeStart(plan, titleIds);
        awaitBody(hostStream, READY + CHANGED + CHANGED);
        assertThat(body(guestStream)).isEqualTo(READY);

        subscribe("ABC234", guest);
        mvc.perform(get("/rooms/ABC234").header(TOKEN_HEADER, guest))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("VOTING"))
                .andExpect(jsonPath("$.deckBuildStatus").value("READY"))
                .andExpect(jsonPath("$.deckBuildError").hasJsonPath())
                .andExpect(jsonPath("$.deckBuildError").value(org.hamcrest.Matchers.nullValue()));
    }

    @Test
    void sendsFailedAfterPreparationFailureAndSuppressesRolledBackClaim() throws Exception {
        String host = host("ABC234");
        String guest = join("ABC234", "Guest");
        Participant participant = tokens.requireParticipant(host);
        MvcResult stream = subscribe("ABC234", guest);

        transactions.executeWithoutResult(transaction -> {
            startTx.claimStart("ABC234", participant);
            transaction.setRollbackOnly();
        });
        streams.heartbeat();
        awaitBody(stream, READY + HEARTBEAT);
        expectDeckBuildStatus("ABC234", guest, "IDLE", null);

        doAnswer(query -> {
            awaitBody(stream, READY + HEARTBEAT + CHANGED);
            return List.of();
        }).when(titles).findRandomDeckIds(any(), anyInt(), any(), anyBoolean(), any(), any());
        mvc.perform(post("/rooms/ABC234/start").header(TOKEN_HEADER, host))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("NOT_ENOUGH_TITLES"));
        awaitBody(stream, READY + HEARTBEAT + CHANGED + CHANGED);
        expectDeckBuildStatus("ABC234", guest, "FAILED", "NOT_ENOUGH_TITLES");
        StartPlan retry = startTx.claimStart("ABC234", participant);
        expectDeckBuildStatus("ABC234", guest, "BUILDING", null);
        assertThat(startTx.markBuildFailed(retry, DeckBuildError.START_FAILED)).isFalse();
        expectDeckBuildStatus("ABC234", guest, "FAILED", "START_FAILED");
    }

    @Test
    void recoveryNotifiesOnlyCommittedExpiredBuildsAndIgnoresStaleFailures() throws Exception {
        String host = host("ABC234");
        String guest = join("ABC234", "Guest");
        String other = host("DEF456");
        join("DEF456", "Other guest");
        Participant participant = tokens.requireParticipant(host);
        StartPlan expired = startTx.claimStart("ABC234", participant);
        when(clock.instant()).thenReturn(NOW.plusSeconds(30));
        StartPlan active = startTx.claimStart("DEF456", tokens.requireParticipant(other));
        MvcResult stream = subscribe("ABC234", guest);
        MvcResult otherStream = subscribe("DEF456", other);
        when(clock.instant()).thenReturn(expired.expiresAt());

        transactions.executeWithoutResult(transaction -> {
            startTx.recoverExpiredBuilds();
            transaction.setRollbackOnly();
        });
        streams.heartbeat();
        awaitBody(stream, READY + HEARTBEAT);
        assertThat(rooms.findById(expired.roomId()).orElseThrow().getDeckBuildStatus())
                .isEqualTo(DeckBuildStatus.BUILDING);
        expectDeckBuildStatus("ABC234", guest, "FAILED", "TIMEOUT");
        awaitBody(otherStream, READY + HEARTBEAT);

        startTx.recoverExpiredBuilds();
        awaitBody(stream, READY + HEARTBEAT + CHANGED);
        expectDeckBuildStatus("ABC234", guest, "FAILED", "TIMEOUT");

        startTx.recoverExpiredBuilds();
        streams.heartbeat();
        awaitBody(stream, READY + HEARTBEAT + CHANGED + HEARTBEAT);
        awaitBody(otherStream, READY + HEARTBEAT + HEARTBEAT);
        assertThat(rooms.findById(active.roomId()).orElseThrow().getDeckBuildToken()).isEqualTo(active.token());

        StartPlan retry = startTx.claimStart("ABC234", participant);
        awaitBody(stream, READY + HEARTBEAT + CHANGED + HEARTBEAT + CHANGED);
        assertThat(startTx.markBuildFailed(expired, DeckBuildError.NOT_ENOUGH_TITLES)).isTrue();
        streams.heartbeat();
        awaitBody(stream, READY + HEARTBEAT + CHANGED + HEARTBEAT + CHANGED + HEARTBEAT);
        assertThat(rooms.findById(retry.roomId()).orElseThrow().getDeckBuildToken()).isEqualTo(retry.token());
        expectDeckBuildStatus("ABC234", guest, "BUILDING", null);
    }

    @Test
    void expiresAnOpenStreamAndDoesNotReauthenticateDuringAsyncDispatch() throws Exception {
        String host = host("ABC234");
        when(clock.instant()).thenReturn(NOW.plus(Duration.ofHours(23)));
        MvcResult stream = subscribe("ABC234", host);
        assertThat(stream.getRequest().getAsyncContext().getTimeout()).isEqualTo(Duration.ofHours(1).toMillis());
        streams.heartbeat();
        awaitBody(stream, READY + HEARTBEAT);
        when(clock.instant()).thenReturn(NOW.plus(Duration.ofHours(24)));

        streams.heartbeat();
        expectClosed(stream);
        verify(tokens).requireParticipant(host);
        assertThat(body(stream)).isEqualTo(READY + HEARTBEAT);
        accessError(events("ABC234").header(TOKEN_HEADER, host), 401, "INVALID_TOKEN");
    }

    @Test
    void stopsWritingToTimedOutConnections() throws Exception {
        String host = host("ABC234");
        MvcResult timedOut = subscribe("ABC234", host);
        MvcResult active = subscribe("ABC234", host);
        MockAsyncContext context = (MockAsyncContext) timedOut.getRequest().getAsyncContext();
        for (AsyncListener listener : context.getListeners()) {
            listener.onTimeout(new AsyncEvent(context));
        }

        join("ABC234", "Guest");
        awaitBody(active, READY + CHANGED);
        assertThat(body(timedOut)).isEqualTo(READY);
    }

    private void expectDeckBuildStatus(String code, String token, String buildStatus, String error) throws Exception {
        mvc.perform(get("/rooms/{code}", code).header(TOKEN_HEADER, token))
                .andExpect(status().isOk()).andExpect(jsonPath("$.deckBuildStatus").value(buildStatus))
                .andExpect(jsonPath("$.deckBuildError").hasJsonPath())
                .andExpect(jsonPath("$.deckBuildError").value(error));
    }

    private MvcResult subscribe(String code, String token) throws Exception {
        MvcResult result = mvc.perform(events(code).header(TOKEN_HEADER, token))
                .andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith(MediaType.TEXT_EVENT_STREAM))
                .andExpect(content().string(READY))
                .andExpect(request().asyncStarted())
                .andReturn();
        openRequests.add((MockAsyncContext) result.getRequest().getAsyncContext());
        return result;
    }

    private void expectClosed(MvcResult stream) throws Exception {
        stream.getAsyncResult(3000);
        mvc.perform(asyncDispatch(stream)).andExpect(status().isOk());
    }

    private void accessError(MockHttpServletRequestBuilder request, int code, String error) throws Exception {
        mvc.perform(request).andExpect(status().is(code))
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$.code").value(error)).andExpect(request().asyncNotStarted());
    }

    private MockHttpServletRequestBuilder events(String code) {
        return get("/rooms/{code}/events", code).accept(MediaType.TEXT_EVENT_STREAM);
    }

    private String host(String code) {
        return tokens.issueToken(new Participant(rooms.save(new Room(code)), "Host", true, null, null));
    }

    private String join(String code, String name) throws Exception {
        String response = mvc.perform(post("/rooms/{code}/join", code)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"displayName\":\"" + name + "\"}"))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        return json.readTree(response).at("/currentParticipant/token").asText();
    }

    private void awaitBody(MvcResult stream, String expected) {
        await().atMost(Duration.ofSeconds(3)).untilAsserted(() -> assertThat(body(stream)).isEqualTo(expected));
    }

    private String body(MvcResult stream) throws Exception {
        return stream.getResponse().getContentAsString();
    }
}
