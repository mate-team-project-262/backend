package com.team262.moviematch.controller;

import com.team262.moviematch.config.AccountSessionVersionFilter;
import com.team262.moviematch.config.SecurityConfig;
import com.team262.moviematch.dto.room.request.CreateRoomRequest;
import com.team262.moviematch.dto.room.request.JoinRoomRequest;
import com.team262.moviematch.dto.room.response.CreateRoomResponse;
import com.team262.moviematch.dto.room.response.JoinRoomResponse;
import com.team262.moviematch.dto.room.response.ParticipantDto;
import com.team262.moviematch.dto.room.response.ParticipantWithTokenDto;
import com.team262.moviematch.dto.room.response.PreferencesResponse;
import com.team262.moviematch.dto.room.response.RoomDetailsResponse;
import com.team262.moviematch.exception.ErrorCode;
import com.team262.moviematch.exception.ex.ForbiddenException;
import com.team262.moviematch.exception.ex.UnauthorizedException;
import com.team262.moviematch.model.ContentType;
import com.team262.moviematch.model.Participant;
import com.team262.moviematch.model.DeckBuildStatus;
import com.team262.moviematch.model.RoomStatus;
import com.team262.moviematch.security.CurrentParticipantArgumentResolver;
import com.team262.moviematch.service.RoomParticipantAvatarService;
import com.team262.moviematch.service.ParticipantTokenService;
import com.team262.moviematch.service.RoomService;
import com.team262.moviematch.service.lobby.LobbyStreams;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.FilterType;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpMethod;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(controllers = RoomController.class, excludeFilters = @ComponentScan.Filter(
        type = FilterType.ASSIGNABLE_TYPE, classes = AccountSessionVersionFilter.class))
@Import({SecurityConfig.class, CurrentParticipantArgumentResolver.class})
class RoomControllerTest {
    @MockitoBean private RoomService rooms;
    @MockitoBean private RoomParticipantAvatarService avatars;
    @MockitoBean private LobbyStreams lobbyStreams;
    @MockitoBean private ParticipantTokenService tokens;
    @MockitoBean private UrlBasedCorsConfigurationSource corsConfigurationSource;
    @Autowired private MockMvc mvc;
    private final Participant currentParticipant = mock(Participant.class);
    private final PreferencesResponse defaults = new PreferencesResponse(ContentType.MOVIES, Set.of(), null);

    @ParameterizedTest
    @ValueSource(strings = {"{\"displayName\":\"Host\"}",
            "{\"displayName\":\"Host\",\"preferences\":null}"})
    void returnsCreatedAndExistingParticipantField(String request) throws Exception {
        when(rooms.createRoom(new CreateRoomRequest("Host", null))).thenReturn(
                new CreateRoomResponse("K7M2QX", RoomStatus.LOBBY, defaults,
                        new ParticipantWithTokenDto(7, "Host", true, "host-token")));
        mvc.perform(post("/rooms").contentType(MediaType.APPLICATION_JSON).content(request))
                .andExpect(status().isCreated())
                .andExpect(header().string("Location", "/rooms/K7M2QX"))
                .andExpect(jsonPath("$.participant.id").value(7))
                .andExpect(jsonPath("$.participant.token").value("host-token"))
                .andExpect(jsonPath("$.currentParticipant").doesNotExist());
    }

    @Test
    void joinsWithoutParticipantToken() throws Exception {
        when(rooms.joinRoom("K7M2QX", new JoinRoomRequest("Guest"))).thenReturn(
                new JoinRoomResponse("K7M2QX", RoomStatus.LOBBY,
                        new ParticipantWithTokenDto(8, "Guest", false, "guest-token")));

        mvc.perform(post("/rooms/K7M2QX/join").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"displayName\":\"Guest\"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.currentParticipant.token").value("guest-token"));
        verifyNoInteractions(tokens);
    }

    @ParameterizedTest
    @ValueSource(strings = {"{}", "{\"displayName\":\"  \"}",
            "{\"displayName\":\"Host\",\"preferences\":{}}"})
    void validatesRequestBeforeCallingService(String request) throws Exception {
        mvc.perform(post("/rooms").contentType(MediaType.APPLICATION_JSON).content(request))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));
        verifyNoInteractions(rooms, tokens);
    }

    @Test
    void resolvesCurrentParticipantAndSerializesLobbyWithoutTokens() throws Exception {
        when(tokens.requireParticipant("host-token")).thenReturn(currentParticipant);
        when(rooms.getLobby("K7M2QX", currentParticipant)).thenReturn(
                new RoomDetailsResponse("K7M2QX", RoomStatus.LOBBY, DeckBuildStatus.IDLE, null, defaults, 1, 5,
                        List.of(new ParticipantDto(7, "Host", true, null))));
        mvc.perform(get("/rooms/K7M2QX").header("X-Participant-Token", "  host-token  "))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.participantCount").value(1))
                .andExpect(jsonPath("$.maxParticipants").value(5))
                .andExpect(jsonPath("$.participants[0].displayName").value("Host"))
                .andExpect(jsonPath("$.participants[0].token").doesNotExist())
                .andExpect(result -> assertThat(result.getRequest().getSession(false)).isNull());
        mvc.perform(get("/rooms/K7M2QX"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("INVALID_TOKEN"));
        verify(tokens).requireParticipant("host-token");
        verify(rooms).getLobby("K7M2QX", currentParticipant);
    }

    @ParameterizedTest
    @ValueSource(strings = {"GET /rooms/K7M2QX", "GET /rooms/K7M2QX/deck",
            "GET /rooms/K7M2QX/progress", "GET /rooms/K7M2QX/results",
            "GET /rooms/K7M2QX/participants/7/avatar", "POST /rooms/K7M2QX/start",
            "POST /rooms/K7M2QX/leave", "POST /rooms/K7M2QX/votes"})
    void requiresTokenOnProtectedRoomRoutes(String route) throws Exception {
        String[] parts = route.split(" ", 2);
        mvc.perform(request(HttpMethod.valueOf(parts[0]), parts[1]))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("INVALID_TOKEN"))
                .andExpect(jsonPath("$.message").value("Missing participant token"))
                .andExpect(jsonPath("$.fieldErrors").isEmpty());
        verifyNoInteractions(rooms, tokens);
    }

    @Test
    void rejectsInvalidTokenBeforeCallingRoomService() throws Exception {
        when(tokens.requireParticipant("invalid")).thenThrow(
                new UnauthorizedException(ErrorCode.INVALID_TOKEN, "Invalid participant token"));
        mvc.perform(get("/rooms/K7M2QX").header("X-Participant-Token", "invalid"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("INVALID_TOKEN"));
        verifyNoInteractions(rooms);
    }

    @Test
    void returnsForbiddenForAnotherRoom() throws Exception {
        when(tokens.requireParticipant("host-token")).thenReturn(currentParticipant);
        when(rooms.getLobby("ABCD23", currentParticipant)).thenThrow(
                new ForbiddenException(ErrorCode.WRONG_ROOM, "Participant belongs to another room"));
        mvc.perform(get("/rooms/ABCD23").header("X-Participant-Token", "host-token"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("WRONG_ROOM"));
    }
}
