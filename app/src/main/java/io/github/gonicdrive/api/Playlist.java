package io.github.gonicdrive.api;

/** A Subsonic playlist summary. */
public final class Playlist {
    public final String id;
    public final String name;
    public final int songCount;

    public Playlist(String id, String name, int songCount) {
        this.id = id;
        this.name = name;
        this.songCount = songCount;
    }
}
