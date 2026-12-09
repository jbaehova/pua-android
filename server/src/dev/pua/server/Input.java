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

/** Raw input: touches, gestures and keys injected into a display. */
final class Input {

    private final UiAutomation ua;

    Input(UiAutomation ua) {
        this.ua = ua;
    }

    /** A touch that follows a tap on a web page waits until this long after it. */
    private static final long WEB_TAP_GAP_MS = 400;
    private volatile long webTapAt;
    private volatile int webTapDisplay = -1;

    /** Says that the touch that has just gone to this display was a tap on a web page. */
    void tappedWeb(int display) {
        webTapAt = SystemClock.uptimeMillis();
        webTapDisplay = display;
    }

    /**
     * A page that zooms on a double tap holds each tap back for the double-tap time (300 ms), and the tap is lost
     * when another touch lands in that time: near it the two become a zoom, anywhere else the first is dropped.
     * So a touch that follows a tap on a web page waits that time out.
     */
    private void clearOfWebTap(int display) {
        if (display != webTapDisplay) return;
        long wait = webTapAt + WEB_TAP_GAP_MS - SystemClock.uptimeMillis();
        if (wait > 0) SystemClock.sleep(wait);
        webTapDisplay = -1;
    }

    void tap(int x, int y, int display) throws Exception {
        press(x, y, display, 40);
    }

    void press(int x, int y, int display, long holdMs) throws Exception {
        clearOfWebTap(display);
        long down = SystemClock.uptimeMillis();
        inject(motion(down, down, MotionEvent.ACTION_DOWN, x, y, display));
        if (holdMs > 60) SystemClock.sleep(holdMs);
        inject(motion(down, down + holdMs, MotionEvent.ACTION_UP, x, y, display));
    }

    void swipe(int x1, int y1, int x2, int y2, long durationMs, int display) throws Exception {
        clearOfWebTap(display);
        long down = SystemClock.uptimeMillis();
        inject(motion(down, down, MotionEvent.ACTION_DOWN, x1, y1, display));
        int steps = (int) Math.max(5, durationMs / 16);
        for (int i = 1; i <= steps; i++) {
            float t = (float) i / steps;
            long at = down + (long) (durationMs * t);
            long now = SystemClock.uptimeMillis();
            if (at > now) SystemClock.sleep(at - now);
            inject(motion(down, at, MotionEvent.ACTION_MOVE, x1 + (x2 - x1) * t, y1 + (y2 - y1) * t, display));
        }
        inject(motion(down, down + durationMs, MotionEvent.ACTION_UP, x2, y2, display));
    }

    /** Press, hold until the app picks the thing up, move, and let go: for reordering rows and moving sliders. */
    void drag(int x1, int y1, int x2, int y2, int display) throws Exception {
        clearOfWebTap(display);
        long down = SystemClock.uptimeMillis();
        inject(motion(down, down, MotionEvent.ACTION_DOWN, x1, y1, display));
        SystemClock.sleep(650);
        long moveMs = 700;
        long begin = SystemClock.uptimeMillis();
        int steps = (int) (moveMs / 16);
        for (int i = 1; i <= steps; i++) {
            float t = (float) i / steps;
            long at = begin + (long) (moveMs * t);
            long now = SystemClock.uptimeMillis();
            if (at > now) SystemClock.sleep(at - now);
            inject(motion(down, at, MotionEvent.ACTION_MOVE, x1 + (x2 - x1) * t, y1 + (y2 - y1) * t, display));
        }
        // Rest on the target before letting go, or lists drop the row one place short.
        SystemClock.sleep(250);
        inject(motion(down, SystemClock.uptimeMillis(), MotionEvent.ACTION_UP, x2, y2, display));
    }

    void doubleTap(int x, int y, int display) throws Exception {
        tap(x, y, display);
        SystemClock.sleep(70);
        tap(x, y, display);
    }

