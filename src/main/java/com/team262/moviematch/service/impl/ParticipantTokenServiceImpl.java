package com.team262.moviematch.service.impl;

import com.team262.moviematch.exception.ErrorCode;
import com.team262.moviematch.exception.ex.UnauthorizedException;
import com.team262.moviematch.model.Participant;
import com.team262.moviematch.repository.ParticipantRepository;
import com.team262.moviematch.service.ParticipantTokenService;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.HexFormat;
import java.util.Locale;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class ParticipantTokenServiceImpl implements ParticipantTokenService {

    private static final long TOKEN_VALIDITY_HOURS = 24;
    private static final int TOKEN_GENERATION_ATTEMPTS = 5;

    private final ParticipantRepository participantRepository;
    private final Clock clock;

    @Override
    @Transactional
    public String issueToken(Participant participant) {
        for (int attempt = 0; attempt < TOKEN_GENERATION_ATTEMPTS; attempt++) {
            String token = UUID.randomUUID().toString();
            String tokenHash = hash(token);
            if (!participantRepository.existsByTokenHash(tokenHash)) {
                participant.setTokenHash(tokenHash);
                participant.setTokenCreatedAt(LocalDateTime.ofInstant(clock.instant(), ZoneId.systemDefault()));
                participantRepository.save(participant);
                return token;
            }
        }
        throw new IllegalStateException("Could not generate a unique participant token");
    }

    @Override
    public Participant requireParticipant(String token) {
        if (token == null) {
            throw new UnauthorizedException(ErrorCode.INVALID_TOKEN, "Invalid participant token");
        }
        Participant participant = participantRepository.findByTokenHash(hash(token))
                .orElseThrow(() -> new UnauthorizedException(ErrorCode.INVALID_TOKEN,
                        "Invalid participant token"));

        if (!clock.instant().isBefore(expiresAt(participant))) {
            throw new UnauthorizedException(ErrorCode.INVALID_TOKEN, "Participant token has expired");
        }
        return participant;
    }

    @Override
    public Instant expiresAt(Participant participant) {
        // Existing token_created_at values are stored in the application's local time.
        return participant.getTokenCreatedAt().plusHours(TOKEN_VALIDITY_HOURS)
                .atZone(ZoneId.systemDefault()).toInstant();
    }

    private static String hash(String token) {
        // The legacy MySQL VARCHAR lookup accepted ASCII UUID case variants and trailing spaces.
        int end = token.length();
        while (end > 0 && token.charAt(end - 1) == ' ') {
            end--;
        }
        String normalized = token.substring(0, end).toLowerCase(Locale.ROOT);
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(normalized.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException(exception);
        }
    }
}
