package com.team262.moviematch.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

import com.team262.moviematch.exception.ErrorCode;
import com.team262.moviematch.exception.ex.UnauthorizedException;
import com.team262.moviematch.model.Participant;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

class CurrentParticipantArgumentResolverTest {

    private final CurrentParticipantArgumentResolver resolver = new CurrentParticipantArgumentResolver();

    @AfterEach
    void clearContext() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void returnsAuthenticatedParticipant() {
        Participant participant = mock(Participant.class);
        SecurityContextHolder.getContext().setAuthentication(
                UsernamePasswordAuthenticationToken.authenticated(participant, null, List.of()));

        assertThat(resolver.resolveArgument(null, null, null, null)).isSameAs(participant);
    }

    @Test
    void rejectsMissingAuthentication() {
        assertInvalidToken();
    }

    @Test
    void rejectsAccountPrincipal() {
        SecurityContextHolder.getContext().setAuthentication(
                UsernamePasswordAuthenticationToken.authenticated("account-id", null, List.of()));

        assertInvalidToken();
    }

    @Test
    void rejectsUnauthenticatedParticipant() {
        SecurityContextHolder.getContext().setAuthentication(
                UsernamePasswordAuthenticationToken.unauthenticated(mock(Participant.class), null));

        assertInvalidToken();
    }

    private void assertInvalidToken() {
        assertThatThrownBy(() -> resolver.resolveArgument(null, null, null, null))
                .isInstanceOfSatisfying(UnauthorizedException.class,
                        exception -> assertThat(exception.getCode()).isEqualTo(ErrorCode.INVALID_TOKEN));
    }
}
