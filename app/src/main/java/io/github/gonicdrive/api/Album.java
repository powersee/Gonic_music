package io.github.gonicdrive.api;

/** An immutable Subsonic ID3 album summary. */
public final class Album {
    public final String id;
    public final String name;
    public final String artist;
    public final int songCount;
    public final int year;
    public final long durationSeconds;

    public Album(String id, String name, String artist, int songCount, int year, long durationSeconds) {
        this.id = id;
        this.name = name;
        this.artist = artist;
        this.songCount = songCount;
        this.year = year;
        this.durationSeconds = durationSeconds;
    }
}
