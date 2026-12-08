package io.github.gonicdrive;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.ComponentName;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.os.Build;
import android.os.Bundle;
import android.os.SystemClock;
import android.view.View;
import android.widget.TextView;
import androidx.media3.common.Player;
import androidx.media3.session.MediaController;
import androidx.media3.session.SessionToken;
import io.github.gonicdrive.api.ServerConfig;
import java.io.File;
import java.io.FileOutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/** Emulator-only regression for actual settings choices, live home reuse, and playback continuity. */
public final class HomeAppearanceInstrumentation extends Instrumentation {
    private Bundle arguments;
    private int checks;
    private MediaController controller;
    private MainActivity home;
    private Activity secondary;

    @Override public void onCreate(Bundle arguments) {
        super.onCreate(arguments);
        this.arguments = arguments == null ? Bundle.EMPTY : arguments;
        start();
    }

    @Override public void onStart() {
        Bundle result = new Bundle();
        int code = -1;
        if (!"ranchu".equals(Build.HARDWARE) && !"goldfish".equals(Build.HARDWARE)) {
            result.putString("summary", "Home appearance requires a disposable emulator");
            finish(0, result);
            return;
        }
        SharedPreferences appearance = getTargetContext().getSharedPreferences("home_appearance", 0);
        Map<String, ?> savedAppearance = appearance.getAll();
        SharedPreferences connection = getTargetContext().getSharedPreferences("connection", 0);
        Map<String, ?> savedConnection = connection.getAll();
        try {
            HomeAppearanceSettings settings = new HomeAppearanceSettings(getTargetContext());
            require(appearance.edit().clear().commit(), "clear appearance fixture");
            require(settings.style() == HomeAppearanceSettings.GLASS, "new installation defaults to glass");
            require(appearance.edit().putString("home_style", "invalid").commit(), "write corrupt fixture");
            require(settings.style() == HomeAppearanceSettings.GLASS, "wrong preference type falls back safely");
            require(appearance.edit().putInt("home_style", 99).commit(), "write unknown fixture");
            require(settings.style() == HomeAppearanceSettings.GLASS, "unknown choice falls back safely");
            require(!settings.setStyle(-1) && !settings.setStyle(3), "invalid choices are rejected");
            require(settings.setStyle(HomeAppearanceSettings.GLASS), "initialize glass");

            String port = arguments.getString("demoPort", "");
            if (!port.isEmpty()) {
                new ConfigStore(getTargetContext()).save("", "首页样式测试",
                        new ServerConfig("http://127.0.0.1:" + Integer.parseInt(port) + "/gonic",
                                "demo", "gonic-demo123"), new ConfigStore.Source("", ""));
            }
            home = (MainActivity) startActivitySync(new Intent(getTargetContext(), MainActivity.class)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK));
            waitForIdleSync();
            controller = new MediaController.Builder(getTargetContext(), new SessionToken(getTargetContext(),
                    new ComponentName(getTargetContext(), PlaybackService.class))).buildAsync().get(15, TimeUnit.SECONDS);
            if (!port.isEmpty()) {
                onMain(() -> controller.sendCustomCommand(new androidx.media3.session.SessionCommand(
                        PlaybackService.RETRY, Bundle.EMPTY), Bundle.EMPTY));
                await(() -> controller.isPlaying(), "demo playback starts");
            }
            View originalRoot = home.findViewById(R.id.home_root);
            View originalPlay = home.findViewById(R.id.play_button);
            await(home::hasWindowFocus, "initial home is in foreground");
            int horizontalPadding = originalRoot.getResources().getDimensionPixelSize(R.dimen.home_gutter);
            int verticalPadding = originalRoot.getResources().getDimensionPixelSize(R.dimen.home_vertical_gutter);
            List<String> queue = new ArrayList<>();
            long[] beforePosition = new long[1];
            int[] beforeIndex = new int[1], playlistChanges = new int[1], pauses = new int[1];
            int[] automaticTransitions = new int[1], beforeAutomaticTransitions = new int[1];
            onMain(() -> {
                for (int i = 0; i < controller.getMediaItemCount(); i++) queue.add(controller.getMediaItemAt(i).mediaId);
                controller.addListener(new Player.Listener() {
                    @Override public void onTimelineChanged(androidx.media3.common.Timeline timeline, int reason) {
                        if (reason == Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED) playlistChanges[0]++;
                    }
                    @Override public void onMediaItemTransition(androidx.media3.common.MediaItem item, int reason) {
                        if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO
                                || reason == Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT) automaticTransitions[0]++;
                    }
                    @Override public void onPlayWhenReadyChanged(boolean ready, int reason) {
                        if (!ready) pauses[0]++;
                    }
                });
            });
            if (!port.isEmpty()) require(queue.size() > 1, "continuity fixture contains a real queue");

