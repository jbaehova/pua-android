package dev.pua.server;

import android.accessibilityservice.AccessibilityServiceInfo;
import android.app.UiAutomation;
import android.graphics.Rect;
import android.os.Bundle;
import android.os.HandlerThread;
import android.os.Looper;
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

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Reads and acts on the UI through a UiAutomation connection opened by the shell user.
 *
 * The connection uses FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES, so accessibility services the owner runs stay on.
 * Only one UiAutomation connection can exist on a phone at a time.
 */
final class Automation {

    private final UiAutomation ua;
    private final HandlerThread thread;
    private volatile long lastEventAt = SystemClock.uptimeMillis();
    // Last event time per display, so activity on the owner's screen does not delay settling on the agent screen.
    private final java.util.concurrent.ConcurrentHashMap<Integer, Long> lastEventByDisplay = new java.util.concurrent.ConcurrentHashMap<>();
    // Last window transition per display (a window appeared, changed or went away).
    private final java.util.concurrent.ConcurrentHashMap<Integer, Long> lastTransitionByDisplay = new java.util.concurrent.ConcurrentHashMap<>();
    private static Method eventDisplayId;

    // Refs stay stable for as long as the server runs: the same node keeps the same ref across reads.
    private final Map<String, Integer> refByKey = new HashMap<>();
    private final Map<Integer, Entry> entryByRef = new HashMap<>();
    private int nextRef = 1;

    /** Packages whose task was handed to the owner's screen. */
    static final java.util.Set<String> movedToOwner = java.util.concurrent.ConcurrentHashMap.newKeySet();

    private static Method sourceNodeId;
    private static Method clearCache;

    private static final class Entry {
        AccessibilityNodeInfo node;
        int display;
    }

    private Automation(UiAutomation ua, HandlerThread thread) {
        this.ua = ua;
        this.thread = thread;
    }

    static Automation connect() throws Exception {
        HandlerThread thread = new HandlerThread("pua-uiautomation");
        thread.start();
        Class<?> connClass = Class.forName("android.app.UiAutomationConnection");
        Object conn = connClass.getDeclaredConstructor().newInstance();
        Class<?> iconn = Class.forName("android.app.IUiAutomationConnection");
        Constructor<UiAutomation> ctor = UiAutomation.class.getDeclaredConstructor(Looper.class, iconn);
        ctor.setAccessible(true);
        UiAutomation ua = ctor.newInstance(thread.getLooper(), conn);
        Method connect = UiAutomation.class.getDeclaredMethod("connect", int.class);
        connect.setAccessible(true);
        try {
            connect.invoke(ua, UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES);
        } catch (java.lang.reflect.InvocationTargetException e) {
            Throwable cause = e.getCause();
            String msg = String.valueOf(cause);
            if (msg.contains("already registered")) {
                throw new RpcError("ui_automation_busy",
                        "another tool is using UI automation on the phone (for example uiautomator, mobile-mcp or agent-device). Stop it and try again");
            }
            throw e;
        }
        AccessibilityServiceInfo info = ua.getServiceInfo();
        info.flags |= AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
                | AccessibilityServiceInfo.FLAG_INCLUDE_NOT_IMPORTANT_VIEWS
                | AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS;
        ua.setServiceInfo(info);
        Automation a = new Automation(ua, thread);
        ua.setOnAccessibilityEventListener(a::onEvent);
        return a;
    }

    void disconnect() {
        try {
            Method m = UiAutomation.class.getDeclaredMethod("disconnect");
            m.setAccessible(true);
            m.invoke(ua);
        } catch (Throwable ignored) {
        }
        thread.quitSafely();
    }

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

