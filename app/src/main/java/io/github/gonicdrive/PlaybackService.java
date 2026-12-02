package io.github.gonicdrive;

import android.app.PendingIntent;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import androidx.media3.common.AudioAttributes;
import androidx.media3.common.C;
import androidx.media3.common.MediaItem;
import androidx.media3.common.MediaMetadata;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.Player;
import androidx.media3.datasource.DefaultDataSource;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory;
import androidx.media3.session.MediaSession;
import androidx.media3.session.MediaSessionService;
import androidx.media3.session.SessionCommand;
import androidx.media3.session.SessionError;
import androidx.media3.session.SessionResult;
import com.google.common.util.concurrent.Futures;
import com.google.common.util.concurrent.ListenableFuture;
import com.google.common.util.concurrent.SettableFuture;
import io.github.gonicdrive.api.GonicClient;
import io.github.gonicdrive.api.Song;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Media3 owns the foreground notification, media buttons, focus and network playback. */
@SuppressWarnings("UnsafeOptInUsageError")
public final class PlaybackService extends MediaSessionService {
    public static final String RELOAD = "io.github.gonicdrive.RELOAD";
    public static final String RETRY = "io.github.gonicdrive.RETRY";
    public static final String PLAY_LIBRARY = "io.github.gonicdrive.PLAY_LIBRARY";
    public static final String PLAY_QUEUE = "io.github.gonicdrive.PLAY_QUEUE";
    public static final String STARTUP_PLAY = "io.github.gonicdrive.STARTUP_PLAY";
    private SettableFuture<SessionResult> libraryRequest;
    public static final String STATUS = "status", BUSY = "busy", ERROR = "error";
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final ExecutorService disk = Executors.newSingleThreadExecutor();
    private ExoPlayer player;
    private MediaSession session;
    private ConfigStore configStore;
    private QueueStore queueStore;
    private LibraryRepository libraryRepository;
    private AudioCache audioCache;
    private CacheSettings cacheSettings;
    private PlaybackSettings playbackSettings;
    private ConnectivityManager connectivity;
    private String queueNamespace = "";
    private boolean preloadEnabled, networkCallbackRegistered;
    private List<Song> songs = new ArrayList<>();
    private String owner = "";
    private boolean loading, pendingPlay, destroyed;
    private int generation;
    private final SharedPreferences.OnSharedPreferenceChangeListener cacheListener = (preferences, key) -> {
        main.post(() -> {
            if (destroyed) return;
            updatePreloading();
            disk.execute(() -> {
                try { audioCache.applyLimit(cacheSettings.audioLimitMiB()); }
                catch (RuntimeException ignored) { /* Network playback remains available. */ }
            });
        });
    };
    private final SharedPreferences.OnSharedPreferenceChangeListener playbackListener = (preferences, key) -> {
        if (!PlaybackSettings.KEY_REPEAT_MODE.equals(key)) return;
        main.post(() -> {
            if (destroyed || player == null) return;
            player.setRepeatMode(playerRepeatMode(playbackSettings.repeatMode()));
        });
    };
    private final ConnectivityManager.NetworkCallback networkCallback = new ConnectivityManager.NetworkCallback() {
        @Override public void onAvailable(Network network) { main.post(() -> updatePreloading()); }
        @Override public void onLost(Network network) { main.post(() -> updatePreloading()); }
        @Override public void onCapabilitiesChanged(Network network, NetworkCapabilities capabilities) {
            main.post(() -> updatePreloading());
        }
    };
    private final Runnable saveProgress = new Runnable() {
        @Override public void run() {
            if (destroyed) return;
            if (player.isPlaying()) persist();
            main.postDelayed(this, 5000);
        }
    };

