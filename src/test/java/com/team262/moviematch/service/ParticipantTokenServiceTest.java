package com.team262.moviematch.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.team262.moviematch.exception.ErrorCode;
import com.team262.moviematch.exception.ex.UnauthorizedException;
import com.team262.moviematch.model.Participant;
import com.team262.moviematch.model.Room;
import com.team262.moviematch.repository.ParticipantRepository;
import com.team262.moviematch.service.impl.ParticipantTokenServiceImpl;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class ParticipantTokenServiceTest {
    private static final String KNOWN_HASH =
            "06fa4b95b226c5ab37b190a43cddfb790e701f482d3c1512703a1c6f52f835c8";

    @Mock ParticipantRepository participants;

    @Test
    void issuesRawUuidAndStoresOnlyItsHash() {
        var service = new ParticipantTokenServiceImpl(participants, Clock.systemUTC());
        var participant = new Participant(new Room("ABC234"), "Guest", false, null, null);

        String token = service.issueToken(participant);

        assertThat(token).matches("[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}");
        assertThat(participant.getTokenHash()).matches("[0-9a-f]{64}").isNotEqualTo(token);
        assertThat(participant.getTokenCreatedAt()).isNotNull();
        verify(participants).save(participant);
        when(participants.findByTokenHash(participant.getTokenHash())).thenReturn(Optional.of(participant));
        assertThat(service.requireParticipant(token)).isSameAs(participant);
    }

    @Test
    void findsExpectedSha256ForLegacyUuidCaseAndTrailingSpace() {
        var service = new ParticipantTokenServiceImpl(participants, Clock.systemUTC());
        var participant = new Participant(new Room("ABC234"), "Guest", false,
                KNOWN_HASH, LocalDateTime.now());
        when(participants.findByTokenHash(KNOWN_HASH)).thenReturn(Optional.of(participant));

        assertThat(service.requireParticipant("5A5E13B3-0AB7-49E1-B8A4-B7E7A95A5D3C "))
                .isSameAs(participant);
    }

    @Test
    void rejectsExpiredAndMissingMatchesWithTheExistingErrorCode() {
        var service = new ParticipantTokenServiceImpl(participants, Clock.systemUTC());
        var expired = new Participant(new Room("ABC234"), "Guest", false,
                KNOWN_HASH, LocalDateTime.now().minusHours(25));
        when(participants.findByTokenHash(KNOWN_HASH))
                .thenReturn(Optional.of(expired), Optional.empty());

        assertThatThrownBy(() -> service.requireParticipant("5a5e13b3-0ab7-49e1-b8a4-b7e7a95a5d3c"))
                .isInstanceOfSatisfying(UnauthorizedException.class,
                        error -> assertThat(error.getCode()).isEqualTo(ErrorCode.INVALID_TOKEN))
                .hasMessage("Participant token has expired");
        assertThatThrownBy(() -> service.requireParticipant("5a5e13b3-0ab7-49e1-b8a4-b7e7a95a5d3c"))
                .isInstanceOfSatisfying(UnauthorizedException.class,
                        error -> assertThat(error.getCode()).isEqualTo(ErrorCode.INVALID_TOKEN))
                .hasMessage("Invalid participant token");
    }
}
