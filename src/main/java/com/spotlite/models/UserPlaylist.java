package com.spotlite.models;

public record UserPlaylist(
        String id,
        String uri,
        String name,
        String description,
        int totalTracks,
        String ownerId,
        String ownerName,
        boolean isCollaborative,
        boolean isPublic,
        String imageUrl
) {
    public UserPlaylist(String id, String uri, String name, String description, int totalTracks,
                        String ownerId, String ownerName, boolean isCollaborative, boolean isPublic) {
        this(id, uri, name, description, totalTracks, ownerId, ownerName, isCollaborative, isPublic, "");
    }

    public UserPlaylist(String id, String uri, String name, String description, int totalTracks, String ownerName) {
        this(id, uri, name, description, totalTracks, "", ownerName, false, true, "");
    }
}
