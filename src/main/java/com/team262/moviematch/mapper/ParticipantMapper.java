package com.team262.moviematch.mapper;

import com.team262.moviematch.config.MapperConfig;
import com.team262.moviematch.dto.room.request.JoinRoomRequest;
import com.team262.moviematch.dto.room.response.JoinRoomResponse;
import com.team262.moviematch.dto.room.response.ParticipantWithTokenDto;
import com.team262.moviematch.model.Participant;
import com.team262.moviematch.model.Room;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;

@Mapper(config = MapperConfig.class)
public interface ParticipantMapper {

    @Mapping(target = "name", source = "request.displayName")
    @Mapping(target = "room", source = "room")
    @Mapping(target = "tokenHash", ignore = true)
    @Mapping(target = "tokenCreatedAt", ignore = true)
    @Mapping(target = "host", constant = "false")
    @Mapping(target = "id", ignore = true)
    @Mapping(target = "user", ignore = true)
    Participant toParticipant(JoinRoomRequest request, Room room);

    @Mapping(target = "displayName", source = "participant.name")
    @Mapping(target = "token", source = "token")
    ParticipantWithTokenDto toParticipantWithTokenDto(Participant participant, String token);

    @Mapping(target = "code", source = "room.code")
    @Mapping(target = "status", source = "room.status")
    @Mapping(target = "currentParticipant", expression = "java(toParticipantWithTokenDto(participant, token))")
    JoinRoomResponse toJoinRoomResponse(
            Room room,
            Participant participant,
            String token
    );
}
