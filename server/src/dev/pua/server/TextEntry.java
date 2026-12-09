package dev.pua.server;

import static dev.pua.server.Nodes.nonEmpty;
import static dev.pua.server.Nodes.role;
import static dev.pua.server.Nodes.str;
import static dev.pua.server.Nodes.webRole;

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

/** Puts text into fields: by paste, by keys, or by setting it directly, whichever the app keeps. */
final class TextEntry {

    private final Automation a;

    TextEntry(Automation a) {
        this.a = a;
    }

    /** Replaces the text of an editable node. */
    String setText(int ref, String text, String method) throws Exception {
        return enterText(ref, text, false, method);
    }

    /** Appends text at the end of an editable node, keeping what is already there. */
    String type(int ref, String text, String method) throws Exception {
        return enterText(ref, text, true, method);
    }

    /**
     * Enters text into a field. Methods:
     * set: ACTION_SET_TEXT without focusing. focus_set: focus first, then ACTION_SET_TEXT.
     * keys: focus, then key events from the virtual keyboard map (ASCII only).
     * paste: focus, then paste through the clipboard, restoring the owner's clip afterwards.
     * auto (default): focus, paste over the selection, check the field; fall back to keys, then to set.
     * Some apps (Google Keep's list items) do not save text set with ACTION_SET_TEXT, so set is the last resort.
     */
    /** Returns how the text went in: "paste", "keys" or "set". */
    private String enterText(int ref, String text, boolean append, String method) throws Exception {
        AccessibilityNodeInfo named = a.node(ref);
        if (!named.isEditable() && named.getRangeInfo() != null) return setSlider(named, text, a.displayOf(ref));
        if (!named.isEditable() && "slider".equals(webRole(named))) return setWebSlider(named, text);
        AccessibilityNodeInfo n = editable(named);
        if (Policy.isBlocked(str(n.getPackageName()))) {
            throw new RpcError("blocked_app", n.getPackageName() + " is blocked for agents");
        }
        if (n.isPassword()) {
            throw new RpcError("needs_owner", "this is a password field. Ask the owner to type it");
        }
        int display = a.displayOf(ref);
        // A field of a web page only takes input after a real touch: the focus action alone does not give it the keyboard's attention.
        if (webRole(n) != null && !n.isFocused() && !"set".equals(method)) a.touch(n, display);
        String current = n.isShowingHintText() || n.getText() == null ? "" : n.getText().toString();
        if (inNumberPicker(n) && !"set".equals(method)) {
            return enterPicker(n, current, text, display);
        }
        switch (method) {
            case "auto":
                return enterAuto(n, current, text, append, display);
            case "set":
                setTextOn(n, append ? current + text : text);
                break;
            case "focus_set":
                focus(n);
                setTextOn(n, append ? current + text : text);
                break;
            case "keys":
                focus(n);
                if (!append && !current.isEmpty()) setTextOn(n, "");
                else moveCursorToEnd(n, current.length());
                keysGoTo(n, display);
                a.input.typeKeys(text, display);
                break;
            case "paste":
                focus(n);
                if (!append && !current.isEmpty()) setTextOn(n, "");
                else moveCursorToEnd(n, current.length());
                keysGoTo(n, display);
                Clipboards.paste(a.input, n, text, display);
                break;
            default:
                throw new RpcError("bad_method", "unknown text method " + method);
        }
        return "focus_set".equals(method) ? "set" : method;
    }

    private String enterAuto(AccessibilityNodeInfo n, String current, String text, boolean append, int display) throws Exception {
        // What an editor keeps at the end of its text for itself (a line break in Google Docs) is not something
        // the new text comes after.
        String expected = append ? plain(current) + text : text;
        String whole = append ? current + text : text;
        focus(n);
        if (append) moveCursorToEnd(n, current.length());
        else selectAll(n, current, display);
        try {
            keysGoTo(n, display);
            Clipboards.paste(a.input, n, text, display);
            if (hasText(n, expected)) return "paste";
            // The paste action was accepted and nothing came of it: press the paste key instead.
            n.refresh();
            String after = n.isShowingHintText() || n.getText() == null ? "" : n.getText().toString();
            if (after.equals(current)) {
                keysGoTo(n, display);
                Clipboards.paste(a.input, n, text, display, true);
                if (hasText(n, expected)) return "paste";
            }
        } catch (Throwable t) {
            System.out.println("paste failed: " + t);
        }
        // Paste did not land. Select whatever is in the field and type the whole expected text over it.
        n.refresh();
        String now = n.isShowingHintText() || n.getText() == null ? "" : n.getText().toString();
        boolean typable = android.view.KeyCharacterMap.load(android.view.KeyCharacterMap.VIRTUAL_KEYBOARD).getEvents(whole.toCharArray()) != null;
        if (typable && !whole.isEmpty()) {
            select(n, 0, now.length());
            try {
                keysGoTo(n, display);
                a.input.typeKeys(whole, display);
                if (hasText(n, expected)) return "keys";
            } catch (Throwable t) {
                System.out.println("keys failed: " + t);
            }
        }
        setTextOn(n, whole);
        return "set";
    }