    @Override public void onCreate() {
        super.onCreate();
        configStore = new ConfigStore(this);
        queueStore = new QueueStore(this);
        libraryRepository = LibraryRepository.get(this);
        audioCache = AudioCache.get(this);
        cacheSettings = new CacheSettings(this);
        playbackSettings = new PlaybackSettings(this);
        connectivity = getSystemService(ConnectivityManager.class);
        player = new ExoPlayer.Builder(this)
                .setMediaSourceFactory(new DefaultMediaSourceFactory(
                        new DefaultDataSource.Factory(this, audioCache.dataSourceFactory(this::resolveStreamUri))))
                .setAudioAttributes(new AudioAttributes.Builder().setUsage(C.USAGE_MEDIA)
                        .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build(), true)
                .setHandleAudioBecomingNoisy(true).setWakeMode(C.WAKE_MODE_NETWORK).build();
        player.setRepeatMode(playerRepeatMode(playbackSettings.repeatMode()));
        cacheSettings.register(cacheListener);
        playbackSettings.register(playbackListener);
        disk.execute(() -> {
            try { audioCache.applyLimit(cacheSettings.audioLimitMiB()); }
            catch (RuntimeException ignored) { /* Cache failures must not prevent playback. */ }
        });
        CacheMaintenance.schedule(this);
        if (connectivity != null) {
            try {
                connectivity.registerDefaultNetworkCallback(networkCallback);
                networkCallbackRegistered = true;
            } catch (SecurityException ignored) { /* Speculative requests remain disabled if unavailable. */ }
        }
        PendingIntent launch = PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        session = new MediaSession.Builder(this, player).setSessionActivity(launch).setCallback(new MediaSession.Callback() {
            @Override public MediaSession.ConnectionResult onConnect(MediaSession session, MediaSession.ControllerInfo controller) {
                MediaSession.ConnectionResult result = MediaSession.Callback.super.onConnect(session, controller);
                if (!getPackageName().equals(controller.getPackageName())) return result;
                return new MediaSession.ConnectionResult.AcceptedResultBuilder(session)
                        .setAvailablePlayerCommands(result.availablePlayerCommands)
                        .setAvailableSessionCommands(result.availableSessionCommands.buildUpon()
                                .add(new SessionCommand(RELOAD, Bundle.EMPTY))
                                .add(new SessionCommand(RETRY, Bundle.EMPTY))
                                .add(new SessionCommand(PLAY_LIBRARY, Bundle.EMPTY))
                                .add(new SessionCommand(PLAY_QUEUE, Bundle.EMPTY))
                                .add(new SessionCommand(STARTUP_PLAY, Bundle.EMPTY)).build()).build();
            }
            @Override public ListenableFuture<SessionResult> onCustomCommand(MediaSession session,
                    MediaSession.ControllerInfo controller, SessionCommand command, Bundle args) {
                if (!getPackageName().equals(controller.getPackageName()))
                    return Futures.immediateFuture(new SessionResult(androidx.media3.session.SessionError.ERROR_PERMISSION_DENIED));
                if (PLAY_LIBRARY.equals(command.customAction)) return playLibrary(args);
                if (PLAY_QUEUE.equals(command.customAction)) return playQueue(args);
                if (STARTUP_PLAY.equals(command.customAction)) return playOnStartup();
                if (RELOAD.equals(command.customAction)) loadQueue(false, true);
                else if (RETRY.equals(command.customAction)) {
                    if (loading) pendingPlay = true;
                    else loadQueue(true, true);
                } else return MediaSession.Callback.super.onCustomCommand(session, controller, command, args);
                return Futures.immediateFuture(new SessionResult(SessionResult.RESULT_SUCCESS));
            }
        }).build();
        player.addListener(new Player.Listener() {
            @Override public void onMediaItemTransition(MediaItem item, int reason) {
                persist();
                updatePreloading();
            }
            @Override public void onPlayWhenReadyChanged(boolean ready, int reason) {
                if (loading) pendingPlay = ready;
                persist();
                updatePreloading();
            }
            @Override public void onIsPlayingChanged(boolean playing) {
                if (!playing) persist();
                updatePreloading();
            }
            @Override public void onPlaybackStateChanged(int state) {
                if (!loading && (state == Player.STATE_READY || state == Player.STATE_BUFFERING)) publish("", false, false);
                updatePreloading();
            }
            @Override public void onPlayerError(PlaybackException error) {
                publish("播放失败，请检查网络后点击播放重试", false, true);
                persist();
            }
        });
        main.post(saveProgress);
        loadQueue(false, false);
    }

