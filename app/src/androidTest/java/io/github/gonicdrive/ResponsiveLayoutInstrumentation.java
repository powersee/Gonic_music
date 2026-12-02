package io.github.gonicdrive;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Intent;
import android.content.res.Configuration;
import android.graphics.Rect;
import android.os.Bundle;
import android.view.ContextThemeWrapper;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.ScrollView;
import android.widget.TextView;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;

/** Runs Android's native layout measurement without repeatedly resizing the emulator display. */
public final class ResponsiveLayoutInstrumentation extends Instrumentation {
    @Override public void onCreate(Bundle arguments) {
        super.onCreate(arguments);
        start();
    }

    @Override public void onStart() {
        Bundle result = new Bundle();
        int code = Activity.RESULT_OK;
        try {
            Intent intent = new Intent(getTargetContext(), MainActivity.class)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
            Activity activity = startActivitySync(intent);
            waitForIdleSync();
            final Throwable[] failure = new Throwable[1];
            runOnMainSync(() -> {
                try {
                    checkWindow(activity);
                    checkProfile(activity, 640, 320, 160, 1f, true);
                    checkProfile(activity, 800, 360, 160, 1f, false);
                    checkProfile(activity, 2400, 1080, 480, 1f, false);
                    checkProfile(activity, 1024, 600, 160, 1f, false);
                    checkProfile(activity, 1920, 1080, 160, 1f, false);
                    checkProfile(activity, 800, 360, 160, 1.3f, true);
                    checkProfile(activity, 800, 360, 160, 2f, true);
                } catch (Exception | AssertionError error) { failure[0] = error; }
            });
            if (failure[0] != null) throw new AssertionError(failure[0].getMessage(), failure[0]);
            result.putString("stream", "\nPASS: live window safe area and 7 native layout profiles\n");
        } catch (Exception | AssertionError error) {
            code = Activity.RESULT_CANCELED;
            result.putString("stream", "\nFAIL: " + error.getClass().getSimpleName() + ": "
                    + error.getMessage() + "\n");
        }
        finish(code, result);
    }

    private void checkWindow(Activity activity) {
        ScrollView root = activity.findViewById(R.id.home_root);
        WindowInsetsCompat insets = ViewCompat.getRootWindowInsets(root);
        require(insets != null, "window insets unavailable");
        Insets safe = insets.getInsets(WindowInsetsCompat.Type.systemBars()
                | WindowInsetsCompat.Type.displayCutout() | WindowInsetsCompat.Type.ime());
        require(root.getPaddingLeft() >= safe.left && root.getPaddingTop() >= safe.top
                && root.getPaddingRight() >= safe.right && root.getPaddingBottom() >= safe.bottom,
                "window safe area not applied");
        // Very short windows may scroll, but every complete touch target must remain reachable.
        checkRoot(root, true);
    }

    private void checkProfile(Activity activity, int width, int height, int densityDpi,
            float fontScale, boolean allowScroll) {
        Configuration config = new Configuration(activity.getResources().getConfiguration());
        config.densityDpi = densityDpi;
        config.fontScale = fontScale;
        config.screenWidthDp = width * 160 / densityDpi;
        config.screenHeightDp = height * 160 / densityDpi;
        config.smallestScreenWidthDp = Math.min(config.screenWidthDp, config.screenHeightDp);
        config.orientation = Configuration.ORIENTATION_LANDSCAPE;
        ContextThemeWrapper context = new ContextThemeWrapper(
                activity.createConfigurationContext(config), R.style.Theme_GonicDrive_Home);
        ScrollView root = (ScrollView) LayoutInflater.from(context).inflate(R.layout.activity_main, null);
        ((TransportButton) root.findViewById(R.id.previous_button)).configure(TransportButton.PREVIOUS);
        ((TransportButton) root.findViewById(R.id.play_button)).configure(TransportButton.PLAY);
        ((TransportButton) root.findViewById(R.id.next_button)).configure(TransportButton.NEXT);
        ((TransportButton) root.findViewById(R.id.play_button)).setPlaybackState(true, true);
        // Reserve a navigation bar and a side cutout in addition to the layout's own gutters.
        int nav = Math.round(24 * densityDpi / 160f);
        int cutout = Math.round(24 * densityDpi / 160f);
        root.setPadding(root.getPaddingLeft() + cutout, root.getPaddingTop(),
                root.getPaddingRight(), root.getPaddingBottom() + nav);
        root.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY));
        root.layout(0, 0, width, height);
        try { checkRoot(root, allowScroll); }
        catch (AssertionError error) {
            throw new AssertionError(width + "x" + height + " density=" + densityDpi
                    + " font=" + fontScale + ": " + error.getMessage());
        }
    }

    private void checkRoot(ScrollView root, boolean allowScroll) {
        Rect viewport = new Rect(root.getPaddingLeft(), root.getPaddingTop(),
                root.getWidth() - root.getPaddingRight(), root.getHeight() - root.getPaddingBottom());
        int minimum = Math.round(48 * root.getResources().getDisplayMetrics().density);
        for (int id : new int[]{R.id.library_button, R.id.queue_button, R.id.settings_button,
                R.id.previous_button, R.id.play_button, R.id.next_button}) {
            View button = root.findViewById(id);
            require(button.getWidth() >= minimum && button.getHeight() >= minimum,
                    "transport touch target smaller than 48dp");
            Rect bounds = relativeBounds(root, button);
            if (allowScroll && !viewport.contains(bounds)) {
                root.scrollBy(0, bounds.bottom - viewport.bottom);
                bounds = relativeBounds(root, button);
            }
            require(viewport.contains(bounds), "transport clipped: " + bounds + " viewport=" + viewport);
        }
        for (int id : new int[]{R.id.elapsed_time, R.id.duration_time}) {
            TextView time = root.findViewById(id);
            require(time.getLayout() != null && time.getHeight() >= time.getLayout().getHeight()
                    + time.getCompoundPaddingTop() + time.getCompoundPaddingBottom(), "time text clipped");
        }
        View footer = root.findViewById(R.id.home_footer);
        Rect bounds = relativeBounds(root, footer);
        root.scrollBy(0, Math.max(0, bounds.bottom - viewport.bottom));
        require(viewport.contains(relativeBounds(root, footer)), "footer must remain reachable by scrolling");
        root.scrollTo(0, 0);
    }

    private static Rect relativeBounds(ScrollView root, View view) {
        Rect bounds = new Rect();
        view.getDrawingRect(bounds);
        root.offsetDescendantRectToMyCoords(view, bounds);
        bounds.offset(-root.getScrollX(), -root.getScrollY());
        return bounds;
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
