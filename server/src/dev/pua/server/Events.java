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

/**
 * Follows accessibility events to know when a screen has settled after an action: quiet for a moment, or changing
 * at a steady pace that will never stop.
 */
final class Events {

    /** Told about every app that shows or changes something on a display, right when it happens. */
    interface Listener {
        void window(int display, String pkg);
    }

    volatile Listener onWindow;

    private volatile long lastEventAt = SystemClock.uptimeMillis();
    // Last event time per display, so activity on the owner's screen does not delay settling on the agent screen.
    private final java.util.concurrent.ConcurrentHashMap<Integer, Long> lastEventByDisplay = new java.util.concurrent.ConcurrentHashMap<>();
    // Last window transition per display (a window appeared, changed or went away).
    private final java.util.concurrent.ConcurrentHashMap<Integer, Long> lastTransitionByDisplay = new java.util.concurrent.ConcurrentHashMap<>();
    private static Method eventDisplayId;

    // The last events, for finding out what keeps a screen from settling (debug_events).
    private final java.util.ArrayDeque<String> recentEvents = new java.util.ArrayDeque<>();

    JSONObject recentEvents(long sinceMs) throws JSONException {
        JSONArray out = new JSONArray();
        long from = SystemClock.uptimeMillis() - sinceMs;
        synchronized (recentEvents) {
            for (String line : recentEvents) {
                if (Long.parseLong(line.substring(0, line.indexOf(' '))) >= from) out.put(line);
            }
        }
        return new JSONObject().put("now", SystemClock.uptimeMillis()).put("events", out);
    }

    void onEvent(AccessibilityEvent e) {
        synchronized (recentEvents) {
            if (recentEvents.size() >= 400) recentEvents.removeFirst();
            recentEvents.addLast(SystemClock.uptimeMillis() + " d" + eventDisplay(e) + " "
                    + AccessibilityEvent.eventTypeToString(e.getEventType()) + " change=" + e.getContentChangeTypes()
                    + " " + e.getClassName() + " " + e.getPackageName());
        }
        switch (e.getEventType()) {
            case AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED:
            case AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED:
            case AccessibilityEvent.TYPE_WINDOWS_CHANGED:
            case AccessibilityEvent.TYPE_VIEW_SCROLLED:
            case AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED: {
                long now = SystemClock.uptimeMillis();
                int display = eventDisplay(e);
                lastEventAt = now;
                lastEventByDisplay.put(display, now);
                int type = e.getEventType();
                boolean transition = type == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED || type == AccessibilityEvent.TYPE_WINDOWS_CHANGED;
                if (transition) lastTransitionByDisplay.put(display, now);
                Listener l = onWindow;
                if (l != null && e.getPackageName() != null) l.window(display, e.getPackageName().toString());
                synchronized (ringAt) {
                    ringAt[ringNext] = now;
                    ringDisplay[ringNext] = display;
                    ringKey[ringNext] = transition ? TRANSITION : eventKey(e);
                    ringText[ringNext] = type == AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED
                            || (e.getContentChangeTypes() & (AccessibilityEvent.CONTENT_CHANGE_TYPE_TEXT | AccessibilityEvent.CONTENT_CHANGE_TYPE_CONTENT_DESCRIPTION)) != 0;
                    ringNext = (ringNext + 1) % ringAt.length;
                }
                break;
            }
            default:
        }
    }

    // The last events that count for settling: when, on which display, and from which element.
    private final long[] ringAt = new long[128];
    private final long[] ringKey = new long[128];
    private final int[] ringDisplay = new int[128];
    private final boolean[] ringText = new boolean[128];
    private int ringNext;
    private static final long TRANSITION = -1;
    private static Method eventSourceNodeId;
    /** How long a screen must have kept changing before it can count as ticking, and the window that is looked at. */
    private static final long TICK_AFTER_MS = 700;
    private static final long TICK_WINDOW_MS = 500;
    /** The window for changes that are not text: an animation looks like ticking for as long as it runs. */
    private static final long TICK_LONG_WINDOW_MS = 1000;
    /** Whether the last settle ended while the screen was still changing. */
    volatile boolean stillChanging;

    /** Identifies the element and kind of change behind an event. Never 0 or TRANSITION. */
    private static long eventKey(AccessibilityEvent e) {
        long source = 0;
        try {
            if (eventSourceNodeId == null) {
                eventSourceNodeId = android.view.accessibility.AccessibilityRecord.class.getDeclaredMethod("getSourceNodeId");
                eventSourceNodeId.setAccessible(true);
            }
            source = (long) eventSourceNodeId.invoke(e);
        } catch (Throwable ignored) {
        }
        long h = source * 31 + e.getWindowId();
        h = h * 31 + e.getEventType();
        h = h * 31 + e.getContentChangeTypes();
        return (h & 0x3fffffffffffffffL) + 1;
    }

    /**
     * Whether the display keeps changing at a steady pace in a few places and nowhere else: a running stopwatch, a
     * countdown, a blinking element. Such a screen never goes quiet, and waiting longer shows nothing new. Loading
     * content is different: it comes in bursts, from many elements, or with window transitions.
     *
     * Where a text is among what changes (a clock's digits), half a second of it in one or two places is enough.
     * Without one it must go on for a full second: a row that slides out of a list, or a notice that slides in,
     * changes at the same steady pace while it moves, and a read in the middle of that shows a screen that is
     * not there any more. Over that second up to three places may keep changing, and a few single changes from
     * elsewhere do not count against it (a page drawn with Compose ticks from several nodes at once).
     */
    private boolean ticking(int display, long now) {
        return ticking(display, now, TICK_WINDOW_MS, true) || ticking(display, now, TICK_LONG_WINDOW_MS, false);
    }

