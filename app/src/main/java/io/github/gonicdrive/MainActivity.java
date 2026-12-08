package io.github.gonicdrive;

import android.app.Activity;
import android.content.ComponentName;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.WindowManager;
import android.widget.TextView;
import android.widget.ProgressBar;
import androidx.media3.common.C;
import androidx.media3.common.MediaMetadata;
import androidx.media3.common.Player;
import androidx.media3.session.MediaController;
import androidx.media3.session.SessionCommand;
import androidx.media3.session.SessionToken;
import com.google.common.util.concurrent.ListenableFuture;
import java.util.Locale;

@SuppressWarnings("UnsafeOptInUsageError")
public final class MainActivity extends Activity {
    private static final int SETTINGS_REQUEST = 10;
    private final Handler main = new Handler(Looper.getMainLooper());
    private MediaController controller;
    private ListenableFuture<MediaController> connecting;
    private TextView title, artist, status, footer, elapsedTime, durationTime;
    private ProgressBar songProgress;
    private TransportButton previous, play, next;
    private HomeAppearance appearance;
    private boolean reloadWhenReady;
    private boolean startupPlaybackPending;
    private final Player.Listener playerListener = new Player.Listener() {
        @Override public void onEvents(Player player, Player.Events events) { render(); }
    };
    private final Runnable clock = new Runnable() {
        @Override public void run() { render(); main.postDelayed(this, 1000); }
    };

