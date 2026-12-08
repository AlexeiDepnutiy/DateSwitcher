package com.example.dateswitcher.check;

import android.accessibilityservice.AccessibilityServiceInfo;
import android.app.Activity;
import android.app.Instrumentation;
import android.app.UiAutomation;
import android.graphics.Rect;
import android.os.Bundle;
import android.util.Base64;
import android.util.Xml;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import org.xmlpull.v1.XmlSerializer;

/** Reads the app's visible controls without interrupting its AccessibilityService. */
public final class UiProbe extends Instrumentation {
    private static final String APP = "com.example.dateswitcher";

    @Override
    public void onCreate(Bundle arguments) {
        super.onCreate(arguments);
        start();
    }

    @Override
    public void onStart() {
        Bundle result = new Bundle();
        try {
            UiAutomation automation = getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES);
            AccessibilityServiceInfo info = automation.getServiceInfo();
            info.flags |= AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS;
            automation.setServiceInfo(info);

            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            XmlSerializer output = Xml.newSerializer();
            output.setOutput(bytes, "UTF-8");
            output.startDocument("UTF-8", true);
            output.startTag(null, "hierarchy");
            for (AccessibilityWindowInfo window : automation.getWindows()) {
                AccessibilityNodeInfo root = window.getRoot();
                if (root != null && APP.equals(text(root.getPackageName()))) {
                    boolean overlay = window.getType() == AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY;
                    appendNode(output, root, overlay);
                }
            }
            output.endTag(null, "hierarchy");
            output.endDocument();
            result.putString("snapshot", Base64.encodeToString(bytes.toByteArray(), Base64.NO_WRAP));
            finish(Activity.RESULT_OK, result);
        } catch (IOException | RuntimeException error) {
            result.putString("probeError", error.toString());
            finish(Activity.RESULT_CANCELED, result);
        }
    }

    private static void appendNode(XmlSerializer output, AccessibilityNodeInfo node, boolean overlay)
            throws IOException {
        Rect bounds = new Rect();
        node.getBoundsInScreen(bounds);
        if (node.isVisibleToUser() && !bounds.isEmpty()) {
            output.startTag(null, "node");
            output.attribute(null, "text", text(node.getText()));
            output.attribute(null, "content-desc", text(node.getContentDescription()));
            output.attribute(null, "class", text(node.getClassName()));
            output.attribute(null, "package", text(node.getPackageName()));
            output.attribute(null, "enabled", Boolean.toString(node.isEnabled()));
            output.attribute(null, "overlay", Boolean.toString(overlay));
            output.attribute(null, "bounds", bounds.toShortString());
            output.endTag(null, "node");
        }
        for (int index = 0; index < node.getChildCount(); index++) {
            AccessibilityNodeInfo child = node.getChild(index);
            if (child != null) {
                appendNode(output, child, overlay);
            }
        }
    }

    private static String text(CharSequence source) {
        return source == null ? "" : source.toString();
    }
}
