package com.team262.moviematch.mapper;

import com.team262.moviematch.dto.room.request.CreateRoomRequest;
import com.team262.moviematch.dto.room.request.PreferencesRequest;
import com.team262.moviematch.dto.room.response.CreateRoomResponse;
import com.team262.moviematch.dto.room.response.ParticipantDto;
import com.team262.moviematch.dto.room.response.ParticipantWithTokenDto;
import com.team262.moviematch.dto.room.response.PreferencesResponse;
import com.team262.moviematch.dto.room.response.RoomDetailsResponse;
import com.team262.moviematch.model.DeckBuildError;
import com.team262.moviematch.model.DeckBuildStatus;
import com.team262.moviematch.model.Participant;
import com.team262.moviematch.model.Room;
import com.team262.moviematch.service.RoomParticipantAvatarService;
import java.util.List;
import java.util.Set;
import org.mapstruct.BeanMapping;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;
import org.mapstruct.MappingTarget;
import org.mapstruct.ReportingPolicy;
import org.springframework.beans.factory.annotation.Autowired;

@Mapper(componentModel = "spring", unmappedTargetPolicy = ReportingPolicy.ERROR,
        imports = {List.class, Set.class})
public abstract class RoomMapper {
    @Autowired
    protected RoomParticipantAvatarService avatars;

    public Room toRoom(String code, CreateRoomRequest request) {
        Room room = new Room(code);
        if (request.preferences() != null) {
            applyPreferences(request.preferences(), room);
        }
        return room;
    }

    @BeanMapping(ignoreByDefault = true)
    @Mapping(target = "contentType", source = "contentType")
    @Mapping(target = "genreIds", source = "genreIds")
    @Mapping(target = "maxDurationMinutes", source = "maxDurationMinutes")
    public abstract void applyPreferences(PreferencesRequest preferences, @MappingTarget Room room);

    public ParticipantDto toParticipant(Participant participant) {
        return new ParticipantDto(participant.getId(), participant.getName(), participant.isHost(),
                participant.getUser() == null ? null : avatars.url(participant));
    }

    @Mapping(target = "displayName", source = "participant.name")
    @Mapping(target = "token", source = "token")
    public abstract ParticipantWithTokenDto toParticipantWithToken(Participant participant, String token);

    @Mapping(target = "genreIds", expression = "java(Set.copyOf(room.getGenreIds()))")
    public abstract PreferencesResponse toPreferences(Room room);

    public abstract List<ParticipantDto> toParticipants(List<Participant> participants);

    @Mapping(target = "code", source = "room.code")
    @Mapping(target = "status", source = "room.status")
    @Mapping(target = "preferences", source = "room")
    @Mapping(target = "participant", expression = "java(toParticipantWithToken(host, token))")
    public abstract CreateRoomResponse toCreateResponse(Room room, Participant host, String token);

    @Mapping(target = "code", source = "room.code")
    @Mapping(target = "status", source = "room.status")
    @Mapping(target = "preferences", source = "room")
    @Mapping(target = "participantCount", expression = "java(participants.size())")
    @Mapping(target = "maxParticipants", source = "maxParticipants")
    @Mapping(target = "participants", expression = "java(List.copyOf(toParticipants(participants)))")
    @Mapping(target = "deckBuildStatus", source = "deckBuildStatus")
    @Mapping(target = "deckBuildError", source = "deckBuildError")
    public abstract RoomDetailsResponse toDetailsResponse(Room room, List<Participant> participants, int maxParticipants,
                                         DeckBuildStatus deckBuildStatus, DeckBuildError deckBuildError);
}