    @Override public MediaSession onGetSession(MediaSession.ControllerInfo info) { return session; }

    /** Maps the saved playback mode onto the live player; the default still loops the queue. */
    private static int playerRepeatMode(int mode) {
        if (mode == PlaybackSettings.MODE_SEQUENTIAL) return Player.REPEAT_MODE_OFF;
        if (mode == PlaybackSettings.MODE_SINGLE_LOOP) return Player.REPEAT_MODE_ONE;
        return Player.REPEAT_MODE_ALL;
    }

    private ListenableFuture<SessionResult> playOnStartup() {
        if (!playbackSettings.autoPlayOnStartup())
            return Futures.immediateFuture(new SessionResult(SessionResult.RESULT_SUCCESS));
        if (loading) {
            pendingPlay = true;
        } else if (player.getMediaItemCount() == 0) {
            loadQueue(true, false);
        } else {
            if (player.getPlaybackState() == Player.STATE_ENDED) player.seekToDefaultPosition();
            if (player.getPlaybackState() == Player.STATE_IDLE || player.getPlayerError() != null)
                player.prepare();
            player.play();
        }
        return Futures.immediateFuture(new SessionResult(SessionResult.RESULT_SUCCESS));
    }

    /** Native playlist preloading follows repeat/shuffle order and yields to normal player loading. */
    private void updatePreloading() {
        if (destroyed || player == null || cacheSettings == null) return;
        boolean allowed = cacheSettings.audioLimitMiB() > 0
                && cacheSettings.preloadMode() != CacheSettings.PRELOAD_OFF
                && player.getPlayWhenReady() && player.getPlaybackState() == Player.STATE_READY && !loading;
        if (allowed) {
            try {
                Network network = connectivity == null ? null : connectivity.getActiveNetwork();
                NetworkCapabilities capabilities = network == null ? null : connectivity.getNetworkCapabilities(network);
                allowed = capabilities != null && capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                        && (cacheSettings.preloadMode() == CacheSettings.PRELOAD_ALWAYS
                        || !connectivity.isActiveNetworkMetered());
            } catch (SecurityException ignored) { allowed = false; }
        }
        if (allowed != preloadEnabled) {
            preloadEnabled = allowed;
            player.setPreloadConfiguration(new ExoPlayer.PreloadConfiguration(allowed ? 10_000_000L : C.TIME_UNSET));
        }
    }

    /** Queue selection is checked against the service's current identity and exact queue position. */
    private ListenableFuture<SessionResult> playQueue(Bundle args) {
        int index = args.getInt("index", -1);
        String songId = args.getString("song_id", "");
        String expectedNamespace = args.getString("owner", "");
        try {
            ConfigStore.Connection connection = configStore.current();
            if (connection == null || !connection.namespace.equals(expectedNamespace)
                    || !queueNamespace.equals(expectedNamespace) || index < 0 || index >= songs.size()
                    || !songs.get(index).id.equals(songId))
                return Futures.immediateFuture(libraryResult("播放队列已变更，请刷新后重新选择"));
        } catch (java.security.GeneralSecurityException error) {
            return Futures.immediateFuture(libraryResult("无法读取连接设置，请重新打开连接设置"));
        }
        cancelLibraryRequest();
        generation++;
        loading = false;
        pendingPlay = false;
        player.seekToDefaultPosition(index);
        player.prepare();
        player.play();
        publish("", false, false);
        persist();
        updatePreloading();
        return Futures.immediateFuture(new SessionResult(SessionResult.RESULT_SUCCESS));
    }

