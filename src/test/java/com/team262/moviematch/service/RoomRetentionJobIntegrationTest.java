package com.team262.moviematch.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.team262.moviematch.MySqlTestConfiguration;
import com.team262.moviematch.model.*;
import com.team262.moviematch.repository.*;
import com.team262.moviematch.security.ParticipantTokenFilter;
import com.team262.moviematch.service.account.ParticipantLinkService;
import com.team262.moviematch.service.game.GameResultService;
import com.team262.moviematch.service.history.HistoryService;
import com.team262.moviematch.service.lobby.LobbyStreams;
import com.team262.moviematch.service.lobby.RoomLobbyChange;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.support.TransactionTemplate;

@SpringBootTest(properties = {"title.source=stub", "title.catalog-import-cron=-",
        "room.retention-cron=-", "room.deck-build-recovery-cron=-"})
@AutoConfigureMockMvc
@Import(MySqlTestConfiguration.class)
class RoomRetentionJobIntegrationTest {
    @Autowired RoomRetentionJob job;
    @Autowired RoomRepository rooms;
    @Autowired UserRepository users;
    @Autowired ParticipantRepository participants;
    @Autowired TitleRepository titles;
    @Autowired RoomTitleRepository cards;
    @Autowired VoteRepository votes;
    @Autowired ParticipantTokenService tokens;
    @Autowired ParticipantLinkService links;
    @Autowired GameResultService results;
    @Autowired HistoryService history;
    @Autowired TransactionTemplate transactions;
    @Autowired MockMvc mvc;
    @MockitoBean Clock clock;
    @MockitoSpyBean LobbyStreams streams;

    @Test
    void removesOnlyExpiredLiveDataAndClosesStreamOnceAfterCommit() throws Exception {
        Instant now = Instant.parse("2026-12-12T12:00:00Z");
        when(clock.instant()).thenReturn(now);
        Instant cutoff = now.minus(Duration.ofDays(2));
        Room boundary = saveRoom("EDGE23", cutoff);
        Room fresh = saveRoom("FRESH2", now);
        User user = users.save(new User("retention@example.com", "hash", "Anna"));
        record Game(Vote vote, String token) {}
        Game game = transactions.execute(status -> {
            Room room = saveRoom("AGED23", cutoff.minusSeconds(1));
            room.getGenreIds().add(28);
            room.setStatus(RoomStatus.VOTING);
            Participant member = new Participant(room, "Anna", true, null, null);
            String token = tokens.issueToken(member);
            Title title = titles.save(new Title(12345L, ContentType.MOVIES, "Film"));
            RoomTitle card = cards.save(new RoomTitle(room, title, 0));
            Vote liked = votes.save(new Vote(member, card, true));
            results.finishIfReady(room);
            return new Game(liked, token);
        });
        Vote vote = game.vote();
        Participant member = vote.getParticipant();
        Room old = member.getRoom();
        String token = game.token();
        links.link(user, token);
        var page = history.history(user.getId(), 0, 10);
        Long sessionId = page.items().getFirst().sessionId();
        var details = history.details(user.getId(), sessionId);
        MvcResult stream = mvc.perform(get("/rooms/{code}/events", old.getCode())
                        .accept(MediaType.TEXT_EVENT_STREAM).header(ParticipantTokenFilter.HEADER, token))
                .andExpect(request().asyncStarted())
                .andExpect(content().string("event:ready\ndata:{}\n\n")).andReturn();

        RoomLobbyChange deletion = new RoomLobbyChange(old.getId(), null, true);
        transactions.executeWithoutResult(status -> {
            job.deleteExpiredRooms();
            status.setRollbackOnly();
        });
        verify(streams, never()).onRoomChange(deletion);
        assertThat(rooms.existsById(old.getId())).isTrue();

        try (var pool = Executors.newFixedThreadPool(2)) {
            var first = pool.submit(job::deleteExpiredRooms);
            var second = pool.submit(job::deleteExpiredRooms);
            first.get(10, TimeUnit.SECONDS);
            second.get(10, TimeUnit.SECONDS);
        }
        job.deleteExpiredRooms();
        verify(streams).onRoomChange(deletion);
        stream.getAsyncResult(3000);
        mvc.perform(asyncDispatch(stream)).andExpect(status().isOk())
                .andExpect(content().string("event:ready\ndata:{}\n\nevent:room.changed\ndata:{}\n\n"));

        assertThat(rooms.existsById(old.getId())).isFalse();
        assertThat(participants.existsById(member.getId())).isFalse();
        assertThat(cards.existsById(vote.getRoomTitle().getId())).isFalse();
        assertThat(votes.existsById(vote.getId())).isFalse();
        assertThat(rooms.existsById(boundary.getId())).isTrue();
        assertThat(rooms.existsById(fresh.getId())).isTrue();
        assertThat(titles.existsById(vote.getRoomTitle().getTitle().getId())).isTrue();
        assertThat(users.existsById(user.getId())).isTrue();
        assertThat(history.history(user.getId(), 0, 10)).isEqualTo(page);
        assertThat(history.details(user.getId(), sessionId)).isEqualTo(details);
    }

    private Room saveRoom(String code, Instant createdAt) {
        Room room = new Room(code);
        room.setCreatedAt(createdAt);
        return rooms.save(room);
    }
}