    private void onEvent(AccessibilityEvent e) {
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
                synchronized (ringAt) {
                    ringAt[ringNext] = now;
                    ringDisplay[ringNext] = display;
                    ringKey[ringNext] = transition ? TRANSITION : eventKey(e);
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
    private int ringNext;
    private static final long TRANSITION = -1;
    private static Method eventSourceNodeId;
    /** How long a screen must have kept changing before it can count as ticking, and the window that is looked at. */
    private static final long TICK_AFTER_MS = 700;
    private static final long TICK_WINDOW_MS = 500;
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
     * Whether the display keeps changing at a steady pace in one or two places and nowhere else: a running
     * stopwatch, a countdown, a blinking element. Such a screen never goes quiet, and waiting longer shows nothing
     * new. Loading content is different: it comes in bursts, from many elements, or with window transitions.
     */
    private boolean ticking(int display, long now) {
        long[] at = new long[ringAt.length];
        int count = 0;
        long k1 = 0, k2 = 0;
        synchronized (ringAt) {
            for (int n = 0; n < ringAt.length; n++) {
                int i = (ringNext + n) % ringAt.length; // oldest first
                if (ringAt[i] == 0 || ringAt[i] < now - TICK_WINDOW_MS) continue;
                if (display >= 0 && ringDisplay[i] != display && ringDisplay[i] != -1) continue;
                long k = ringKey[i];
                if (k == TRANSITION) return false;
                if (k1 == 0 || k == k1) k1 = k;
                else if (k2 == 0 || k == k2) k2 = k;
                else return false;
                at[count++] = ringAt[i];
            }
        }
        if (count < 4 || now - at[0] < TICK_WINDOW_MS / 2) return false;
        long[] gaps = new long[count];
        for (int i = 1; i < count; i++) gaps[i - 1] = at[i] - at[i - 1];
        gaps[count - 1] = now - at[count - 1];
        java.util.Arrays.sort(gaps);
        long median = Math.max(gaps[count / 2], 10);
        return gaps[count - 1] <= 4 * median;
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

    private long lastTransition(int display) {
        Long t = lastTransitionByDisplay.get(display);
        Long unknown = lastTransitionByDisplay.get(-1);
        return Math.max(t == null ? 0 : t, unknown == null ? 0 : unknown);
    }

    /** Waits until a window of the package is on the display. Returns false on timeout. */
    boolean waitForWindow(String pkg, int display, long timeoutMs) {
        long start = SystemClock.uptimeMillis();
        while (SystemClock.uptimeMillis() - start < timeoutMs) {
            SparseArray<List<AccessibilityWindowInfo>> all = ua.getWindowsOnAllDisplays();
            List<AccessibilityWindowInfo> windows = all.get(display);
            if (windows != null) {
                for (AccessibilityWindowInfo w : windows) {
                    AccessibilityNodeInfo root = w.getRoot();
                    if (root != null && root.getPackageName() != null && pkg.equals(root.getPackageName().toString())) return true;
                }
            }
            SystemClock.sleep(40);
        }
        return false;
    }

    // ------------------------------------------------------------------ observe

    /** Snapshot of every window, or only the windows of one display when display >= 0. */
    JSONObject observe(int display) throws JSONException {
        clearCache();
        JSONArray windows = new JSONArray();
        SparseArray<List<AccessibilityWindowInfo>> all = ua.getWindowsOnAllDisplays();
        int visited = 0;
        for (int i = 0; i < all.size(); i++) {
            int displayId = all.keyAt(i);
            if (display >= 0 && displayId != display) continue;
            for (AccessibilityWindowInfo w : all.valueAt(i)) {
                AccessibilityNodeInfo root = w.getRoot();
                if (root == null) continue;
                String pkg = str(root.getPackageName());
                JSONObject win = new JSONObject()
                        .put("display", displayId)
                        .put("type", windowType(w.getType()))
                        .put("pkg", pkg)
                        .put("title", str(w.getTitle()))
                        .put("focused", w.isFocused())
                        .put("active", w.isActive());
                JSONArray nodes = new JSONArray();
                if (displayId != 0 && movedToOwner.contains(pkg)) {
                    // Handed to the owner. The accessibility window list keeps naming the old display for a
                    // moved task, so leave it out of the agent screen until the agent opens the app again.
                    continue;
                }
                if (Policy.isBlocked(pkg)) {
                    // Banking, payment and password apps: the agent learns that the app is there, nothing more.
                    win.put("blocked", true);
                } else {
                    visited += walk(root, w.getId(), displayId, 0, nodes);
                }
                win.put("nodes", nodes);
                windows.put(win);
            }
        }
        return new JSONObject().put("windows", windows).put("visited", visited);
    }

    private int walk(AccessibilityNodeInfo n, int windowId, int display, int depth, JSONArray out) throws JSONException {
        int visited = 1;
        if (!n.isVisibleToUser()) return visited;
        boolean keep = isMeaningful(n);
        int childDepth = depth;
        // A web page's blocks (paragraphs, headings, table cells, list items) mostly have no text of their own and
        // are not kept, but where one starts and ends is what separates one paragraph from the next.
        String web = webRole(n);
        boolean block = web != null && !INLINE_WEB.contains(web);
        if (block) blockSeq++;
        if (keep) {
            JSONObject o = describe(n, windowId, display, depth);
            if (web != null) {
                if ("heading".equals(web)) o.put("role", "Heading");
                else if ("link".equals(web)) o.put("role", "Link");
                if (blockSeq != emittedSeq) o.put("brk", true);
            }
            emittedSeq = blockSeq;
            out.put(o);
            childDepth = depth + 1;
        }
        for (int i = 0; i < n.getChildCount(); i++) {
            AccessibilityNodeInfo c = n.getChild(i);
            if (c != null) visited += walk(c, windowId, display, childDepth, out);
        }
        if (block) blockSeq++;
        return visited;
    }

    private int blockSeq;
    private int emittedSeq;

    /** Web roles that sit inside a line of text. Every other web role starts a block of its own. */
    private static final java.util.Set<String> INLINE_WEB = new java.util.HashSet<>(java.util.Arrays.asList(
            "staticText", "inlineTextBox", "link", "genericContainer", "superscript", "subscript", "strong", "emphasis",
            "mark", "code", "time", "abbr", "insertion", "deletion", "lineBreak", "ruby", "rubyAnnotation", "none"));

    /** The role Chrome gives an element of a web page, or null outside web pages. */
    private static String webRole(AccessibilityNodeInfo n) {
        Bundle extras = n.getExtras();
        if (extras == null) return null;
        CharSequence role = extras.getCharSequence("AccessibilityNodeInfo.chromeRole");
        return role == null || role.length() == 0 ? null : role.toString();
    }

    private static boolean isMeaningful(AccessibilityNodeInfo n) {
        return nonEmpty(n.getText()) || nonEmpty(n.getContentDescription()) || nonEmpty(n.getHintText())
                || n.isClickable() || n.isLongClickable() || n.isEditable()
                || n.isScrollable() || n.isCheckable();
    }

    private JSONObject describe(AccessibilityNodeInfo n, int windowId, int display, int depth) throws JSONException {
        int ref = refFor(n, windowId, display);
        JSONObject o = new JSONObject().put("ref", ref).put("depth", depth).put("role", role(n));
        boolean hint = n.isShowingHintText();
        if (nonEmpty(n.getText()) && !hint) o.put("text", Policy.mask(n.getText().toString()));
        if (nonEmpty(n.getContentDescription())) o.put("desc", Policy.mask(n.getContentDescription().toString()));
        CharSequence hintText = n.getHintText();
        if (nonEmpty(hintText)) o.put("hint", hintText.toString());
        else if (hint && nonEmpty(n.getText())) o.put("hint", n.getText().toString());
        String id = n.getViewIdResourceName();
        if (id != null) {
            int slash = id.indexOf(":id/");
            o.put("id", slash >= 0 ? id.substring(slash + 4) : id);
        }
        StringBuilder f = new StringBuilder();
        if (n.isClickable()) f.append('c');
        if (n.isLongClickable()) f.append('l');
        if (n.isEditable()) f.append('e');
        if (n.isScrollable()) f.append('s');
        if (n.isCheckable()) f.append(n.isChecked() ? 'X' : 'x');
        if (n.isFocused()) f.append('f');
        if (n.isSelected()) f.append('S');
        if (!n.isEnabled()) f.append('D');
        if (n.isPassword()) f.append('p');
        if (f.length() > 0) o.put("flags", f.toString());
        Rect r = new Rect();
        n.getBoundsInScreen(r);
        o.put("x", r.centerX()).put("y", r.centerY()).put("w", r.width()).put("h", r.height());
        return o;
    }

    private int refFor(AccessibilityNodeInfo n, int windowId, int display) {
        String key = windowId + "/" + nodeId(n);
        Integer ref = refByKey.get(key);
        if (ref == null) {
            ref = nextRef++;
            refByKey.put(key, ref);
        }
        Entry e = entryByRef.get(ref);
        if (e == null) {
            e = new Entry();
            entryByRef.put(ref, e);
        }
        e.node = n;
        e.display = display;
        return ref;
    }

    private static long nodeId(AccessibilityNodeInfo n) {
        try {
            if (sourceNodeId == null) {
                sourceNodeId = AccessibilityNodeInfo.class.getDeclaredMethod("getSourceNodeId");
                sourceNodeId.setAccessible(true);
            }
            return (long) sourceNodeId.invoke(n);
        } catch (Throwable t) {
            return System.identityHashCode(n);
        }
    }

    private void clearCache() {
        try {
            if (clearCache == null) {
                clearCache = UiAutomation.class.getDeclaredMethod("clearCache");
                clearCache.setAccessible(true);
            }
            clearCache.invoke(ua);
        } catch (Throwable ignored) {
        }
    }

    /**
     * Finds an element by its visible text, description or hint, waiting up to timeoutMs for it to appear.
     * Exact matches win over partial ones, and elements that take actions win over plain text.
     */
    int findByLabel(int display, String label, long timeoutMs) throws Exception {
        String wanted = label.trim();
        long start = SystemClock.uptimeMillis();
        while (true) {
            JSONObject screen = observe(display);
            int best = -1;
            int bestScore = 0;
            JSONArray windows = screen.getJSONArray("windows");
            for (int i = 0; i < windows.length(); i++) {
                JSONArray nodes = windows.getJSONObject(i).getJSONArray("nodes");
                for (int j = 0; j < nodes.length(); j++) {
                    JSONObject n = nodes.getJSONObject(j);
                    int score = 0;
                    for (String key : new String[] {"text", "desc", "hint"}) {
                        String v = n.optString(key, "").trim();
                        if (v.isEmpty()) continue;
                        // An exact match always beats a partial one: "Search" must not pick "Voice search".
                        if (v.equals(wanted)) score = Math.max(score, 30);
                        else if (v.equalsIgnoreCase(wanted)) score = Math.max(score, 20);
                        else if (v.toLowerCase().contains(wanted.toLowerCase())) score = Math.max(score, 10);
                    }
                    if (score == 0) continue;
                    String flags = n.optString("flags", "");
                    if (flags.contains("c") || flags.contains("e")) score += 3;
                    if (score > bestScore) {
                        bestScore = score;
                        best = n.getInt("ref");
                    }
                }
            }
            if (best >= 0) return best;
            if (SystemClock.uptimeMillis() - start >= timeoutMs) {
                throw new RpcError("label_not_found", "nothing labeled \"" + label + "\" is on screen");
            }
            settle(display, now(), 150, 300, 600);
        }
    }

    // ------------------------------------------------------------------ actions on refs

    /** Resolves a ref to a live node. Throws when the node is gone from the screen. */
    AccessibilityNodeInfo node(int ref) throws RpcError {
        Entry e = entryByRef.get(ref);
        if (e == null) throw new RpcError("unknown_ref", "@e" + ref + " was never shown. Call observe first");
        if (!e.node.refresh() || !e.node.isVisibleToUser()) {
            throw new RpcError("stale_ref", "@e" + ref + " is no longer on screen");
        }
        return e.node;
    }

    int displayOf(int ref) {
        Entry e = entryByRef.get(ref);
        return e == null ? -1 : e.display;
    }

    /**
     * When the last click went in as a touch. Bringing a web element into view comes before it and makes events
     * of its own, so settling has to count from here.
     */
    volatile long actedAt;

    /** Clicks a node, or its nearest clickable ancestor. Falls back to a tap on its center. */
    String click(int ref, boolean longClick) throws Exception {
        AccessibilityNodeInfo n = node(ref);
        AccessibilityNodeInfo target = n;
        while (target != null && !(longClick ? target.isLongClickable() : target.isClickable())) target = target.getParent();
        AccessibilityNodeInfo checked = target != null ? target : n;
        Policy.checkTap(str(checked.getPackageName()), labelOf(checked, n), windowTexts(checked));
        Rect r = new Rect();
        n.getBoundsInScreen(r);
        // Two cases go in as a real touch when they can. A long press: some apps finish their selection mode only
        // when the finger lifts (Samsung Clock shows its Delete bar then), which the accessibility action never
        // does. And anything in a web page: Chrome accepts the click action on a link and then does not follow it.
        // Touches are dropped while the phone is locked, so then the action is what is left.
        boolean web = webRole(n) != null;
        if (web && r.isEmpty()) r = showOnScreen(n);
        if ((longClick || web) && !r.isEmpty() && n.isVisibleToUser() && !Displays.keyguardLocked()
                && topWindowAt(displayOf(ref), r.centerX(), r.centerY()) == n.getWindowId()) {
            checkPoint(displayOf(ref), r.centerX(), r.centerY());
            actedAt = SystemClock.uptimeMillis();
            press(r.centerX(), r.centerY(), displayOf(ref), longClick ? 700 : 40);
            return "touch";
        }
        if (target != null && target.performAction(longClick ? AccessibilityNodeInfo.ACTION_LONG_CLICK : AccessibilityNodeInfo.ACTION_CLICK)) {
            return "accessibility";
        }
        if (longClick) press(r.centerX(), r.centerY(), displayOf(ref), 700);
        else tap(r.centerX(), r.centerY(), displayOf(ref));
        return "tap";
    }

    /**
     * Scrolls a web page so that an element is in view, and returns where it then is. A web page lists elements
     * beyond the part in view, with bounds squeezed flat against the edge.
     */
    private static Rect showOnScreen(AccessibilityNodeInfo n) {
        Rect r = new Rect();
        n.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SHOW_ON_SCREEN.getId());
        Rect last = new Rect();
        long start = SystemClock.uptimeMillis();
        while (SystemClock.uptimeMillis() - start < 1200) {
            SystemClock.sleep(100);
            if (!n.refresh()) break;
            n.getBoundsInScreen(r);
            // In view, and no longer moving.
            if (!r.isEmpty() && r.equals(last)) return r;
            last.set(r);
        }
        n.getBoundsInScreen(r);
        return r;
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
        AccessibilityNodeInfo n = editable(node(ref));
        if (Policy.isBlocked(str(n.getPackageName()))) {
            throw new RpcError("blocked_app", n.getPackageName() + " is blocked for agents");
        }
        if (n.isPassword()) {
            throw new RpcError("needs_owner", "this is a password field. Ask the owner to type it");
        }
        int display = displayOf(ref);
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
                typeKeys(text, display);
                break;
            case "paste":
                focus(n);
                if (!append && !current.isEmpty()) setTextOn(n, "");
                else moveCursorToEnd(n, current.length());
                Clipboards.paste(this, n, text, display);
                break;
            default:
                throw new RpcError("bad_method", "unknown text method " + method);
        }
        return "focus_set".equals(method) ? "set" : method;
    }

    private String enterAuto(AccessibilityNodeInfo n, String current, String text, boolean append, int display) throws Exception {
        String expected = append ? current + text : text;
        focus(n);
        if (append) moveCursorToEnd(n, current.length());
        else select(n, 0, current.length());
        try {
            Clipboards.paste(this, n, text, display);
            if (hasText(n, expected)) return "paste";
        } catch (Throwable t) {
            System.out.println("paste failed: " + t);
        }
        // Paste did not land. Select whatever is in the field and type the whole expected text over it.
        n.refresh();
        String now = n.isShowingHintText() || n.getText() == null ? "" : n.getText().toString();
        boolean typable = android.view.KeyCharacterMap.load(android.view.KeyCharacterMap.VIRTUAL_KEYBOARD).getEvents(expected.toCharArray()) != null;
        if (typable && !expected.isEmpty()) {
            select(n, 0, now.length());
            try {
                typeKeys(expected, display);
                if (hasText(n, expected)) return "keys";
            } catch (Throwable t) {
                System.out.println("keys failed: " + t);
            }
        }
        setTextOn(n, expected);
        return "set";
    }

    /** Registers the focused text field of a display and returns its ref, for typing without naming a field. */
    int focusedField(int display) throws RpcError, JSONException {
        JSONObject screen = observe(display);
        JSONArray windows = screen.getJSONArray("windows");
        int fallback = -1;
        for (int i = 0; i < windows.length(); i++) {
            JSONArray nodes = windows.getJSONObject(i).getJSONArray("nodes");
            for (int j = 0; j < nodes.length(); j++) {
                JSONObject n = nodes.getJSONObject(j);
                String flags = n.optString("flags", "");
                if (!flags.contains("e")) continue;
                if (flags.contains("f")) return n.getInt("ref");
                if (fallback < 0) fallback = n.getInt("ref");
            }
        }
        // A screen with a single text field does not need it focused to know which one is meant.
        if (fallback >= 0) return fallback;
        throw new RpcError("no_text_field", "no text field is focused on this screen. Give a ref or a label");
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
        typeKeys(digits, display);
        int wanted = Integer.parseInt(digits);
        long start = SystemClock.uptimeMillis();
        while (SystemClock.uptimeMillis() - start < 800) {
            clearCache();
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
        SparseArray<List<AccessibilityWindowInfo>> all = ua.getWindowsOnAllDisplays();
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

    private static boolean hasText(AccessibilityNodeInfo n, String expected) {
        long start = SystemClock.uptimeMillis();
        while (SystemClock.uptimeMillis() - start < 400) {
            if (n.refresh() && n.getText() != null && !n.isShowingHintText() && expected.equals(n.getText().toString())) return true;
            if (expected.isEmpty() && (n.getText() == null || n.isShowingHintText())) return true;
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

    private static void setTextOn(AccessibilityNodeInfo n, String text) throws RpcError {
        Bundle b = new Bundle();
        b.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text);
        if (!n.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, b)) {
            throw new RpcError("action_failed", "the field did not accept the text");
        }
        moveCursorToEnd(n, text.length());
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

    /** Scrolls the node or its nearest scrollable ancestor. Returns false when nothing moved. */
    boolean scroll(int ref, boolean forward) throws RpcError {
        AccessibilityNodeInfo n = node(ref);
        while (n != null && !n.isScrollable()) n = n.getParent();
        if (n == null) throw new RpcError("not_scrollable", "nothing around @e" + ref + " scrolls");
        return n.performAction(forward ? AccessibilityNodeInfo.ACTION_SCROLL_FORWARD : AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD);
    }

    /**
     * Scrolls the screen's main list. Lists (RecyclerView, ListView, ScrollView and the like) are tried before
     * other scrollable containers such as a CoordinatorLayout, larger ones first, until one scrolls.
     */
    boolean scrollScreen(int display, boolean forward) throws RpcError {
        SparseArray<List<AccessibilityWindowInfo>> all = ua.getWindowsOnAllDisplays();
        List<AccessibilityWindowInfo> windows = all.get(display);
        List<AccessibilityNodeInfo> found = new java.util.ArrayList<>();
        if (windows != null) {
            for (AccessibilityWindowInfo w : windows) {
                if (w.getType() != AccessibilityWindowInfo.TYPE_APPLICATION) continue;
                AccessibilityNodeInfo root = w.getRoot();
                if (root != null) collectScrollables(root, found);
            }
        }
        if (found.isEmpty()) throw new RpcError("not_scrollable", "nothing scrolls on this screen");
        found.sort((a, b) -> {
            int la = listRank(a);
            int lb = listRank(b);
            if (la != lb) return la - lb;
            return Long.compare(area(b), area(a));
        });
        int action = forward ? AccessibilityNodeInfo.ACTION_SCROLL_FORWARD : AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD;
        for (AccessibilityNodeInfo n : found) {
            // Some containers (One UI's CoordinatorLayout reports itself as a ScrollView) accept the action and
            // move nothing, so check that the content changed before settling on one.
            String before = signature(n);
            if (!n.performAction(action)) continue;
            if (changed(n, before, 500)) return true;
        }
        // No scroll action moved anything. Web pages often ignore them, so try a swipe on the best candidate.
        AccessibilityNodeInfo n = found.get(0);
        Rect r = new Rect();
        n.getBoundsInScreen(r);
        String before = signature(n);
        int x = r.centerX();
        int from = r.top + Math.round(r.height() * (forward ? 0.72f : 0.28f));
        int to = r.top + Math.round(r.height() * (forward ? 0.28f : 0.72f));
        try {
            swipe(x, from, x, to, 250, display);
        } catch (Exception e) {
            return false;
        }
        return changed(n, before, 700);
    }

    /** Waits for a node's content to differ from a signature taken before an action. */
    private boolean changed(AccessibilityNodeInfo n, String before, long timeoutMs) {
        long start = SystemClock.uptimeMillis();
        while (SystemClock.uptimeMillis() - start < timeoutMs) {
            SystemClock.sleep(80);
            clearCache();
            if (!n.refresh()) return true;
            if (!signature(n).equals(before)) {
                stabilize(n);
                return true;
            }
        }
        return false;
    }

    /**
     * Waits until a scrolled node stops moving. A scroll animation that is still running makes the next scroll
     * action do nothing, and makes a read of the screen show a list in between two positions.
     */
    private void stabilize(AccessibilityNodeInfo n) {
        long start = SystemClock.uptimeMillis();
        String last = signature(n);
        while (SystemClock.uptimeMillis() - start < 1200) {
            SystemClock.sleep(110);
            clearCache();
            if (!n.refresh()) return;
            String now = signature(n);
            if (now.equals(last)) return;
            last = now;
        }
    }

    /** Lists first, then scroll views, then anything else that scrolls. */
    private static int listRank(AccessibilityNodeInfo n) {
        String cls = n.getClassName() == null ? "" : n.getClassName().toString();
        if (cls.endsWith("RecyclerView") || cls.endsWith("ListView") || cls.endsWith("GridView")) return 0;
        if (cls.endsWith("ScrollView")) return 1;
        return 2;
    }

    /** Texts and positions of the first visible descendants, to tell whether a scroll moved anything. */
    private static String signature(AccessibilityNodeInfo n) {
        StringBuilder b = new StringBuilder();
        appendSignature(n, b, new int[] {0, 0});
        return b.toString();
    }

    /** count[0] is how many elements went into the signature, count[1] how many were looked at. */
    private static void appendSignature(AccessibilityNodeInfo n, StringBuilder b, int[] count) {
        for (int i = 0; i < n.getChildCount(); i++) {
            if (count[0] > 120 || count[1] > 2500) return;
            AccessibilityNodeInfo c = n.getChild(i);
            if (c == null || !c.isVisibleToUser()) continue;
            count[1]++;
            Rect r = new Rect();
            c.getBoundsInScreen(r);
            // A web page also lists what is scrolled out of view, squeezed flat against the edge. Those elements
            // stay where they are however far the page moves, so only what is really in view goes in. Their
            // children are still looked at: a page's root can be flat while its content is not.
            if (!r.isEmpty()) {
                count[0]++;
                b.append(c.getText()).append('@').append(r.top).append(';');
            }
            appendSignature(c, b, count);
        }
    }

    private static void collectScrollables(AccessibilityNodeInfo n, List<AccessibilityNodeInfo> out) {
        if (n.isScrollable() && n.isVisibleToUser()) out.add(n);
        for (int i = 0; i < n.getChildCount(); i++) {
            AccessibilityNodeInfo c = n.getChild(i);
            if (c != null) collectScrollables(c, out);
        }
    }

    private static long area(AccessibilityNodeInfo n) {
        Rect r = new Rect();
        n.getBoundsInScreen(r);
        return (long) r.width() * r.height();
    }

    private static AccessibilityNodeInfo firstScrollable(AccessibilityNodeInfo n) {
        if (n.isScrollable() && n.isVisibleToUser()) return n;
        for (int i = 0; i < n.getChildCount(); i++) {
            AccessibilityNodeInfo c = n.getChild(i);
            if (c == null) continue;
            AccessibilityNodeInfo s = firstScrollable(c);
            if (s != null) return s;
        }
        return null;
    }

    /** The label a person would read on a button: its own text or description, else its first labeled child's. */
    private static String labelOf(AccessibilityNodeInfo clickable, AccessibilityNodeInfo tapped) {
        for (AccessibilityNodeInfo n : new AccessibilityNodeInfo[] {clickable, tapped}) {
            if (n == null) continue;
            if (nonEmpty(n.getText())) return n.getText().toString();
            if (nonEmpty(n.getContentDescription())) return n.getContentDescription().toString();
        }
        String inner = firstLabel(clickable, 0);
        return inner == null ? "" : inner;
    }

    private static String firstLabel(AccessibilityNodeInfo n, int depth) {
        if (n == null || depth > 4) return null;
        for (int i = 0; i < n.getChildCount(); i++) {
            AccessibilityNodeInfo c = n.getChild(i);
            if (c == null) continue;
            if (nonEmpty(c.getText())) return c.getText().toString();
            if (nonEmpty(c.getContentDescription())) return c.getContentDescription().toString();
            String deeper = firstLabel(c, depth + 1);
            if (deeper != null) return deeper;
        }
        return null;
    }

    /**
     * Texts in the title area of the node's window (its top 15%), used to tell which chat a send button belongs
     * to. Only the title area counts, so a name that appears in a message body does not unlock sending.
     */
    private static java.util.Set<String> windowTexts(AccessibilityNodeInfo n) {
        java.util.Set<String> out = new java.util.HashSet<>();
        AccessibilityWindowInfo w = n.getWindow();
        AccessibilityNodeInfo root = w == null ? n : w.getRoot();
        if (root == null) return out;
        Rect r = new Rect();
        root.getBoundsInScreen(r);
        collectTexts(root, out, new int[] {0}, r.top + Math.round(r.height() * 0.15f));
        return out;
    }

    private static void collectTexts(AccessibilityNodeInfo n, java.util.Set<String> out, int[] count, int maxTop) {
        if (count[0]++ > 400) return;
        Rect r = new Rect();
        n.getBoundsInScreen(r);
        if (r.top <= maxTop && r.bottom <= maxTop + 40) {
            if (nonEmpty(n.getText())) out.add(n.getText().toString());
            if (nonEmpty(n.getContentDescription())) out.add(n.getContentDescription().toString());
        }
        for (int i = 0; i < n.getChildCount(); i++) {
            AccessibilityNodeInfo c = n.getChild(i);
            if (c != null) collectTexts(c, out, count, maxTop);
        }
    }

    /** Enter can send in messaging apps, so it gets the same check as a Send button. */
    void checkEnter(int display) throws RpcError {
        SparseArray<List<AccessibilityWindowInfo>> all = ua.getWindowsOnAllDisplays();
        List<AccessibilityWindowInfo> windows = all.get(display < 0 ? 0 : display);
        if (windows == null) return;
        for (AccessibilityWindowInfo w : windows) {
            if (!w.isFocused() && !w.isActive()) continue;
            AccessibilityNodeInfo root = w.getRoot();
            if (root == null) continue;
            Policy.checkTap(str(root.getPackageName()), "Send", windowTexts(root));
            return;
        }
    }

    /**
     * Applies the tap checks to whatever is at a point, so coordinates do not get around them. Which view gets a
     * touch depends on how the app handles it (an unlabeled overlay can sit on top of the real button), so every
     * clickable or labeled element under the point is checked, and any one of them can refuse the tap.
     */
    void checkPoint(int display, int x, int y) throws RpcError {
        SparseArray<List<AccessibilityWindowInfo>> all = ua.getWindowsOnAllDisplays();
        List<AccessibilityWindowInfo> windows = all.get(display < 0 ? 0 : display);
        if (windows == null) return;
        for (AccessibilityWindowInfo w : windows) {
            AccessibilityNodeInfo root = w.getRoot();
            if (root == null) continue;
            List<AccessibilityNodeInfo> under = new java.util.ArrayList<>();
            collectAt(root, x, y, under);
            if (under.isEmpty()) continue;
            String pkg = str(root.getPackageName());
            java.util.Set<String> texts = windowTexts(root);
            for (AccessibilityNodeInfo n : under) {
                boolean labeled = nonEmpty(n.getText()) || nonEmpty(n.getContentDescription());
                if (!n.isClickable() && !n.isLongClickable() && !labeled) continue;
                Policy.checkTap(pkg, labelOf(n, n), texts);
            }
            return; // Windows are ordered top first: the first window with something under the point gets the tap.
        }
    }

    /** The id of the window that gets a touch at a point: the topmost one with something there. -1 if none. */
    private int topWindowAt(int display, int x, int y) {
        SparseArray<List<AccessibilityWindowInfo>> all = ua.getWindowsOnAllDisplays();
        List<AccessibilityWindowInfo> windows = all.get(display < 0 ? 0 : display);
        if (windows == null) return -1;
        for (AccessibilityWindowInfo w : windows) {
            AccessibilityNodeInfo root = w.getRoot();
            if (root == null) continue;
            List<AccessibilityNodeInfo> under = new java.util.ArrayList<>();
            collectAt(root, x, y, under);
            if (!under.isEmpty()) return w.getId();
        }
        return -1;
    }

    private static void collectAt(AccessibilityNodeInfo n, int x, int y, List<AccessibilityNodeInfo> out) {
        Rect r = new Rect();
        n.getBoundsInScreen(r);
        if (!r.contains(x, y) || !n.isVisibleToUser()) return;
        out.add(n);
        for (int i = 0; i < n.getChildCount(); i++) {
            AccessibilityNodeInfo c = n.getChild(i);
            if (c != null) collectAt(c, x, y, out);
        }
    }

    /** What a tap at a point would hit, for debugging the tap checks. */
    JSONObject hitInfo(int display, int x, int y) throws JSONException {
        JSONArray out = new JSONArray();
        SparseArray<List<AccessibilityWindowInfo>> all = ua.getWindowsOnAllDisplays();
        List<AccessibilityWindowInfo> windows = all.get(display < 0 ? 0 : display);
        if (windows != null) {
            for (AccessibilityWindowInfo w : windows) {
                AccessibilityNodeInfo root = w.getRoot();
                AccessibilityNodeInfo hit = root == null ? null : deepestAt(root, x, y);
                JSONObject o = new JSONObject().put("window", str(w.getTitle())).put("pkg", root == null ? "" : str(root.getPackageName()));
                if (hit != null) {
                    AccessibilityNodeInfo clickable = hit;
                    while (clickable != null && !clickable.isClickable()) clickable = clickable.getParent();
                    AccessibilityNodeInfo checked = clickable != null ? clickable : hit;
                    o.put("hit", role(hit) + " " + str(hit.getText()) + " / " + str(hit.getContentDescription()))
                            .put("checked", role(checked) + " " + str(checked.getText()))
                            .put("label", labelOf(checked, hit));
                }
                out.put(o);
            }
        }
        return new JSONObject().put("windows", out);
    }

    private static AccessibilityNodeInfo deepestAt(AccessibilityNodeInfo n, int x, int y) {
        Rect r = new Rect();
        n.getBoundsInScreen(r);
        if (!r.contains(x, y) || !n.isVisibleToUser()) return null;
        for (int i = n.getChildCount() - 1; i >= 0; i--) {
            AccessibilityNodeInfo c = n.getChild(i);
            if (c == null) continue;
            AccessibilityNodeInfo d = deepestAt(c, x, y);
            if (d != null) return d;
        }
        return n;
    }

    // ------------------------------------------------------------------ raw input

    void tap(int x, int y, int display) throws Exception {
        press(x, y, display, 40);
    }

    void press(int x, int y, int display, long holdMs) throws Exception {
        long down = SystemClock.uptimeMillis();
        inject(motion(down, down, MotionEvent.ACTION_DOWN, x, y, display));
        if (holdMs > 60) SystemClock.sleep(holdMs);
        inject(motion(down, down + holdMs, MotionEvent.ACTION_UP, x, y, display));
    }

    void swipe(int x1, int y1, int x2, int y2, long durationMs, int display) throws Exception {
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

    // ------------------------------------------------------------------ util

    private static String role(AccessibilityNodeInfo n) {
        CharSequence cls = n.getClassName();
        if (cls == null) return "View";
        String s = cls.toString();
        int dot = s.lastIndexOf('.');
        return dot >= 0 ? s.substring(dot + 1) : s;
    }

    private static String windowType(int t) {
        switch (t) {
            case AccessibilityWindowInfo.TYPE_APPLICATION: return "app";
            case AccessibilityWindowInfo.TYPE_INPUT_METHOD: return "keyboard";
            case AccessibilityWindowInfo.TYPE_SYSTEM: return "system";
            case AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY: return "overlay";
            case AccessibilityWindowInfo.TYPE_SPLIT_SCREEN_DIVIDER: return "divider";
            case AccessibilityWindowInfo.TYPE_MAGNIFICATION_OVERLAY: return "magnifier";
            default: return "other";
        }
    }

    private static boolean nonEmpty(CharSequence s) {
        return s != null && s.toString().trim().length() > 0;
    }

    private static String str(CharSequence s) {
        return s == null ? "" : s.toString();
    }
}