    private boolean ticking(int display, long now, long window, boolean quick) {
        long[] at = new long[ringAt.length];
        long[] keys = new long[ringAt.length];
        int count = 0;
        boolean text = false;
        synchronized (ringAt) {
            for (int n = 0; n < ringAt.length; n++) {
                int i = (ringNext + n) % ringAt.length; // oldest first
                if (ringAt[i] == 0 || ringAt[i] < now - window) continue;
                if (display >= 0 && ringDisplay[i] != display && ringDisplay[i] != -1) continue;
                if (ringKey[i] == TRANSITION) return false;
                text |= ringText[i];
                keys[count] = ringKey[i];
                at[count++] = ringAt[i];
            }
        }
        if (count < 4) return false;
        // How many places change again and again, and how many changes came from places that changed only once
        // or twice.
        int places = 0, steady = 0, stray = 0;
        for (int i = 0; i < count; i++) {
            int same = 0;
            boolean first = true;
            for (int j = 0; j < count; j++) {
                if (keys[j] != keys[i]) continue;
                same++;
                if (j < i) first = false;
            }
            if (first) places++;
            if (same >= 3) {
                if (first) steady++;
            } else {
                stray++;
            }
        }
        if (quick) {
            if (!text || places > 2 || now - at[0] < window / 2) return false;
        } else {
            if (steady == 0 || steady > 3 || stray * 4 > count || now - at[0] < window * 3 / 4) return false;
        }
        // Changes that arrive together are one beat. The beats must come at an even pace up to now.
        long[] gaps = new long[count];
        int beats = 0;
        long last = at[0];
        for (int i = 1; i < count; i++) {
            if (at[i] - last < 20) continue;
            gaps[beats++] = at[i] - last;
            last = at[i];
        }
        gaps[beats++] = now - last;
        if (beats < (quick ? 4 : 6)) return false;
        java.util.Arrays.sort(gaps, 0, beats);
        long median = Math.max(gaps[beats / 2], 10);
        return gaps[beats - 1] <= 4 * median;
    }

    // ------------------------------------------------------------------ settle

    long now() {
        return SystemClock.uptimeMillis();
    }

    private static int eventDisplay(AccessibilityEvent e) {
        try {
            if (eventDisplayId == null) {
                eventDisplayId = AccessibilityEvent.class.getMethod("getDisplayId");
            }
            return (int) eventDisplayId.invoke(e);
        } catch (Throwable t) {
            return -1;
        }
    }

    private long lastEvent(int display) {
        if (display < 0) return lastEventAt;
        Long t = lastEventByDisplay.get(display);
        Long unknown = lastEventByDisplay.get(-1);
        long a = t == null ? 0 : t;
        long b = unknown == null ? 0 : unknown;
        return Math.max(a, b);
    }

    /**
     * Waits for the UI to settle after an action that happened at {@code since}: until events that came after it
     * have been quiet for quietMs. When no event comes within firstEventMs, the action changed nothing visible.
     * Returns how long it waited.
     */
    long settle(int display, long since, long quietMs, long firstEventMs, long timeoutMs) {
        return settle(display, since, quietMs, quietMs, firstEventMs, timeoutMs);
    }

    /**
     * Like settle, but waits transitionQuietMs instead of quietMs once a window transition happened after since,
     * and at least that long after the transition itself: screens that open or close keep loading content after
     * a pause, while changes inside a screen finish quickly.
     */
    long settle(int display, long since, long quietMs, long transitionQuietMs, long firstEventMs, long timeoutMs) {
        long start = SystemClock.uptimeMillis();
        stillChanging = false;
        while (true) {
            long now = SystemClock.uptimeMillis();
            long last = lastEvent(display);
            long transition = lastTransition(display);
            boolean transitioned = transition > since;
            long quiet = transitioned ? transitionQuietMs : quietMs;
            if (last > since) {
                // After a transition, also wait transitionQuietMs from when the action returned: a synchronous
                // key injection can return after the transition events, before the new screen has drawn its content.
                if (now - last >= quiet && (!transitioned || now - Math.max(transition, start) >= transitionQuietMs)) break;
                // A screen that ticks never goes quiet. Stop waiting for it once that is clear.
                if (timeoutMs > TICK_AFTER_MS && now - start >= TICK_AFTER_MS && ticking(display, now)) {
                    stillChanging = true;
                    break;
                }
            } else if (now - start >= firstEventMs) {
                break;
            }
            if (now - start >= timeoutMs) {
                stillChanging = last > since && timeoutMs > 0;
                break;
            }
            SystemClock.sleep(15);
        }
        return SystemClock.uptimeMillis() - start;
    }

    /** How long ago the last event came from the display. */
    long sinceLast(int display) {
        return SystemClock.uptimeMillis() - lastEvent(display);
    }

    /** Whether an event came from the display at or after a moment. */
    boolean since(int display, long moment) {
        return lastEvent(display) >= moment;
    }

    private long lastTransition(int display) {
        Long t = lastTransitionByDisplay.get(display);
        Long unknown = lastTransitionByDisplay.get(-1);
        return Math.max(t == null ? 0 : t, unknown == null ? 0 : unknown);
    }
}