    private void publish(String status, boolean busy, boolean error) {
        if (destroyed || session == null) return;
        Bundle extras = new Bundle();
        extras.putString(STATUS, status);
        extras.putBoolean(BUSY, busy);
        extras.putBoolean(ERROR, error);
        session.setSessionExtras(extras);
    }

    private void loadQueue(boolean autoplay, boolean forceNetwork) {
        cancelLibraryRequest();
        persist();
        final int request = ++generation;
        loading = true;
        player.pause();
        pendingPlay = autoplay;
        player.stop();
        player.clearMediaItems();
        songs = new ArrayList<>();
        owner = "";
        queueNamespace = "";
        updatePreloading();
        publish("正在连接音乐库…", true, false);
        worker.execute(() -> {
            try {
                ConfigStore.Connection connection = configStore.current();
                if (connection == null) {
                    main.post(() -> {
                        if (destroyed || request != generation) return;
                        loading = false; pendingPlay = false;
                        publish("尚未连接 · 请打开连接设置", false, false);
                    });
                    return;
                }
                ConfigStore.Source source = connection.source;
                String newOwner = connection.namespace + ":" + source.key();
                // Disk tasks are ordered, so the snapshot saved before this request is visible here.
                QueueStore.Snapshot snapshot = forceNetwork ? null : disk.submit(() -> {
                    QueueStore.Snapshot saved = queueStore.load(newOwner);
                    // A single-profile install can safely migrate the pre-cache queue identity once.
                    if (saved == null && configStore.profiles().size() == 1)
                        saved = queueStore.load(connection.config.fingerprint() + ":" + source.key());
                    return saved;
                }).get();
                GonicClient api = new GonicClient(connection.config);
                List<Song> loaded;
                int startIndex = 0;
                long startPosition = 0;
                if (snapshot != null) {
                    loaded = snapshot.songs;
                    startIndex = snapshot.index;
                    startPosition = snapshot.position;
                } else if (source.id.isEmpty()) {
                    loaded = api.randomSongs(100);
                } else {
                    LibraryRepository.Query query = new LibraryRepository.Query("playlist", source.id, 0, 100);
                    LibraryRepository.Snapshot cached = forceNetwork ? null : libraryRepository.cached(connection, query);
                    loaded = cached == null ? libraryRepository.fetch(connection, query).songs : cached.songs;
                }
                List<MediaItem> items = mediaItems(loaded, connection.namespace);
                final int index = startIndex;
                final long position = startPosition;
                main.post(() -> {
                    if (destroyed || request != generation) return;
                    if (!configStore.isCurrent(connection)) {
                        loadQueue(false, false);
                        return;
                    }
                    loading = false;
                    if (items.isEmpty()) {
                        disk.execute(() -> queueStore.clear(newOwner));
                        pendingPlay = false;
                        publish("当前来源没有歌曲，请在连接设置中选择其他来源", false, true);
                        return;
                    }
                    owner = newOwner;
                    queueNamespace = connection.namespace;
                    songs = new ArrayList<>(loaded);
                    player.setMediaItems(items, index, position);
                    // Preparing is deferred until a user asks to play, keeping startup quiet and light.
                    if (pendingPlay) { player.prepare(); player.play(); }
                    pendingPlay = false;
                    publish("", false, false);
                    persist();
                });
            } catch (Exception error) {
                String message = error instanceof java.io.IOException || error instanceof IllegalArgumentException
                        ? error.getMessage() : "无法读取配置，请在连接设置中重新保存";
                if (message == null || message.trim().isEmpty()) message = "连接失败，请检查网络和服务器地址后重试";
                final String safeMessage = message;
                main.post(() -> {
                    if (destroyed || request != generation) return;
                    loading = false; pendingPlay = false;
                    publish(safeMessage, false, true);
                });
            }
        });
    }

