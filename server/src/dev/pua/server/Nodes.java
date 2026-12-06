package dev.pua.server;

import android.app.UiAutomation;
import android.graphics.Rect;
import android.os.Bundle;
import android.os.SystemClock;
import android.util.SparseArray;
import android.view.InputDevice;
import android.view.InputEvent;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.lang.reflect.Method;
import java.util.List;

/** Small helpers for reading accessibility nodes. */
final class Nodes {

    private Nodes() {
    }

    static String role(AccessibilityNodeInfo n) {
        CharSequence cls = n.getClassName();
        if (cls == null) return "View";
        String s = cls.toString();
        int dot = s.lastIndexOf('.');
        return dot >= 0 ? s.substring(dot + 1) : s;
    }

    static boolean nonEmpty(CharSequence s) {
        return s != null && s.toString().trim().length() > 0;
    }

    static String str(CharSequence s) {
        return s == null ? "" : s.toString();
    }

    /** The role Chrome gives an element of a web page, or null outside web pages. */
    static String webRole(AccessibilityNodeInfo n) {
        Bundle extras = n.getExtras();
        if (extras == null) return null;
        CharSequence role = extras.getCharSequence("AccessibilityNodeInfo.chromeRole");
        return role == null || role.length() == 0 ? null : role.toString();
    }
}