    /**
     * Two-finger pinch centred on x,y. The fingers start fromDist apart and end toDist apart, along a diagonal:
     * toDist larger than fromDist zooms in.
     */
    void pinch(int x, int y, int fromDist, int toDist, long durationMs, int display) throws Exception {
        clearOfWebTap(display);
        long down = SystemClock.uptimeMillis();
        MotionEvent.PointerProperties[] props = new MotionEvent.PointerProperties[2];
        MotionEvent.PointerCoords[] coords = new MotionEvent.PointerCoords[2];
        for (int i = 0; i < 2; i++) {
            props[i] = new MotionEvent.PointerProperties();
            props[i].id = i;
            props[i].toolType = MotionEvent.TOOL_TYPE_FINGER;
            coords[i] = new MotionEvent.PointerCoords();
            coords[i].pressure = 1f;
            coords[i].size = 1f;
        }
        placeFingers(coords, x, y, fromDist);
        inject(multi(down, down, MotionEvent.ACTION_DOWN, 1, props, coords, display));
        inject(multi(down, down, MotionEvent.ACTION_POINTER_DOWN | (1 << MotionEvent.ACTION_POINTER_INDEX_SHIFT), 2, props, coords, display));
        int steps = (int) Math.max(8, durationMs / 16);
        for (int i = 1; i <= steps; i++) {
            float t = (float) i / steps;
            long at = down + (long) (durationMs * t);
            long now = SystemClock.uptimeMillis();
            if (at > now) SystemClock.sleep(at - now);
            placeFingers(coords, x, y, Math.round(fromDist + (toDist - fromDist) * t));
            inject(multi(down, at, MotionEvent.ACTION_MOVE, 2, props, coords, display));
        }
        long end = down + durationMs;
        inject(multi(down, end, MotionEvent.ACTION_POINTER_UP | (1 << MotionEvent.ACTION_POINTER_INDEX_SHIFT), 2, props, coords, display));
        inject(multi(down, end, MotionEvent.ACTION_UP, 1, props, coords, display));
    }

    private static void placeFingers(MotionEvent.PointerCoords[] c, int x, int y, int dist) {
        float d = dist / 2f / 1.41421356f;
        c[0].x = x - d;
        c[0].y = y - d;
        c[1].x = x + d;
        c[1].y = y + d;
    }

    private static MotionEvent multi(long downTime, long eventTime, int action, int count,
            MotionEvent.PointerProperties[] props, MotionEvent.PointerCoords[] coords, int display) throws Exception {
        MotionEvent e = MotionEvent.obtain(downTime, eventTime, action, count, props, coords, 0, 0, 1f, 1f, 0, 0,
                InputDevice.SOURCE_TOUCHSCREEN, 0);
        if (display >= 0) setDisplayId(e, display);
        return e;
    }

    void key(int keyCode, int display) throws Exception {
        long now = SystemClock.uptimeMillis();
        KeyEvent downEv = new KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0);
        KeyEvent upEv = new KeyEvent(now, now, KeyEvent.ACTION_UP, keyCode, 0);
        if (display >= 0) {
            setDisplayId(downEv, display);
            setDisplayId(upEv, display);
        }
        inject(downEv);
        inject(upEv);
    }

    /** Presses a key with Ctrl held, as a hardware keyboard does: Ctrl+A selects everything in most editors. */
    void ctrlKey(int keyCode, int display) throws Exception {
        long now = SystemClock.uptimeMillis();
        KeyEvent downEv = new KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0, KeyEvent.META_CTRL_ON | KeyEvent.META_CTRL_LEFT_ON);
        KeyEvent upEv = new KeyEvent(now, now, KeyEvent.ACTION_UP, keyCode, 0, KeyEvent.META_CTRL_ON | KeyEvent.META_CTRL_LEFT_ON);
        if (display >= 0) {
            setDisplayId(downEv, display);
            setDisplayId(upEv, display);
        }
        inject(downEv);
        inject(upEv);
    }

    private static MotionEvent motion(long downTime, long eventTime, int action, float x, float y, int display) throws Exception {
        MotionEvent e = MotionEvent.obtain(downTime, eventTime, action, x, y, 0);
        e.setSource(InputDevice.SOURCE_TOUCHSCREEN);
        if (display >= 0) setDisplayId(e, display);
        return e;
    }

    static void setDisplayId(InputEvent e, int displayId) throws Exception {
        Method m = InputEvent.class.getDeclaredMethod("setDisplayId", int.class);
        m.setAccessible(true);
        m.invoke(e, displayId);
    }

    void inject(InputEvent e) throws RpcError {
        if (!ua.injectInputEvent(e, true)) throw new RpcError("input_failed", "the phone rejected the input event");
    }

    /** Types ASCII text as key events, as a hardware keyboard would. */
    void typeKeys(String text, int display) throws Exception {
        android.view.KeyCharacterMap map = android.view.KeyCharacterMap.load(android.view.KeyCharacterMap.VIRTUAL_KEYBOARD);
        KeyEvent[] events = map.getEvents(text.toCharArray());
        if (events == null) throw new RpcError("not_typable", "these characters have no keys. Use another text method");
        for (KeyEvent e : events) {
            KeyEvent k = KeyEvent.changeTimeRepeat(e, SystemClock.uptimeMillis(), 0);
            if (display >= 0) setDisplayId(k, display);
            inject(k);
        }
    }
}
