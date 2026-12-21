package com.team262.moviematch.service.lobby;

public record RoomLobbyChange(long roomId, Long departedParticipantId, boolean roomDeleted) {
    public RoomLobbyChange(long roomId) {
        this(roomId, null, false);
    }
}
