package com.team262.moviematch.service;

import com.team262.moviematch.model.Participant;
import java.time.Instant;

public interface ParticipantTokenService {
    String issueToken(Participant participant);

    Participant requireParticipant(String token);

    Instant expiresAt(Participant participant);
}