    @Override public void onCreate(Bundle savedState) {
        super.onCreate(savedState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        setContentView(R.layout.activity_main);
        // Install the scroll/size invalidation hooks once; appearance changes only replace drawables.
        GlassUi.install(findViewById(R.id.home_root));
        UiWindow.fit(this, findViewById(R.id.home_root), false);
        title = findViewById(R.id.song_title);
        artist = findViewById(R.id.song_artist);
        status = findViewById(R.id.status);
        footer = findViewById(R.id.home_footer);
        elapsedTime = findViewById(R.id.elapsed_time);
        durationTime = findViewById(R.id.duration_time);
        songProgress = findViewById(R.id.song_progress);
        previous = findViewById(R.id.previous_button);
        play = findViewById(R.id.play_button);
        next = findViewById(R.id.next_button);
        previous.configure(TransportButton.PREVIOUS);
        play.configure(TransportButton.PLAY);
        next.configure(TransportButton.NEXT);
        findViewById(R.id.settings_button).setOnClickListener(view -> openSettings());
        findViewById(R.id.library_button).setOnClickListener(view -> openLibrary(false));
        findViewById(R.id.queue_button).setOnClickListener(view -> openLibrary(true));
        play.setOnClickListener(view -> togglePlay());
        previous.setOnClickListener(view -> skip(false));
        next.setOnClickListener(view -> skip(true));
        if (savedState != null) reloadWhenReady = savedState.getBoolean("reload");
        startupPlaybackPending = savedState == null && Intent.ACTION_MAIN.equals(getIntent().getAction());
        appearance = new HomeAppearance(this);
        appearance.apply();
        render();
    }

    @Override protected void onStart() {
        super.onStart();
        connect();
        main.post(clock);
    }

    @Override protected void onResume() {
        super.onResume();
        if (appearance.apply()) render();
    }

    private void connect() {
        if (connecting != null) return;
        SessionToken token = new SessionToken(this, new ComponentName(this, PlaybackService.class));
        ListenableFuture<MediaController> request = new MediaController.Builder(this, token)
                .setListener(new MediaController.Listener() {
                    @Override public void onExtrasChanged(MediaController controller, Bundle extras) { render(); }
                    @Override public void onDisconnected(MediaController disconnected) {
                        if (controller == disconnected) {
                            controller = null;
                            connecting = null;
                        }
                        render();
                    }
                }).buildAsync();
        connecting = request;
        request.addListener(() -> {
            if (connecting != request) return;
            try {
                controller = request.get();
                controller.addListener(playerListener);
                if (reloadWhenReady) reload();
                if (startupPlaybackPending) {
                    startupPlaybackPending = false;
                    controller.sendCustomCommand(
                            new SessionCommand(PlaybackService.STARTUP_PLAY, Bundle.EMPTY), Bundle.EMPTY);
                }
                render();
            } catch (Exception ignored) {
                status.setText("播放器连接失败，请点击播放重试");
                status.setTextColor(appearance.palette().error);
                connecting = null;
            }
        }, getMainExecutor());
    }

    private void togglePlay() {
        if (!new ConfigStore(this).hasConfiguration()) { openSettings(); return; }
        if (controller == null) { connect(); return; }
        if (controller.getMediaItemCount() == 0) {
            controller.sendCustomCommand(new SessionCommand(PlaybackService.RETRY, Bundle.EMPTY), Bundle.EMPTY);
        } else if (controller.getPlayWhenReady() && controller.getPlayerError() == null) {
            controller.pause();
        } else {
            if (controller.getPlaybackState() == Player.STATE_IDLE || controller.getPlayerError() != null) controller.prepare();
            controller.play();
        }
        render();
    }

    private void skip(boolean forward) {
        if (controller == null || controller.getMediaItemCount() == 0) return;
        boolean resume = controller.getPlayWhenReady();
        if (forward) controller.seekToNextMediaItem(); else controller.seekToPreviousMediaItem();
        if (resume && controller.getPlayerError() != null) { controller.prepare(); controller.play(); }
        render();
    }

    private void reload() {
        reloadWhenReady = false;
        controller.sendCustomCommand(new SessionCommand(PlaybackService.RELOAD, Bundle.EMPTY), Bundle.EMPTY);
    }

    private void render() {
        if (title == null) return;
        boolean connected = controller != null;
        boolean hasSong = connected && controller.getMediaItemCount() > 0;
        Bundle extras = connected ? controller.getSessionExtras() : Bundle.EMPTY;
        boolean busy = extras.getBoolean(PlaybackService.BUSY)
                || connected && controller.getPlaybackState() == Player.STATE_BUFFERING;
        boolean playing = connected && controller.getPlayWhenReady() && controller.getPlayerError() == null;
        previous.setEnabled(hasSong && !extras.getBoolean(PlaybackService.BUSY));
        next.setEnabled(hasSong && !extras.getBoolean(PlaybackService.BUSY));
        play.setPlaybackState(playing, busy);
        String message = extras.getString(PlaybackService.STATUS, "");
        HomePalette palette = appearance.palette();
        status.setTextColor(extras.getBoolean(PlaybackService.ERROR) ? palette.error : palette.accent);
        if (hasSong) {
            MediaMetadata metadata = controller.getMediaMetadata();
            setTextIfChanged(title, empty(metadata.title) ? "未命名歌曲" : metadata.title);
            String artistName = empty(metadata.artist) ? "未知歌手" : metadata.artist.toString();
            setTextIfChanged(artist, empty(metadata.albumTitle) ? artistName : artistName + "  /  " + metadata.albumTitle);
            setTextIfChanged(status, !message.isEmpty() ? message : busy ? "正在缓冲…" : playing ? "正在播放" : "准备好了 · 随时出发");
            long duration = controller.getDuration();
            if ((duration == C.TIME_UNSET || duration <= 0) && metadata.extras != null)
                duration = metadata.extras.getLong("duration_seconds", 0) * 1000;
            long position = Math.max(0, controller.getCurrentPosition());
            renderProgress(position, duration);
            setTextIfChanged(footer, (controller.getCurrentMediaItemIndex() + 1) + "/" + controller.getMediaItemCount());
        } else {
            setTextIfChanged(title, R.string.welcome);
            setTextIfChanged(artist, new ConfigStore(this).hasConfiguration() ? "音乐库准备好后，点击播放开始" : getString(R.string.setup_hint));
            setTextIfChanged(status, !message.isEmpty() ? message : new ConfigStore(this).hasConfiguration() ? "正在连接播放器…" : getString(R.string.not_connected));
            setTextIfChanged(footer, R.string.home_footer);
            renderProgress(0, C.TIME_UNSET);
        }
    }

    private void renderProgress(long position, long duration) {
        setTextIfChanged(elapsedTime, formatTime(position));
        setTextIfChanged(durationTime, formatTime(duration));
        int progress = duration > 0 ? (int) (Math.min(1d, (double) position / duration) * 1000) : 0;
        if (songProgress.getProgress() != progress) songProgress.setProgress(progress);
    }

    private static void setTextIfChanged(TextView view, CharSequence text) {
        if (!android.text.TextUtils.equals(view.getText(), text)) view.setText(text);
    }

    private static void setTextIfChanged(TextView view, int resource) {
        setTextIfChanged(view, view.getResources().getText(resource));
    }

    private static boolean empty(CharSequence value) { return value == null || value.length() == 0; }
    private static String formatTime(long millis) {
        if (millis < 0 || millis == C.TIME_UNSET) return "--:--";
        long seconds = millis / 1000;
        return seconds >= 3600 ? String.format(Locale.ROOT, "%d:%02d:%02d", seconds / 3600, seconds / 60 % 60, seconds % 60)
                : String.format(Locale.ROOT, "%d:%02d", seconds / 60, seconds % 60);
    }
    private void openLibrary(boolean queue) {
        if (!new ConfigStore(this).hasConfiguration()) { openSettings(); return; }
        startActivity(new Intent(this, LibraryActivity.class).putExtra("queue", queue));
    }
    private void openSettings() { startActivityForResult(new Intent(this, SettingsActivity.class), SETTINGS_REQUEST); }
    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request == SETTINGS_REQUEST && result == RESULT_OK) {
            reloadWhenReady = true;
            if (controller != null) reload();
        }
    }
    @Override protected void onSaveInstanceState(Bundle state) {
        state.putBoolean("reload", reloadWhenReady);
        super.onSaveInstanceState(state);
    }
    @Override protected void onStop() {
        main.removeCallbacks(clock);
        if (controller != null) controller.removeListener(playerListener);
        controller = null;
        ListenableFuture<MediaController> released = connecting;
        connecting = null;
        if (released != null) MediaController.releaseFuture(released);
        super.onStop();
    }
}