    /** Reuse the exact immutable list the user saw; authenticated audio URLs stay in memory. */
    private ListenableFuture<SessionResult> playLibrary(Bundle args) {
        String kind = args.getString("kind", "");
        String id = args.getString("id", "");
        String selectedSong = args.getString("song_id", "");
        String expectedOwner = args.getString("owner", "");
        String version = args.getString("snapshot_version", "");
        int occurrence = args.getInt("song_occurrence", -1);
        int offset = args.getInt("offset"), size = args.getInt("size", 100);
        int selectedIndex = args.getInt("index", -1);
        if (!("album".equals(kind) || "playlist".equals(kind) || "songs".equals(kind))
                || (!"songs".equals(kind) && id.trim().isEmpty()) || selectedSong.isEmpty()
                || expectedOwner.isEmpty() || version.isEmpty() || occurrence < 0
                || selectedIndex < 0 || offset < 0 || size < 1 || size > 500) {
            return Futures.immediateFuture(libraryResult("播放请求无效，请刷新音乐库后重试"));
        }
        cancelLibraryRequest();
        SettableFuture<SessionResult> result = SettableFuture.create();
        libraryRequest = result;
        final int request = ++generation;
        loading = true;
        updatePreloading();
        // Keep the existing queue playing until the replacement has loaded successfully.
        publish("正在准备所选歌曲…", true, false);
        worker.execute(() -> {
            try {
                ConfigStore.Connection connection = configStore.current();
                if (connection == null || !connection.namespace.equals(expectedOwner))
                    throw new SelectionException("连接设置已变更，请刷新音乐库后重新选曲");
                LibraryRepository.Query query = new LibraryRepository.Query(kind, id, offset, size);
                LibraryRepository.Snapshot snapshot = libraryRepository.exact(connection, query, version);
                if (snapshot == null)
                    throw new SelectionException("列表缓存已更新或被清理，请刷新音乐库后重新选曲");
                List<Song> loaded = snapshot.songs;
                if (loaded.isEmpty()) throw new SelectionException("所选列表没有歌曲，请刷新后重试");
                if (selectedIndex >= loaded.size() || !selectedSong.equals(loaded.get(selectedIndex).id))
                    throw new SelectionException("歌曲列表已变更，请刷新后重新选择");
                int foundOccurrence = 0;
                for (int i = 0; i < selectedIndex; i++)
                    if (selectedSong.equals(loaded.get(i).id)) foundOccurrence++;
                if (foundOccurrence != occurrence)
                    throw new SelectionException("歌曲位置已变更，请刷新后重新选择");
                final int index = selectedIndex;
                String newOwner = connection.namespace + ":" + connection.source.key();
                List<MediaItem> items = mediaItems(loaded, connection.namespace);
                main.post(() -> {
                    if (destroyed || request != generation) return;
                    if (!configStore.isCurrent(connection)) {
                        loading = false;
                        pendingPlay = false;
                        libraryRequest = null;
                        String message = "连接设置已变更，请刷新音乐库后重新选曲";
                        publish(message, false, true);
                        updatePreloading();
                        result.set(libraryResult(message));
                        return;
                    }
                    persist();
                    loading = false;
                    pendingPlay = false;
                    owner = newOwner;
                    queueNamespace = connection.namespace;
                    songs = new ArrayList<>(loaded);
                    player.setMediaItems(items, index, 0);
                    player.prepare();
                    player.play();
                    publish("", false, false);
                    persist();
                    libraryRequest = null;
                    result.set(new SessionResult(SessionResult.RESULT_SUCCESS));
                });
            } catch (Exception error) {
                final String safeMessage = error instanceof SelectionException ? error.getMessage()
                        : "准备歌曲失败，请刷新音乐库或检查连接设置后重试";
                main.post(() -> {
                    if (destroyed || request != generation) return;
                    loading = false;
                    pendingPlay = false;
                    publish(safeMessage, false, true);
                    updatePreloading();
                    libraryRequest = null;
                    result.set(libraryResult(safeMessage));
                });
            }
        });
        return result;
    }

