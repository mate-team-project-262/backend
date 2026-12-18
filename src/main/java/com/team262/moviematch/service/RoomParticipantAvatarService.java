package com.team262.moviematch.service;

import com.team262.moviematch.exception.ErrorCode;
import com.team262.moviematch.exception.ex.NotFoundException;
import com.team262.moviematch.model.Participant;
import com.team262.moviematch.model.Room;
import com.team262.moviematch.repository.ParticipantRepository;
import com.team262.moviematch.service.account.AccountAvatarService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class RoomParticipantAvatarService {
    private final ParticipantAccessService access;
    private final ParticipantRepository participants;

    private final AccountAvatarService accountAvatars;

    public String url(Participant participant) {
        return accountAvatars.url(participant.getUser());
    }

    @Transactional(readOnly = true)
    public String get(String code, Participant viewer, Long participantId) {
        Room room = access.requireRoomMembership(code, viewer);
        Participant owner = participants.findById(participantId)
                .filter(participant -> participant.getRoom().getId().equals(room.getId()))
                .orElseThrow(RoomParticipantAvatarService::notFound);
        return accountAvatars.requiredUrl(owner.getUser(), RoomParticipantAvatarService::notFound);
    }

    private static NotFoundException notFound() {
        return new NotFoundException(ErrorCode.AVATAR_NOT_FOUND, "Participant avatar not found");
    }
}