    /**
     * Sets a slider (volume, brightness) to a value given as a number on its own scale or as a percent. The
     * accessibility action is tried first. Sliders that do not take it get a touch at the matching point.
     */
    private String setSlider(AccessibilityNodeInfo n, String text, int display) throws Exception {
        if (Policy.isBlocked(str(n.getPackageName()))) {
            throw new RpcError("blocked_app", n.getPackageName() + " is blocked for agents");
        }
        AccessibilityNodeInfo.RangeInfo range = n.getRangeInfo();
        float min = range.getMin();
        float max = range.getMax();
        String t = text.trim();
        float value;
        try {
            if (t.endsWith("%")) value = min + (max - min) * Float.parseFloat(t.substring(0, t.length() - 1).trim()) / 100f;
            else value = Float.parseFloat(t);
        } catch (NumberFormatException e) {
            throw new RpcError("not_a_number", "this is a slider from " + trim(min) + " to " + trim(max) + ". Give a number in that range, or a percent such as 50%");
        }
        value = Math.max(min, Math.min(max, value));
        if (range.getType() == AccessibilityNodeInfo.RangeInfo.RANGE_TYPE_INT) value = Math.round(value);
        float step = Math.max((max - min) / 50f, 0.5f);
        if (n.getActionList().contains(AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_PROGRESS)) {
            Bundle b = new Bundle();
            b.putFloat(AccessibilityNodeInfo.ACTION_ARGUMENT_PROGRESS_VALUE, value);
            n.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_PROGRESS.getId(), b);
            if (sliderAt(n, value, step)) return "progress";
        }
        Rect r = new Rect();
        n.getBoundsInScreen(r);
        if (r.isEmpty() || Displays.keyguardLocked() || max <= min) {
            throw new RpcError("action_failed", "the slider did not take the value");
        }
        float share = (value - min) / (max - min);
        // The track is a little shorter than the element: the thumb needs room at both ends.
        int pad = Math.min(r.width(), r.height()) / 2;
        int x = r.centerX();
        int y = r.centerY();
        if (r.width() >= r.height()) x = r.left + pad + Math.round((r.width() - 2 * pad) * share);
        else y = r.bottom - pad - Math.round((r.height() - 2 * pad) * share);
        a.guard.checkPoint(display, x, y);
        a.input.tap(x, y, display);
        if (sliderAt(n, value, Math.max(step, (max - min) / 10f))) return "touch";
        throw new RpcError("action_failed", "the slider did not take the value. It now reads " + trim(current(n)));
    }

    /**
     * Sets a slider of a web page. A browser without a screen reader running does not say what range such a slider
     * has or where it stands, and mostly refuses the action that sets it. Then the answer says where its track is,
     * so that the agent can tap the right point without a screenshot.
     */
    private String setWebSlider(AccessibilityNodeInfo n, String text) throws Exception {
        if (Policy.isBlocked(str(n.getPackageName()))) {
            throw new RpcError("blocked_app", n.getPackageName() + " is blocked for agents");
        }
        try {
            Bundle b = new Bundle();
            b.putFloat(AccessibilityNodeInfo.ACTION_ARGUMENT_PROGRESS_VALUE, Float.parseFloat(text.trim()));
            if (n.getActionList().contains(AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_PROGRESS)
                    && n.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_PROGRESS.getId(), b)) {
                return "progress";
            }
        } catch (NumberFormatException e) {
            // Falls through to the same answer: where to tap.
        }
        Rect r = new Rect();
        n.getBoundsInScreen(r);
        int pad = Math.min(r.width(), r.height()) / 2;
        String track = r.width() >= r.height()
                ? "from x=" + (r.left + pad) + " (lowest) to x=" + (r.right - pad) + " (highest) at y=" + r.centerY()
                : "from y=" + (r.bottom - pad) + " (lowest) to y=" + (r.top + pad) + " (highest) at x=" + r.centerX();
        throw new RpcError("slider_needs_tap", "this slider of a web page does not report its range or its value, and cannot be set by value. "
                + "Tap the point for the value you want with gesture: its track runs " + track + ". Then read the page for the result");
    }

    private static boolean sliderAt(AccessibilityNodeInfo n, float value, float tolerance) {
        long start = SystemClock.uptimeMillis();
        while (SystemClock.uptimeMillis() - start < 500) {
            if (Math.abs(current(n) - value) <= tolerance) return true;
            SystemClock.sleep(50);
        }
        return false;
    }

    private static float current(AccessibilityNodeInfo n) {
        n.refresh();
        AccessibilityNodeInfo.RangeInfo range = n.getRangeInfo();
        return range == null ? Float.NaN : range.getCurrent();
    }

    private static String trim(float f) {
        return f == Math.rint(f) ? String.valueOf((long) f) : String.valueOf(f);
    }

    /** A number picker's field: a child of a NumberPicker, or the edit field the picker swaps in while editing. */
    private static boolean inNumberPicker(AccessibilityNodeInfo n) {
        String id = n.getViewIdResourceName();
        if (id != null && id.endsWith("numberpicker_input")) return true;
        AccessibilityNodeInfo parent = n.getParent();
        return parent != null && parent.getClassName() != null && parent.getClassName().toString().endsWith("NumberPicker");
    }

    /**
     * Enters a number into a number picker's field. Such a field reads as "03, Minute": the value plus a label,
     * and it accepts neither set text nor paste. Clicking it switches the picker to edit mode, which can replace
     * the node, and digits typed as keys then go in. The result is checked on whichever field carries the label.
     */
    private String enterPicker(AccessibilityNodeInfo n, String current, String text, int display) throws Exception {
        String digits = text.trim();
        if (!digits.matches("\\d{1,4}")) {
            throw new RpcError("not_a_number", "this is a number picker. Give the number only, for example 07");
        }
        int comma = current.indexOf(',');
        String label = comma >= 0 ? current.substring(comma) : "";
        n.performAction(AccessibilityNodeInfo.ACTION_CLICK);
        SystemClock.sleep(250);
        AccessibilityNodeInfo field = pickerField(display, label);
        if (field == null) field = n;
        if (!field.isFocused()) {
            field.performAction(AccessibilityNodeInfo.ACTION_CLICK);
            SystemClock.sleep(150);
        }
        field.refresh();
        String now = field.getText() == null ? "" : field.getText().toString();
        int valueEnd = now.indexOf(',') >= 0 ? now.indexOf(',') : now.length();
        select(field, 0, valueEnd);
        keysGoTo(n, display);
        a.input.typeKeys(digits, display);
        int wanted = Integer.parseInt(digits);
        long start = SystemClock.uptimeMillis();
        while (SystemClock.uptimeMillis() - start < 800) {
            a.clearCache();
            AccessibilityNodeInfo f = pickerField(display, label);
            if (f != null && f.getText() != null) {
                String t = f.getText().toString();
                int end = t.indexOf(',') >= 0 ? t.indexOf(',') : t.length();
                String value = t.substring(0, end).trim();
                if (value.matches("\\d+") && Integer.parseInt(value) == wanted) return "keys";
            }
            SystemClock.sleep(60);
        }
        throw new RpcError("action_failed", "the number picker did not take " + digits + ". Tap its up and down buttons, or scroll it");
    }

    /** Finds the editable picker field on a display whose text ends with the label, such as ", Minute". */
    private AccessibilityNodeInfo pickerField(int display, String label) {
        SparseArray<List<AccessibilityWindowInfo>> all = a.ua.getWindowsOnAllDisplays();
        List<AccessibilityWindowInfo> windows = all.get(display < 0 ? 0 : display);
        if (windows == null) return null;
        for (AccessibilityWindowInfo w : windows) {
            AccessibilityNodeInfo root = w.getRoot();
            AccessibilityNodeInfo f = root == null ? null : findPickerField(root, label, 0);
            if (f != null) return f;
        }
        return null;
    }

    private static AccessibilityNodeInfo findPickerField(AccessibilityNodeInfo n, String label, int depth) {
        if (depth > 40) return null;
        if (n.isEditable() && n.isVisibleToUser() && inNumberPicker(n)) {
            String t = n.getText() == null ? "" : n.getText().toString();
            if (label.isEmpty() ? n.isFocused() : t.endsWith(label)) return n;
        }
        for (int i = 0; i < n.getChildCount(); i++) {
            AccessibilityNodeInfo c = n.getChild(i);
            if (c == null) continue;
            AccessibilityNodeInfo f = findPickerField(c, label, depth + 1);
            if (f != null) return f;
        }
        return null;
    }

    /**
     * A field's text without what an editor adds for itself: control characters (Google Docs starts a document
     * with one) and a line break at the end. Without this, text that did arrive reads as "not accepted".
     */
    static String plain(String s) {
        StringBuilder b = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c >= 0x20 || c == '\n' || c == '\t') b.append(c);
        }
        int end = b.length();
        while (end > 0 && b.charAt(end - 1) == '\n') end--;
        return b.substring(0, end);
    }

    /** Whether a field holds the expected text. Editors that lay text out themselves may change its spaces. */
    static boolean same(String expected, String actual) {
        String e = plain(expected);
        String g = plain(actual);
        return e.equals(g) || (!e.trim().isEmpty() && e.replaceAll("\\s+", "").equals(g.replaceAll("\\s+", "")));
    }

    private static boolean hasText(AccessibilityNodeInfo n, String expected) {
        long start = SystemClock.uptimeMillis();
        while (SystemClock.uptimeMillis() - start < 400) {
            if (n.refresh() && n.getText() != null && !n.isShowingHintText() && same(expected, n.getText().toString())) return true;
            if (plain(expected).isEmpty() && (n.getText() == null || n.isShowingHintText())) return true;
            SystemClock.sleep(40);
        }
        return false;
    }

    private static void select(AccessibilityNodeInfo n, int start, int end) {
        Bundle b = new Bundle();
        b.putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, start);
        b.putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, end);
        n.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, b);
    }

    /**
     * Selects a field's whole text, for writing over it. Editors that draw their own text (Google Docs) have no
     * selection action; they do take Ctrl+A from a keyboard.
     */
    private void selectAll(AccessibilityNodeInfo n, String current, int display) {
        if (n.getActionList().contains(AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_SELECTION)) {
            select(n, 0, current.length());
            return;
        }
        if (plain(current).isEmpty() || Displays.keyguardLocked()) return;
        try {
            a.input.ctrlKey(android.view.KeyEvent.KEYCODE_A, display);
            SystemClock.sleep(120);
        } catch (Throwable t) {
            System.out.println("select all failed: " + t);
        }
    }

    private static void setTextOn(AccessibilityNodeInfo n, String text) throws RpcError {
        Bundle b = new Bundle();
        b.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text);
        if (!n.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, b)) {
            throw new RpcError("action_failed", "the field did not accept the text");
        }
        moveCursorToEnd(n, text.length());
    }

    /**
     * Keys and a pasted clip go to whatever has the keyboard. When the field asked for did not take it, a password
     * field that has it must not get the text.
     */
    private void keysGoTo(AccessibilityNodeInfo n, int display) throws Exception {
        if (n.refresh() && n.isFocused()) return;
        if (a.passwordFocused(display)) {
            throw new RpcError("needs_owner", "a password field has the keyboard, and the field asked for did not take it. Ask the owner to type there");
        }
    }

    /** Gives a field input focus, the way a tap would, and waits until it has it. */
    static void focus(AccessibilityNodeInfo n) {
        if (n.isFocused()) return;
        n.performAction(AccessibilityNodeInfo.ACTION_FOCUS);
        if (waitFocused(n, 400)) return;
        n.performAction(AccessibilityNodeInfo.ACTION_CLICK);
        waitFocused(n, 1000);
    }

    private static boolean waitFocused(AccessibilityNodeInfo n, long timeoutMs) {
        long start = SystemClock.uptimeMillis();
        while (SystemClock.uptimeMillis() - start < timeoutMs) {
            if (n.refresh() && n.isFocused()) return true;
            SystemClock.sleep(30);
        }
        return false;
    }

    private static AccessibilityNodeInfo editable(AccessibilityNodeInfo n) throws RpcError {
        if (n.isEditable()) return n;
        AccessibilityNodeInfo e = firstEditable(n);
        if (e == null) throw new RpcError("not_editable", "this element does not take text");
        return e;
    }

    private static AccessibilityNodeInfo firstEditable(AccessibilityNodeInfo n) {
        if (n.isEditable() && n.isVisibleToUser()) return n;
        for (int i = 0; i < n.getChildCount(); i++) {
            AccessibilityNodeInfo c = n.getChild(i);
            if (c == null) continue;
            AccessibilityNodeInfo e = firstEditable(c);
            if (e != null) return e;
        }
        return null;
    }

    private static void moveCursorToEnd(AccessibilityNodeInfo n, int length) {
        Bundle b = new Bundle();
        b.putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, length);
        b.putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, length);
        n.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, b);
    }
}
