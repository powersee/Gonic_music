package io.github.gonicdrive;

import android.app.Activity;
import android.content.ComponentName;
import android.graphics.Typeface;
import android.os.Bundle;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ProgressBar;
import android.widget.TextView;
import androidx.media3.common.MediaItem;
import androidx.media3.common.MediaMetadata;
import androidx.media3.common.Player;
import androidx.media3.session.MediaController;
import androidx.media3.session.SessionCommand;
import androidx.media3.session.SessionResult;
import androidx.media3.session.SessionToken;
import com.google.common.util.concurrent.ListenableFuture;
import io.github.gonicdrive.api.Album;
import io.github.gonicdrive.api.Playlist;
import io.github.gonicdrive.api.Song;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Read-only library browsing; the playback service owns every queue change. */
@SuppressWarnings("UnsafeOptInUsageError")
public final class LibraryActivity extends Activity {
    private static final String ALBUMS = "albums", SONGS = "songs", PLAYLISTS = "playlists", QUEUE = "queue";
    private static final int PAGE_SIZE = 100;
    private final ExecutorService network = Executors.newFixedThreadPool(2);
    private final List<Album> albums = new ArrayList<>();
    private final List<Playlist> playlists = new ArrayList<>();
    private final List<Song> songs = new ArrayList<>();
    private final LibraryAdapter adapter = new LibraryAdapter();
    private String tab = ALBUMS, detailId = "", detailTitle = "", loadedOwner = "";
    private int offset, generation, queueIndex = -1;
    private int browsePosition, browseTop;
    private boolean restoreBrowseScroll, loading, refreshing, selecting, destroyed, pageHasMore, firstStart = true;
    private LibraryRepository repository;
    private LibraryRepository.Query activeQuery;
    private LibraryRepository.Snapshot displayedSnapshot;
    private TextView heading, summary, message, page;
    private Button back, refresh, playAll, previousPage, nextPage;
    private final Button[] tabs = new Button[4];
    private View pagination;
    private ProgressBar progress;
    private ListView list;
    private MediaController controller;
    private ListenableFuture<MediaController> connecting;
    private final Player.Listener playerListener = new Player.Listener() {
        @Override public void onEvents(Player player, Player.Events events) {
            if (QUEUE.equals(tab)) showQueue(); else adapter.notifyDataSetChanged();
        }
    };

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        repository = LibraryRepository.get(this);
        setContentView(R.layout.activity_library);
        UiWindow.fit(this, findViewById(R.id.library_root), false);
        GlassUi.install(findViewById(R.id.library_root));
        GlassUi.surface(findViewById(R.id.library_header), 24);
        GlassUi.surface(findViewById(R.id.library_tabs), 24);
        GlassUi.surface(findViewById(R.id.library_content_pane), 26);
        heading = findViewById(R.id.library_title);
        summary = findViewById(R.id.library_summary);
        message = findViewById(R.id.library_message);
        page = findViewById(R.id.library_page);
        back = findViewById(R.id.library_back);
        refresh = findViewById(R.id.library_refresh);
        playAll = findViewById(R.id.library_play_all);
        GlassUi.primary(playAll);
        previousPage = findViewById(R.id.library_previous_page);
        nextPage = findViewById(R.id.library_next_page);
        pagination = findViewById(R.id.library_pagination);
        progress = findViewById(R.id.library_progress);
        list = findViewById(R.id.library_list);
        tabs[0] = findViewById(R.id.tab_albums);
        tabs[1] = findViewById(R.id.tab_songs);
        tabs[2] = findViewById(R.id.tab_playlists);
        tabs[3] = findViewById(R.id.tab_queue);
        String[] kinds = {ALBUMS, SONGS, PLAYLISTS, QUEUE};
        for (int i = 0; i < tabs.length; i++) {
            final String kind = kinds[i];
            tabs[i].setOnClickListener(view -> changeTab(kind));
        }
        back.setOnClickListener(view -> navigateBack());
        refresh.setOnClickListener(view -> load(true));
        previousPage.setOnClickListener(view -> changePage(-PAGE_SIZE));
        nextPage.setOnClickListener(view -> changePage(PAGE_SIZE));
        playAll.setOnClickListener(view -> playSong(0));
        list.setAdapter(adapter);
        list.setOnItemClickListener((parent, view, position, id) -> openItem(position));
        if (state != null) {
            tab = state.getString("tab", ALBUMS);
            detailId = state.getString("detail_id", "");
            detailTitle = state.getString("detail_title", "");
            offset = Math.max(0, state.getInt("offset"));
            browsePosition = Math.max(0, state.getInt("browse_position"));
            browseTop = state.getInt("browse_top");
            restoreBrowseScroll = state.getBoolean("restore_browse_scroll", false);
        } else if (getIntent().getBooleanExtra("queue", false)) tab = QUEUE;
        load();
    }

    @Override protected void onStart() {
        super.onStart();
        if (firstStart) firstStart = false;
        else load();
        connect();
    }

    private void connect() {
        if (connecting != null) return;
        ListenableFuture<MediaController> request = new MediaController.Builder(this,
                new SessionToken(this, new ComponentName(this, PlaybackService.class)))
                .setListener(new MediaController.Listener() {
                    @Override public void onDisconnected(MediaController disconnected) {
                        if (controller != disconnected) return;
                        controller = null;
                        connecting = null;
                        selecting = false;
                        updateChrome();
                        showMessage("播放器连接已断开，请点击刷新重试", true);
                    }
                }).buildAsync();
        connecting = request;
        request.addListener(() -> {
            if (gone() || connecting != request) return;
            try {
                controller = request.get();
                controller.addListener(playerListener);
                if (QUEUE.equals(tab)) showQueue();
                updateChrome();
            } catch (Exception error) {
                connecting = null;
                showMessage("播放器连接失败，请点击刷新重试", true);
            }
        }, getMainExecutor());
    }

    private void changeTab(String kind) {
        if (selecting || kind.equals(tab) && detailId.isEmpty()) return;
        tab = kind;
        detailId = "";
        detailTitle = "";
        offset = 0;
        load();
    }

    private void changePage(int delta) {
        if (loading || selecting) return;
        offset = Math.max(0, offset + delta);
        load();
    }

    private void load() { load(false); }

    private void load(boolean forceNetwork) {
        final int request = ++generation;
        queueIndex = -1;
        if (QUEUE.equals(tab)) {
            activeQuery = null;
            clearSnapshot();
            loading = false;
            refreshing = false;
            showQueue();
            return;
        }
        final LibraryRepository.Query query = queryFor(tab, detailId, offset);
        final boolean sameQuery = query.equals(activeQuery);
        final boolean hadDisplay = sameQuery && displayedSnapshot != null;
        final boolean restoreBrowse = restoreBrowseScroll && detailId.isEmpty()
                && (ALBUMS.equals(tab) || PLAYLISTS.equals(tab));
        final int targetPosition = restoreBrowse ? browsePosition : 0;
        final int targetTop = restoreBrowse ? browseTop : 0;
        final String previousOwner = hadDisplay ? loadedOwner : "";
        final int previousPosition = hadDisplay ? list.getFirstVisiblePosition() : 0;
        final View firstChild = hadDisplay ? list.getChildAt(0) : null;
        final int previousTop = firstChild == null ? 0 : firstChild.getTop();
        if (!sameQuery) {
            clearSnapshot();
            activeQuery = query;
            list.setSelection(0);
        }
        pageHasMore = hadDisplay && itemCount() >= PAGE_SIZE;
        if (controller == null && connecting == null && !isFinishing()) connect();
        loading = !hadDisplay;
        refreshing = true;
        showMessage(hadDisplay ? (forceNetwork ? "正在刷新音乐库…" : "正在检查音乐库更新…")
                : "正在读取音乐库…", false);
        updateChrome();
        adapter.notifyDataSetChanged();

        network.execute(() -> {
            final ConfigStore store = new ConfigStore(this);
            final ConfigStore.Connection[] capturedConnection = new ConfigStore.Connection[1];
            final ConfigStore.Connection connection;
            try {
                connection = store.current();
                if (connection == null) throw new java.io.IOException("请先返回播放器，打开连接设置并保存服务器信息");
                capturedConnection[0] = connection;
                final boolean ownerChanged = !previousOwner.isEmpty() && !previousOwner.equals(connection.namespace);
                runOnUiThread(() -> {
                    if (gone() || request != generation || !store.isCurrent(connection)) return;
                    if (ownerChanged) {
                        clearSnapshot();
                        loading = true;
                        showMessage("正在读取当前服务器音乐库…", false);
                        updateChrome();
                    }
                });

                LibraryRepository.Snapshot cached = forceNetwork ? null : repository.cached(connection, query);
                if (cached != null) {
                    final LibraryRepository.Snapshot cachedResult = cached;
                    runOnUiThread(() -> {
                        if (gone() || request != generation || !store.isCurrent(connection)) return;
                        if (cachedResult.owner.equals(connection.namespace)) {
                            displaySnapshot(cachedResult);
                            restoreScroll(hadDisplay, previousPosition, previousTop);
                            restoreScroll(restoreBrowse, targetPosition, targetTop);
                        }
                        if (cachedResult.fresh() && !forceNetwork) {
                            if (restoreBrowse) restoreBrowseScroll = false;
                            loading = false;
                            refreshing = false;
                            finishContentMessage();
                        } else {
                            loading = false;
                            refreshing = true;
                            showMessage("正在后台更新音乐库…", false);
                        }
                        updateChrome();
                    });
                    if (cached.fresh() && !forceNetwork) return;
                }

                LibraryRepository.Snapshot fetched = repository.fetch(connection, query);
                runOnUiThread(() -> {
                    if (gone() || request != generation || !store.isCurrent(connection)
                            || !connection.namespace.equals(fetched.owner)) return;
                    displaySnapshot(fetched);
                    restoreScroll(hadDisplay, previousPosition, previousTop);
                    restoreScroll(restoreBrowse, targetPosition, targetTop);
                    if (restoreBrowse) restoreBrowseScroll = false;
                    loading = false;
                    refreshing = false;
                    finishContentMessage();
                    updateChrome();
                });
            } catch (Exception error) {
                ConfigStore.Connection attempted = capturedConnection[0];
                final boolean sameIdentityAtFailure = attempted != null && store.isCurrent(attempted)
                        && (previousOwner.isEmpty() || previousOwner.equals(attempted.namespace));
                runOnUiThread(() -> {
                    if (gone() || request != generation) return;
                    boolean sameIdentityNow = sameIdentityAtFailure && attempted != null
                            && store.isCurrent(attempted);
                    loading = false;
                    refreshing = false;
                    if ((displayedSnapshot != null && (!sameIdentityNow
                            || !loadedOwner.equals(attempted.namespace)))
                            || (!sameIdentityNow && !previousOwner.isEmpty())) {
                        clearSnapshot();
                        showMessage("服务器连接已变化，请重新读取音乐库", true);
                    } else if (displayedSnapshot != null && sameIdentityNow
                            && loadedOwner.equals(attempted.namespace)) {
                        showMessage("网络更新失败，已保留现有内容；点击刷新重试", true);
                    } else {
                        String messageText = error instanceof java.io.IOException
                                ? error.getMessage() : "无法读取音乐库，请检查连接设置后重试";
                        showMessage(messageText == null ? "无法读取音乐库，请点击刷新重试" : messageText, true);
                    }
                    updateChrome();
                });
            }
        });
    }

    private LibraryRepository.Query queryFor(String requestedTab, String requestedId, int requestedOffset) {
        if (ALBUMS.equals(requestedTab)) {
            return requestedId.isEmpty()
                    ? new LibraryRepository.Query("albums", "", requestedOffset, PAGE_SIZE)
                    : new LibraryRepository.Query("album", requestedId, 0, PAGE_SIZE);
        }
        if (PLAYLISTS.equals(requestedTab)) {
            return requestedId.isEmpty()
                    ? new LibraryRepository.Query("playlists", "", 0, PAGE_SIZE)
                    : new LibraryRepository.Query("playlist", requestedId, 0, PAGE_SIZE);
        }
        return new LibraryRepository.Query("songs", "", requestedOffset, PAGE_SIZE);
    }

    private void clearSnapshot() {
        displayedSnapshot = null;
        loadedOwner = "";
        albums.clear();
        playlists.clear();
        songs.clear();
        adapter.notifyDataSetChanged();
    }

    private void displaySnapshot(LibraryRepository.Snapshot snapshot) {
        displayedSnapshot = snapshot;
        loadedOwner = snapshot.owner;
        albums.clear(); albums.addAll(snapshot.albums);
        playlists.clear(); playlists.addAll(snapshot.playlists);
        songs.clear(); songs.addAll(snapshot.songs);
        pageHasMore = (ALBUMS.equals(tab) && detailId.isEmpty() || SONGS.equals(tab))
                && itemCount() >= PAGE_SIZE;
        adapter.notifyDataSetChanged();
    }

    private void restoreScroll(boolean preserve, int position, int top) {
        if (preserve && itemCount() > 0) list.setSelectionFromTop(Math.min(position, itemCount() - 1), top);
    }

    private void finishContentMessage() {
        if (itemCount() == 0) showMessage(emptyMessage(), false);
        else hideMessage();
    }

    private void showQueue() {
        if (!QUEUE.equals(tab) || gone()) return;
        songs.clear();
        queueIndex = -1;
        if (controller != null) {
            for (int i = 0; i < controller.getMediaItemCount(); i++) {
                MediaItem item = controller.getMediaItemAt(i);
                MediaMetadata metadata = item.mediaMetadata;
                songs.add(new Song(item.mediaId, text(metadata.title, "未命名歌曲"),
                        text(metadata.artist, "未知歌手"), text(metadata.albumTitle, ""),
                        metadata.extras == null ? 0 : metadata.extras.getLong("duration_seconds")));
            }
            queueIndex = controller.getCurrentMediaItemIndex();
        }
        adapter.notifyDataSetChanged();
        if (controller == null) showMessage("正在连接播放器…", false);
        else if (songs.isEmpty()) showMessage("队列里还没有歌曲，可以从专辑、歌曲或歌单中选择播放", false);
        else if (!selecting) hideMessage();
        updateChrome();
    }

    private String emptyMessage() {
        if (!detailId.isEmpty()) return "这里还没有歌曲，请返回选择其他" + (ALBUMS.equals(tab) ? "专辑" : "歌单");
        if (offset > 0) return "已经到最后一页了，可以点击上一页返回";
        if (ALBUMS.equals(tab)) return "音乐库中还没有专辑，请在服务器扫描音乐后刷新";
        if (PLAYLISTS.equals(tab)) return "还没有歌单，请在服务器创建歌单后刷新";
        return "没有读取到歌曲，请确认服务器已扫描音乐后刷新";
    }

    private void openItem(int position) {
        if (loading || selecting || position < 0 || position >= itemCount()) return;
        if (ALBUMS.equals(tab) && detailId.isEmpty()) {
            saveBrowseScroll();
            Album album = albums.get(position);
            detailId = album.id; detailTitle = album.name; load();
        } else if (PLAYLISTS.equals(tab) && detailId.isEmpty()) {
            saveBrowseScroll();
            Playlist playlist = playlists.get(position);
            detailId = playlist.id; detailTitle = playlist.name; load();
        } else playSong(position);
    }

    private void playSong(int position) {
        if (selecting || loading || position < 0 || position >= songs.size()) return;
        if (QUEUE.equals(tab)) { playQueue(position); return; }
        if (controller == null) { connect(); showMessage("播放器还未连接，请稍后再试", true); return; }
        final LibraryRepository.Snapshot selectionSnapshot = displayedSnapshot;
        if (selectionSnapshot == null || loadedOwner.isEmpty() || !loadedOwner.equals(selectionSnapshot.owner)) {
            showMessage("歌曲列表已更新，请刷新后重新选择", true);
            return;
        }
        final Song selectedSong = songs.get(position);
        Bundle args = new Bundle();
        args.putString("kind", selectionSnapshot.query.kind);
        args.putString("id", selectionSnapshot.query.id);
        args.putString("song_id", selectedSong.id);
        args.putString("owner", selectionSnapshot.owner);
        args.putString("snapshot_version", Long.toString(selectionSnapshot.version));
        args.putInt("song_occurrence", occurrenceAt(position, selectedSong.id));
        args.putInt("index", position);
        args.putInt("offset", selectionSnapshot.query.offset);
        args.putInt("size", selectionSnapshot.query.size);
        selecting = true;
        showMessage("正在准备播放…", false);
        updateChrome();
        sendPlayCommand(PlaybackService.PLAY_LIBRARY, args);
    }

    private int occurrenceAt(int position, String songId) {
        int occurrence = 0;
        for (int i = 0; i < position; i++) if (songId.equals(songs.get(i).id)) occurrence++;
        return occurrence;
    }

    private void playQueue(int position) {
        if (controller == null) { connect(); showMessage("播放器还未连接，请稍后再试", true); return; }
        final Song selected = songs.get(position);
        final int request = generation;
        selecting = true;
        showMessage("正在切换播放…", false);
        updateChrome();
        network.execute(() -> {
            final ConfigStore store = new ConfigStore(this);
            try {
                ConfigStore.Connection connection = store.current();
                if (connection == null) throw new java.io.IOException("当前没有可用的服务器连接");
                runOnUiThread(() -> {
                    if (gone() || request != generation || !store.isCurrent(connection)) {
                        selecting = false;
                        updateChrome();
                        return;
                    }
                    Bundle args = new Bundle();
                    args.putString("song_id", selected.id);
                    args.putInt("index", position);
                    args.putString("owner", connection.namespace);
                    sendPlayCommand(PlaybackService.PLAY_QUEUE, args);
                });
            } catch (Exception error) {
                runOnUiThread(() -> {
                    if (gone() || request != generation) return;
                    selecting = false;
                    showMessage(error instanceof java.io.IOException && error.getMessage() != null
                            ? error.getMessage() : "无法切换队列歌曲，请重试", true);
                    updateChrome();
                });
            }
        });
    }

    private void sendPlayCommand(String action, Bundle args) {
        ListenableFuture<SessionResult> result = controller.sendCustomCommand(
                new SessionCommand(action, Bundle.EMPTY), args);
        result.addListener(() -> {
            if (gone()) return;
            selecting = false;
            try {
                SessionResult response = result.get();
                if (response.resultCode == SessionResult.RESULT_SUCCESS) { finish(); return; }
                showMessage(response.extras.getString(PlaybackService.STATUS, "无法播放，请刷新后重试"), true);
            } catch (Exception error) { showMessage("无法连接播放器，请重试", true); }
            updateChrome();
        }, getMainExecutor());
    }

    private void updateChrome() {
        if (heading == null) return;
        String[] kinds = {ALBUMS, SONGS, PLAYLISTS, QUEUE};
        String[] labels = {"专辑", "歌曲", "歌单", "队列"};
        for (int i = 0; i < tabs.length; i++) {
            boolean selected = kinds[i].equals(tab);
            tabs[i].setSelected(selected);
            tabs[i].setText(selected ? labels[i] + " · 当前" : labels[i]);
            tabs[i].setTextColor(getColor(selected ? R.color.accent : R.color.text_secondary));
            tabs[i].setEnabled(!selecting);
        }
        boolean detail = !detailId.isEmpty();
        boolean paged = !detail && (ALBUMS.equals(tab) || SONGS.equals(tab));
        heading.setText(detail ? detailTitle : "音乐库");
        back.setText(detail ? (ALBUMS.equals(tab) ? "返回专辑" : "返回歌单") : "返回播放器");
        back.setEnabled(!selecting);
        refresh.setEnabled(!loading && !refreshing && !selecting);
        progress.setVisibility(loading || refreshing || selecting ? View.VISIBLE : View.GONE);
        list.setEnabled(!selecting);
        boolean playable = !songs.isEmpty() && !QUEUE.equals(tab);
        playAll.setVisibility(playable ? View.VISIBLE : View.GONE);
        playAll.setText(SONGS.equals(tab) ? "播放本页" : "播放全部");
        playAll.setEnabled(!loading && !selecting && controller != null);
        pagination.setVisibility(paged ? View.VISIBLE : View.GONE);
        previousPage.setEnabled(offset > 0 && !loading && !selecting);
        nextPage.setEnabled(pageHasMore && !loading && !selecting);
        page.setText("第 " + (offset / PAGE_SIZE + 1) + " 页 · 每页最多 " + PAGE_SIZE + " 项");
        if (loading) summary.setText("正在加载…");
        else if (QUEUE.equals(tab)) summary.setText(songs.isEmpty() ? "当前播放队列" : songs.size() + " 首 · 点击歌曲切换播放");
        else if (detail) summary.setText(songs.size() + " 首 · " + totalDuration() + " · 点击歌曲播放");
        else if (SONGS.equals(tab)) summary.setText("本页 " + songs.size() + " 首 · 点击歌曲播放本页列表");
        else if (ALBUMS.equals(tab)) summary.setText("本页 " + albums.size() + " 张专辑 · 点击查看歌曲");
        else summary.setText(playlists.size() + " 个歌单 · 点击查看歌曲");
    }

    private String totalDuration() {
        long seconds = 0;
        for (Song song : songs) seconds += song.durationSeconds;
        return seconds < 60 ? seconds + " 秒" : seconds / 60 + " 分钟";
    }
    private int itemCount() {
        if (!detailId.isEmpty() || SONGS.equals(tab) || QUEUE.equals(tab)) return songs.size();
        return ALBUMS.equals(tab) ? albums.size() : playlists.size();
    }
    private void showMessage(String value, boolean error) {
        message.setText(value == null ? "读取失败，请刷新重试" : value);
        message.setTextColor(getColor(error ? R.color.error : R.color.text_secondary));
        message.setVisibility(View.VISIBLE);
    }
    private void hideMessage() { message.setVisibility(View.GONE); }
    private boolean gone() { return destroyed || isFinishing() || isDestroyed(); }
    private static String text(CharSequence value, String fallback) { return value == null || value.length() == 0 ? fallback : value.toString(); }
    private int dp(int value) { return Math.round(value * getResources().getDisplayMetrics().density); }
    private static String duration(long seconds) { return seconds <= 0 ? "--:--" : String.format(Locale.ROOT, "%d:%02d", seconds / 60, seconds % 60); }

    private void saveBrowseScroll() {
        browsePosition = list.getFirstVisiblePosition();
        View firstChild = list.getChildAt(0);
        browseTop = firstChild == null ? 0 : firstChild.getTop();
        restoreBrowseScroll = true;
    }

    private void navigateBack() {
        if (selecting) return;
        if (detailId.isEmpty()) finish();
        else { detailId = ""; detailTitle = ""; load(); }
    }
    @Override public void onBackPressed() { navigateBack(); }
    @Override protected void onSaveInstanceState(Bundle state) {
        state.putString("tab", tab);
        state.putString("detail_id", detailId);
        state.putString("detail_title", detailTitle);
        state.putInt("offset", offset);
        state.putInt("browse_position", browsePosition);
        state.putInt("browse_top", browseTop);
        state.putBoolean("restore_browse_scroll", restoreBrowseScroll);
        super.onSaveInstanceState(state);
    }
    @Override protected void onStop() {
        if (controller != null) controller.removeListener(playerListener);
        controller = null;
        ListenableFuture<MediaController> released = connecting;
        connecting = null;
        if (released != null) MediaController.releaseFuture(released);
        super.onStop();
    }
    @Override protected void onDestroy() {
        destroyed = true;
        generation++;
        network.shutdownNow();
        super.onDestroy();
    }

    private final class LibraryAdapter extends BaseAdapter {
        @Override public int getCount() { return itemCount(); }
        @Override public Object getItem(int position) { return position; }
        @Override public long getItemId(int position) { return position; }
        @Override public View getView(int position, View recycled, ViewGroup parent) {
            LinearLayout row;
            if (recycled instanceof LinearLayout) row = (LinearLayout) recycled;
            else {
                row = new LinearLayout(LibraryActivity.this);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setMinimumHeight(dp(76));
                row.setPadding(dp(16), dp(10), dp(16), dp(10));
                GlassUi.row(row);
                TextView number = new TextView(LibraryActivity.this);
                number.setTextSize(16);
                number.setTypeface(Typeface.MONOSPACE);
                number.setGravity(Gravity.CENTER);
                row.addView(number, new LinearLayout.LayoutParams(dp(48), ViewGroup.LayoutParams.WRAP_CONTENT));
                LinearLayout lines = new LinearLayout(LibraryActivity.this);
                lines.setOrientation(LinearLayout.VERTICAL);
                lines.setPadding(0, 0, dp(16), 0);
                TextView title = new TextView(LibraryActivity.this);
                title.setTextSize(20);
                title.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
                title.setMaxLines(1);
                title.setEllipsize(TextUtils.TruncateAt.END);
                lines.addView(title);
                TextView subtitle = new TextView(LibraryActivity.this);
                subtitle.setTextSize(15);
                subtitle.setTextColor(getColor(R.color.text_secondary));
                subtitle.setPadding(0, dp(4), 0, 0);
                subtitle.setMaxLines(1);
                subtitle.setEllipsize(TextUtils.TruncateAt.END);
                lines.addView(subtitle);
                row.addView(lines, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
                TextView trailing = new TextView(LibraryActivity.this);
                trailing.setTextSize(14);
                trailing.setTextColor(getColor(R.color.text_secondary));
                trailing.setPadding(dp(4), 0, 0, 0);
                row.addView(trailing);
            }
            TextView number = (TextView) row.getChildAt(0);
            LinearLayout lines = (LinearLayout) row.getChildAt(1);
            TextView title = (TextView) lines.getChildAt(0), subtitle = (TextView) lines.getChildAt(1);
            TextView trailing = (TextView) row.getChildAt(2);
            int ordinal = position + 1 + (detailId.isEmpty() && (ALBUMS.equals(tab) || SONGS.equals(tab)) ? offset : 0);
            number.setText(String.format(Locale.ROOT, "%02d", ordinal));
            boolean current = false;
            if (ALBUMS.equals(tab) && detailId.isEmpty()) {
                Album album = albums.get(position);
                title.setText(text(album.name, "未命名专辑"));
                subtitle.setText(text(album.artist, "未知歌手") + (album.year > 0 ? " · " + album.year : ""));
                trailing.setText(album.songCount + " 首");
            } else if (PLAYLISTS.equals(tab) && detailId.isEmpty()) {
                Playlist playlist = playlists.get(position);
                title.setText(text(playlist.name, "未命名歌单"));
                subtitle.setText("歌单 · " + playlist.songCount + " 首歌曲");
                trailing.setText("查看歌曲");
            } else {
                Song song = songs.get(position);
                current = controller != null && controller.getCurrentMediaItem() != null
                        && (QUEUE.equals(tab) ? position == queueIndex : song.id.equals(controller.getCurrentMediaItem().mediaId));
                title.setText((current ? (controller.getPlayWhenReady() ? "播放中 · " : "当前 · ") : "")
                        + text(song.title, "未命名歌曲"));
                subtitle.setText(text(song.artist, "未知歌手") + (song.album == null || song.album.isEmpty() ? "" : " / " + song.album));
                trailing.setText(duration(song.durationSeconds));
            }
            row.setSelected(current);
            number.setTextColor(getColor(current ? R.color.accent : R.color.text_secondary));
            title.setTextColor(getColor(current ? R.color.accent : R.color.text_primary));
            row.setContentDescription(number.getText() + "，" + title.getText() + "，" + subtitle.getText() + "，" + trailing.getText());
            row.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_YES);
            number.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            lines.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
            trailing.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            return row;
        }
    }
}
