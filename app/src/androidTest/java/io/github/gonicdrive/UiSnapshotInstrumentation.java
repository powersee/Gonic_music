package io.github.gonicdrive;

import android.app.Instrumentation;
import android.app.UiAutomation;
import android.os.Bundle;
import android.util.Xml;
import android.view.accessibility.AccessibilityNodeInfo;
import java.io.File;
import java.io.FileOutputStream;
import org.xmlpull.v1.XmlSerializer;

/** A separate test process snapshots the current window without waiting for a silent playback clock. */
public final class UiSnapshotInstrumentation extends Instrumentation {
    @Override public void onCreate(Bundle arguments) {
        super.onCreate(arguments);
        start();
    }

    @Override public void onStart() {
        Bundle result = new Bundle();
        int code = -1;
        try {
            UiAutomation automation = getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES);
            android.accessibilityservice.AccessibilityServiceInfo info = automation.getServiceInfo();
            info.flags |= android.accessibilityservice.AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS
                    | android.accessibilityservice.AccessibilityServiceInfo.FLAG_INCLUDE_NOT_IMPORTANT_VIEWS;
            automation.setServiceInfo(info);
            AccessibilityNodeInfo root = null;
            for (int attempt = 0; attempt < 30 && root == null; attempt++) {
                root = automation.getRootInActiveWindow();
                if (root == null) android.os.SystemClock.sleep(100);
            }
            if (root == null) throw new IllegalStateException("No active window");
            File output = new File(getContext().getExternalFilesDir(null), "window.xml");
            try (FileOutputStream stream = new FileOutputStream(output)) {
                XmlSerializer xml = Xml.newSerializer();
                xml.setOutput(stream, "UTF-8");
                xml.startDocument("UTF-8", true);
                xml.startTag(null, "hierarchy");
                xml.attribute(null, "rotation", "0");
                writeNode(xml, root, 0);
                xml.endTag(null, "hierarchy");
                xml.endDocument();
            } finally {
                root.recycle();
            }
            result.putString("stream", "\nPASS: window snapshot\n");
        } catch (Exception error) {
            code = 0;
            result.putString("stream", "\nFAIL: " + error.getClass().getSimpleName() + "\n");
        }
        finish(code, result);
    }

    private void writeNode(XmlSerializer xml, AccessibilityNodeInfo node, int index) throws Exception {
        if (!node.isVisibleToUser()) return;
        xml.startTag(null, "node");
        xml.attribute(null, "index", String.valueOf(index));
        // Password values never enter test artifacts, including when an IME exposes unmasked text.
        xml.attribute(null, "text", node.isPassword() ? masked(node.getText()) : value(node.getText()));
        xml.attribute(null, "resource-id", value(node.getViewIdResourceName()));
        xml.attribute(null, "class", value(node.getClassName()));
        xml.attribute(null, "package", value(node.getPackageName()));
        xml.attribute(null, "content-desc", node.isPassword() ? "" : value(node.getContentDescription()));
        xml.attribute(null, "checkable", String.valueOf(node.isCheckable()));
        xml.attribute(null, "checked", String.valueOf(node.isChecked()));
        xml.attribute(null, "clickable", String.valueOf(node.isClickable()));
        xml.attribute(null, "enabled", String.valueOf(node.isEnabled()));
        xml.attribute(null, "focusable", String.valueOf(node.isFocusable()));
        xml.attribute(null, "focused", String.valueOf(node.isFocused()));
        xml.attribute(null, "scrollable", String.valueOf(node.isScrollable()));
        xml.attribute(null, "long-clickable", String.valueOf(node.isLongClickable()));
        xml.attribute(null, "password", String.valueOf(node.isPassword()));
        xml.attribute(null, "selected", String.valueOf(node.isSelected()));
        android.graphics.Rect bounds = new android.graphics.Rect();
        node.getBoundsInScreen(bounds);
        xml.attribute(null, "bounds", bounds.toShortString());
        for (int i = 0; i < node.getChildCount(); i++) {
            AccessibilityNodeInfo child = node.getChild(i);
            if (child == null) continue;
            try { writeNode(xml, child, i); }
            finally { child.recycle(); }
        }
        xml.endTag(null, "node");
    }

    private static String masked(CharSequence value) {
        StringBuilder result = new StringBuilder();
        if (value != null) for (int i = 0; i < value.length(); i++) result.append('\u2022');
        return result.toString();
    }

    private static String value(CharSequence value) { return value == null ? "" : value.toString(); }
}
