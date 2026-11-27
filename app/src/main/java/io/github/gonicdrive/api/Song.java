package io.github.gonicdrive.api;

/** A playable Subsonic song. Durations are expressed in seconds. */
public final class Song {
    public final String id;
    public final String title;
    public final String artist;
    public final String album;
    public final long durationSeconds;

    public Song(String id, String title, String artist, String album, long durationSeconds) {
        this.id = id;
        this.title = title;
        this.artist = artist;
        this.album = album;
        this.durationSeconds = durationSeconds;
    }
}
