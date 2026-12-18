package com.team262.moviematch.service.history;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.team262.moviematch.AvatarS3TestSupport;
import com.team262.moviematch.dto.history.HistoryDtos;
import com.team262.moviematch.exception.ex.NotFoundException;
import com.team262.moviematch.model.ContentType;
import com.team262.moviematch.model.User;
import com.team262.moviematch.model.history.ArchivedParticipant;
import com.team262.moviematch.model.history.GameSessionArchive;
import com.team262.moviematch.repository.GameSessionArchiveRepository;
import com.team262.moviematch.repository.UserRepository;
import com.team262.moviematch.service.account.AccountAvatarService;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest(properties = {"title.source=stub",
        "spring.datasource.url=jdbc:h2:mem:history-avatar;MODE=MySQL;DB_CLOSE_DELAY=-1",
        "spring.datasource.driver-class-name=org.h2.Driver",
        "spring.datasource.username=sa", "spring.datasource.password=",
        "spring.jpa.hibernate.ddl-auto=none",
        "spring.liquibase.change-log=classpath:db/changelog/account-h2.yaml"})
@AutoConfigureMockMvc
class HistoryAvatarIntegrationTest extends AvatarS3TestSupport {
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired PasswordEncoder passwords;
    @Autowired UserRepository users;
    @Autowired GameSessionArchiveRepository archives;
    @Autowired HistoryService history;
    @Autowired AccountAvatarService avatars;

    @Test
    void showsCurrentAvatarToSessionMembersButNotToOutsiders() throws Exception {
        User viewer = users.save(new User("avatar-viewer@example.com", passwords.encode("password123"), "Viewer"));
        User friend = users.save(new User("avatar-friend@example.com", "hash", "Friend"));
        User outsider = users.save(new User("avatar-outsider@example.com", "hash", "Outsider"));
        ArchivedParticipant host = new ArchivedParticipant(101L, "Viewer", true);
        host.setUserId(viewer.getId());
        ArchivedParticipant member = new ArchivedParticipant(102L, "Friend", false);
        member.setUserId(friend.getId());
        ArchivedParticipant guest = new ArchivedParticipant(103L, "Guest", false);
        GameSessionArchive archive = archives.saveAndFlush(new GameSessionArchive(
                999999L, "AVT123", ContentType.MOVIES, Instant.now(), Instant.now(),
                List.of(host, member, guest), List.of()));

        assertThat(history.details(viewer.getId(), archive.getId()).participants())
                .extracting(HistoryDtos.ParticipantDto::avatarUrl)
                .containsExactly(null, null, null);

        byte[] png = {(byte) 0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a};
        avatars.upload(friend, new MockMultipartFile("file", "friend.png", "image/png", png));
        List<HistoryDtos.ParticipantDto> members = history.details(viewer.getId(), archive.getId()).participants();
        assertThat(members.get(0).avatarUrl()).isNull();
        assertThat(members.get(1).avatarUrl()).startsWith(
                "https://test-avatars.s3.amazonaws.com/avatars/");
        assertThat(members.get(2).avatarUrl()).isNull();
        assertThat(history.participantAvatar(viewer.getId(), archive.getId(), 102L))
                .isEqualTo(members.get(1).avatarUrl());
        assertThatThrownBy(() -> history.participantAvatar(outsider.getId(), archive.getId(), 102L))
                .isInstanceOf(NotFoundException.class);
        assertThatThrownBy(() -> history.participantAvatar(viewer.getId(), archive.getId(), 103L))
                .isInstanceOf(NotFoundException.class);

        var csrfResponse = mvc.perform(get("/auth/csrf")).andReturn();
        var session = (MockHttpSession) csrfResponse.getRequest().getSession();
        String csrf = json.readTree(csrfResponse.getResponse().getContentAsString()).get("token").asText();
        var login = mvc.perform(post("/auth/login").session(session).header("X-CSRF-TOKEN", csrf)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"displayName\":\"Viewer\",\"password\":\"password123\"}"))
                .andExpect(status().isOk()).andReturn();
        session = (MockHttpSession) login.getRequest().getSession();
        mvc.perform(get("/me/history/" + archive.getId()).session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.participants[1].avatarUrl").value(members.get(1).avatarUrl()));
        mvc.perform(get("/me/history/" + archive.getId() + "/participants/102/avatar").session(session))
                .andExpect(status().isFound())
                .andExpect(header().string("Location", members.get(1).avatarUrl()))
                .andExpect(header().string("Cache-Control", "no-store"));

        avatars.delete(friend);
        assertThat(history.details(viewer.getId(), archive.getId()).participants().get(1).avatarUrl()).isNull();
    }
}