            int[] sequence = {HomeAppearanceSettings.CLASSIC, HomeAppearanceSettings.AURORA,
                    HomeAppearanceSettings.GLASS, HomeAppearanceSettings.CLASSIC,
                    HomeAppearanceSettings.AURORA, HomeAppearanceSettings.GLASS};
            String[] names = {"classic", "aurora", "glass"};
            for (int style : sequence) {
                onMain(() -> {
                    beforePosition[0] = controller.getCurrentPosition();
                    beforeIndex[0] = controller.getCurrentMediaItemIndex();
                    beforeAutomaticTransitions[0] = automaticTransitions[0];
                });
                secondary = open(R.id.settings_button, SettingsActivity.class);
                onMain(() -> {
                    require(secondary.findViewById(R.id.settings_root).getBackground() instanceof HomeBackdropDrawable,
                            "settings remains glass");
                    secondary.findViewById(R.id.settings_tab_appearance).performClick();
                    secondary.findViewById(R.id.home_style_button).performClick();
                });
                waitForIdleSync();
                String option = getTargetContext().getResources().getStringArray(R.array.home_style_options)[style];
                clickOption(option);
                waitForIdleSync();
                require(new HomeAppearanceSettings(getTargetContext()).style() == style, "choice persists in new reader");
                onMain(() -> {
                    require(((TextView) secondary.findViewById(R.id.home_style_button)).getText().toString().contains(option),
                            "settings displays saved choice");
                    secondary.onBackPressed();
                });
                returnHome();
                onMain(() -> {
                    require(!home.isDestroyed() && home.findViewById(R.id.home_root) == originalRoot
                            && home.findViewById(R.id.play_button) == originalPlay, "home and controls are reused");
                    androidx.core.view.WindowInsetsCompat insets = androidx.core.view.ViewCompat.getRootWindowInsets(originalRoot);
                    require(insets != null, "home safe area is available");
                    androidx.core.graphics.Insets safe = insets.getInsets(androidx.core.view.WindowInsetsCompat.Type.systemBars()
                            | androidx.core.view.WindowInsetsCompat.Type.displayCutout()
                            | androidx.core.view.WindowInsetsCompat.Type.ime());
                    require(originalRoot.getPaddingLeft() == horizontalPadding + safe.left
                            && originalRoot.getPaddingTop() == verticalPadding + safe.top
                            && originalRoot.getPaddingRight() == horizontalPadding + safe.right
                            && originalRoot.getPaddingBottom() == verticalPadding + safe.bottom,
                            "home applies current safe area exactly once");
                    require(controller.getMediaItemCount() == queue.size() && playlistChanges[0] == 0,
                            "queue is never replaced while changing appearance");
                    for (int i = 0; i < queue.size(); i++) require(queue.get(i).equals(controller.getMediaItemAt(i).mediaId),
                            "queue order survives appearance change");
                    if (!port.isEmpty()) {
                        require(controller.getPlayWhenReady() && pauses[0] == 0,
                                "appearance changes never pause playback");
                        int current = controller.getCurrentMediaItemIndex();
                        boolean automatic = automaticTransitions[0] > beforeAutomaticTransitions[0];
                        require(current == beforeIndex[0] ? controller.getCurrentPosition() >= beforePosition[0] || automatic
                                : automatic && current == (beforeIndex[0] + 1) % queue.size(), "playback progress is not reset");
                    }
                    boolean glass = originalRoot.getBackground() instanceof HomeBackdropDrawable;
                    boolean aurora = originalRoot.getBackground() instanceof AuroraBackdropDrawable;
                    require(glass == (style == HomeAppearanceSettings.GLASS)
                            && aurora == (style == HomeAppearanceSettings.AURORA), "requested home background is applied");
                });
                Bundle progress = new Bundle();
                progress.putString("stream", "\nVerified home style " + style + "; playback=" + !port.isEmpty() + "\n");
                sendStatus(0, progress);
                snapshot(names[style] + ".png");
                secondary = open(R.id.queue_button, LibraryActivity.class);
                onMain(() -> {
                    require(secondary.findViewById(R.id.library_root).getBackground() instanceof HomeBackdropDrawable,
                            "queue page remains glass");
                    secondary.finish();
                });
                returnHome();
                secondary = open(R.id.library_button, LibraryActivity.class);
                onMain(() -> {
                    require(secondary.findViewById(R.id.library_root).getBackground() instanceof HomeBackdropDrawable,
                            "library remains glass");
                    secondary.finish();
                });
                returnHome();
            }
            result.putString("summary", "Home appearance: " + checks + " checks passed; playback=" + !port.isEmpty());
        } catch (Throwable failure) {
            code = 0;
            // Failure messages contain only fixed assertions, never configuration or network URLs.
            result.putString("summary", "Home appearance failed: " + failure.getClass().getSimpleName() + ": " + failure.getMessage());
        } finally {
            onMain(() -> {
                if (secondary != null) secondary.finish();
                if (controller != null) { controller.pause(); controller.release(); }
                if (home != null) home.finish();
            });
            restore(appearance, savedAppearance);
            restore(connection, savedConnection);
        }
        finish(code, result);
    }

    private void returnHome() {
        waitForIdleSync();
        await(() -> home.hasWindowFocus(), "home returns to foreground");
        secondary = null;
    }

    private Activity open(int button, Class<? extends Activity> type) throws Exception {
        ActivityMonitor monitor = addMonitor(type.getName(), null, false);
        try {
            onMain(() -> home.findViewById(button).performClick());
            Activity activity = waitForMonitorWithTimeout(monitor, 10000);
            require(activity != null, "navigation opens requested page");
            waitForIdleSync();
            await(activity::hasWindowFocus, "requested page is in foreground");
            return activity;
        } finally { removeMonitor(monitor); }
    }

    private void clickOption(String option) {
        onMain(() -> {
            boolean clicked = false;
            for (View window : android.view.inspector.WindowInspector.getGlobalWindowViews()) {
                android.widget.ListView list = choiceList(window);
                if (list == null) continue;
                for (int i = 0; i < list.getCount(); i++) {
                    if (!option.equals(String.valueOf(list.getAdapter().getItem(i)))) continue;
                    clicked = list.performItemClick(list.getChildAt(i - list.getFirstVisiblePosition()),
                            i, list.getAdapter().getItemId(i));
                    break;
                }
                if (clicked) break;
            }
            require(clicked, "appearance dialog choice is clickable");
        });
    }

    private static android.widget.ListView choiceList(View view) {
        if (view instanceof android.widget.ListView) return (android.widget.ListView) view;
        if (view instanceof android.view.ViewGroup) {
            android.view.ViewGroup group = (android.view.ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                android.widget.ListView found = choiceList(group.getChildAt(i));
                if (found != null) return found;
            }
        }
        return null;
    }

    private void onMain(Runnable action) {
        java.util.concurrent.atomic.AtomicReference<Throwable> failure = new java.util.concurrent.atomic.AtomicReference<>();
        super.runOnMainSync(() -> {
            try { action.run(); } catch (Throwable error) { failure.set(error); }
        });
        if (failure.get() != null) throw new AssertionError(failure.get().getMessage(), failure.get());
    }

    private interface Condition { boolean satisfied(); }
    private void await(Condition condition, String message) {
        long deadline = SystemClock.uptimeMillis() + 15000;
        boolean[] ready = new boolean[1];
        while (SystemClock.uptimeMillis() < deadline) {
            onMain(() -> ready[0] = condition.satisfied());
            if (ready[0]) { require(true, message); return; }
            SystemClock.sleep(100);
        }
        require(false, message);
    }

    private void snapshot(String name) throws Exception {
        Bitmap[] capture = new Bitmap[1];
        onMain(() -> {
            View root = home.findViewById(R.id.home_root);
            capture[0] = Bitmap.createBitmap(root.getWidth(), root.getHeight(), Bitmap.Config.ARGB_8888);
            root.draw(new Canvas(capture[0]));
        });
        Bitmap bitmap = capture[0];
        require(bitmap != null, "home software preview is available");
        File directory = new File(getTargetContext().getExternalFilesDir(null), "home-appearance");
        require(directory.isDirectory() || directory.mkdirs(), "screenshot directory exists");
        try (FileOutputStream output = new FileOutputStream(new File(directory, name))) {
            require(bitmap.compress(Bitmap.CompressFormat.PNG, 100, output), "home screenshot is saved");
        } finally { bitmap.recycle(); }
    }

    private static void restore(SharedPreferences preferences, Map<String, ?> values) {
        SharedPreferences.Editor edit = preferences.edit().clear();
        for (Map.Entry<String, ?> item : values.entrySet()) {
            Object value = item.getValue();
            if (value instanceof String) edit.putString(item.getKey(), (String) value);
            else if (value instanceof Integer) edit.putInt(item.getKey(), (Integer) value);
            else if (value instanceof Boolean) edit.putBoolean(item.getKey(), (Boolean) value);
            else if (value instanceof Long) edit.putLong(item.getKey(), (Long) value);
            else if (value instanceof Float) edit.putFloat(item.getKey(), (Float) value);
        }
        edit.commit();
    }

    private void require(boolean condition, String description) {
        if (!condition) throw new AssertionError(description);
        checks++;
    }
}
