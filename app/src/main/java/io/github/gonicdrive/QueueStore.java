package io.github.gonicdrive;

import android.content.Context;
import android.util.AtomicFile;
import io.github.gonicdrive.api.Song;
import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONObject;

/** Only song metadata and progress are persisted; authenticated URLs are recreated in memory. */
final class QueueStore {
    private final AtomicFile file;
    static final class Snapshot {
        final List<Song> songs;
        final int index;
        final long position;
        Snapshot(List<Song> songs, int index, long position) {
            this.songs = songs; this.index = index; this.position = position;
        }
    }
    QueueStore(Context context) { file = new AtomicFile(new File(context.getFilesDir(), "playback.json")); }

    synchronized Snapshot load(String owner) {
        try {
            JSONObject json = new JSONObject(new String(file.readFully(), StandardCharsets.UTF_8));
            if (!owner.equals(json.optString("owner"))) return null;
            JSONArray entries = json.getJSONArray("songs");
            List<Song> songs = new ArrayList<>();
            for (int i = 0; i < entries.length(); i++) {
                JSONObject item = entries.getJSONObject(i);
                songs.add(new Song(item.getString("id"), item.optString("title"), item.optString("artist"),
                        item.optString("album"), item.optLong("duration")));
            }
            if (songs.isEmpty()) return null;
            return new Snapshot(songs, Math.max(0, Math.min(json.optInt("index"), songs.size() - 1)),
                    Math.max(0, json.optLong("position")));
        } catch (Exception ignored) { return null; }
    }

    synchronized void clear(String owner) {
        try {
            JSONObject json = new JSONObject(new String(file.readFully(), StandardCharsets.UTF_8));
            if (owner.equals(json.optString("owner"))) file.delete();
        } catch (Exception ignored) { }
    }

    synchronized void save(String owner, List<Song> songs, int index, long position) {
        if (songs.isEmpty()) return;
        FileOutputStream output = null;
        try {
            JSONArray entries = new JSONArray();
            for (Song song : songs) entries.put(new JSONObject().put("id", song.id).put("title", song.title)
                    .put("artist", song.artist).put("album", song.album).put("duration", song.durationSeconds));
            byte[] bytes = new JSONObject().put("owner", owner).put("songs", entries).put("index", index)
                    .put("position", position).toString().getBytes(StandardCharsets.UTF_8);
            output = file.startWrite();
            output.write(bytes);
            file.finishWrite(output);
        } catch (Exception ignored) { if (output != null) file.failWrite(output); }
    }
}