    private static final class SelectionException extends java.io.IOException {
        SelectionException(String message) { super(message); }
    }

    private static SessionResult libraryResult(String message) {
        Bundle extras = new Bundle();
        extras.putString(STATUS, message);
        return new SessionResult(SessionError.ERROR_UNKNOWN, extras);
    }

    private void cancelLibraryRequest() {
        if (libraryRequest == null) return;
        libraryRequest.set(libraryResult("播放请求已更新，请重新选曲"));
        libraryRequest = null;
    }

    private Uri resolveStreamUri(Uri opaqueUri) throws IOException {
        if (opaqueUri == null || !"gonic".equals(opaqueUri.getScheme())
                || !"stream".equals(opaqueUri.getAuthority()) || opaqueUri.getQuery() != null
                || opaqueUri.getFragment() != null || opaqueUri.getPathSegments().size() != 2) {
            throw new IOException("音频标识无效");
        }
        String expectedNamespace = opaqueUri.getPathSegments().get(0);
        String songId = opaqueUri.getPathSegments().get(1);
        if (expectedNamespace.trim().isEmpty() || songId.trim().isEmpty())
            throw new IOException("音频标识无效");
        try {
            ConfigStore.Connection connection = configStore.current();
            if (connection == null || !connection.namespace.equals(expectedNamespace))
                throw new IOException("连接已更改，请重新加载音乐库");
            return Uri.parse(new GonicClient(connection.config).streamUrl(songId));
        } catch (java.security.GeneralSecurityException | IllegalArgumentException error) {
            throw new IOException("无法读取连接设置");
        }
    }

    static Uri opaqueStreamUri(String namespace, String songId) {
        return new Uri.Builder().scheme("gonic").authority("stream")
                .appendPath(namespace).appendPath(songId).build();
    }

    private List<MediaItem> mediaItems(List<Song> loaded, String namespace) {
        List<MediaItem> items = new ArrayList<>();
        for (Song song : loaded) {
            Bundle extras = new Bundle();
            extras.putLong("duration_seconds", song.durationSeconds);
            Uri opaqueUri = opaqueStreamUri(namespace, song.id);
            items.add(new MediaItem.Builder().setMediaId(song.id).setUri(opaqueUri)
                    .setCustomCacheKey(audioCache.key(namespace, song.id))
                    .setMediaMetadata(new MediaMetadata.Builder().setTitle(song.title)
                            .setArtist(song.artist).setAlbumTitle(song.album).setExtras(extras).build()).build());
        }
        return items;
    }

    private void persist() {
        if (player == null || songs.isEmpty() || owner.isEmpty() || player.getMediaItemCount() == 0) return;
        String savedOwner = owner;
        List<Song> savedSongs = new ArrayList<>(songs);
        int index = Math.max(0, player.getCurrentMediaItemIndex());
        long position = Math.max(0, player.getCurrentPosition());
        disk.execute(() -> queueStore.save(savedOwner, savedSongs, index, position));
    }

    @Override public void onTaskRemoved(Intent rootIntent) {
        if (player == null || !player.getPlayWhenReady()) stopSelf();
    }

    @Override public void onDestroy() {
        cancelLibraryRequest();
        persist();
        destroyed = true;
        generation++;
        if (cacheSettings != null) cacheSettings.unregister(cacheListener);
        if (playbackSettings != null) playbackSettings.unregister(playbackListener);
        if (networkCallbackRegistered && connectivity != null) connectivity.unregisterNetworkCallback(networkCallback);
        main.removeCallbacksAndMessages(null);
        worker.shutdownNow();
        if (session != null) session.release();
        if (player != null) player.release();
        disk.shutdown();
        super.onDestroy();
    }
}
