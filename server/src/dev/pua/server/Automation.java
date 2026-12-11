package dev.pua.server;

import static dev.pua.server.Nodes.nonEmpty;
import static dev.pua.server.Nodes.role;
import static dev.pua.server.Nodes.str;
import static dev.pua.server.Nodes.webRole;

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
 * Reads and acts on the UI through a UiAutomation connection opened by the shell user. This class holds the
 * connection, reads screens, keeps refs and clicks. Its parts do the rest: Events (settling), Input (touches and
 * keys), Guard (the owner's limits on taps), Scroller and TextEntry.
 *
 * The connection uses FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES, so accessibility services the owner runs stay on.
 * Only one UiAutomation connection can exist on a phone at a time.
 */
final class Automation {

    final UiAutomation ua;
    private final HandlerThread thread;
    final Events events = new Events();
    final Input input;
    final Guard guard;
    final Scroller scroller = new Scroller(this);
    final TextEntry text = new TextEntry(this);

    // Refs stay stable for as long as the server runs: the same node keeps the same ref across reads.
    private final Map<String, Integer> refByKey = new HashMap<>();
    private final Map<Integer, Entry> entryByRef = new HashMap<>();
    private int nextRef = 1;

    /** The ref the next new element will get: anything at or above it was not on a screen before. */
    int refMark() {
        return nextRef;
    }

    /** Packages whose task was handed to the owner's screen. */
    static final java.util.Set<String> movedToOwner = java.util.concurrent.ConcurrentHashMap.newKeySet();
    /** Packages for which that is being looked up right now. */
    static final java.util.Set<String> ownerLookup = java.util.concurrent.ConcurrentHashMap.newKeySet();

    /** The package of a blocked app that shows a window on a display, or null. */
    String blockedOn(int display) {
        List<AccessibilityWindowInfo> windows = ua.getWindowsOnAllDisplays().get(display);
        if (windows == null) return null;
        for (AccessibilityWindowInfo w : windows) {
            AccessibilityNodeInfo root = w.getRoot();
            if (root == null) continue;
            String pkg = str(root.getPackageName());
            if (display != 0 && movedToOwner.contains(pkg)) continue;
            if (Policy.isBlocked(pkg)) return pkg;
        }
        return null;
    }

    private static Method sourceNodeId;
    private static Method clearCache;

    private static final class Entry {
        AccessibilityNodeInfo node;
        int display;
        int windowId;
        String key;
        /** What the element and the elements inside it said at the last read, or null when that was too much to tell apart. */
        String sig;
    }

    /** One element of the read in progress. */
    private static final class Seen {
        JSONObject o;
        AccessibilityNodeInfo node;
        String key;
        int windowId;
        int display;
        int depth;
        int ref;
        String sig;
    }

    private final List<Seen> seen = new java.util.ArrayList<>();
    /** The refs of the last read of each display. */
    private final Map<Integer, List<Integer>> lastRefs = new HashMap<>();
    /** Above this many elements inside it, an element is a container, and is never matched by what it says. */
    private static final int MAX_SIG_INSIDE = 30;

    private Automation(UiAutomation ua, HandlerThread thread) {
        this.ua = ua;
        this.thread = thread;
        this.input = new Input(ua);
        this.guard = new Guard(ua);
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
        ua.setOnAccessibilityEventListener(a.events::onEvent);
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

    /**
     * Waits until a web page that is loading on a display has something to read. A browser shows an empty web
     * view first, and a read at that moment comes back with nothing. Returns soon when no web view is there (the
     * link went to an app), and at the latest after timeoutMs.
     */
    void waitForWebContent(int display, long timeoutMs, boolean browser) {
        long start = SystemClock.uptimeMillis();
        while (true) {
            long elapsed = SystemClock.uptimeMillis() - start;
            if (elapsed >= timeoutMs) return;
            clearCache();
            int state = 0;
            List<AccessibilityWindowInfo> windows = ua.getWindowsOnAllDisplays().get(display);
            if (windows != null) {
                for (AccessibilityWindowInfo w : windows) {
                    if (w.getType() != AccessibilityWindowInfo.TYPE_APPLICATION) continue;
                    AccessibilityNodeInfo root = w.getRoot();
                    if (root != null) state = Math.max(state, webState(root, new int[] {0}, false));
                }
            }
            // A browser will show a web view even if none is there yet (a cold start takes a second or two). Any
            // other app may have opened the link without one.
            if (state == 2 || (state == 0 && !browser && elapsed >= 600)) return;
            SystemClock.sleep(120);
        }
    }

    /** 0: no web view under n. 1: a web view without content yet. 2: a web view with text in it. */
    private static int webState(AccessibilityNodeInfo n, int[] seen, boolean inWeb) {
        if (seen[0]++ > 400) return inWeb ? 1 : 0;
        boolean webView = "WebView".equals(role(n)) || "Web View".contentEquals(str(n.getContentDescription()));
        boolean here = inWeb || webView || webRole(n) != null;
        if (here && webRole(n) != null && nonEmpty(n.getText())) return 2;
        int state = here ? 1 : 0;
        for (int i = 0; i < n.getChildCount() && state < 2; i++) {
            AccessibilityNodeInfo c = n.getChild(i);
            if (c != null) state = Math.max(state, webState(c, seen, here));
        }
        return state;
    }

    // ------------------------------------------------------------------ observe

    /** Snapshot of every window, or only the windows of one display when display >= 0. */
    JSONObject observe(int display) throws JSONException {
        JSONObject screen = observeOnce(display);
        // A web view inside an app builds its elements only once somebody asks for them, so the first read finds
        // it empty and a read a second later finds a page. Wait for that once per web view.
        List<AccessibilityNodeInfo> waiting = new java.util.ArrayList<>();
        for (AccessibilityNodeInfo w : emptyWebViews) {
            if (knownEmpty.add(w.getWindowId() + "/" + nodeId(w))) waiting.add(w);
        }
        if (waiting.isEmpty()) return screen;
        long start = SystemClock.uptimeMillis();
        while (SystemClock.uptimeMillis() - start < 1500) {
            SystemClock.sleep(150);
            for (AccessibilityNodeInfo w : waiting) {
                if (w.refresh() && w.getChildCount() > 0) {
                    knownEmpty.remove(w.getWindowId() + "/" + nodeId(w));
                    // Its first elements are there. Give the rest a moment, then read again.
                    SystemClock.sleep(250);
                    return observeOnce(display);
                }
            }
        }
        return screen;
    }

    /** Web views that the last read found without any element in them. */
    private final List<AccessibilityNodeInfo> emptyWebViews = new java.util.ArrayList<>();
    /** Web views that stayed empty after a wait, so the wait is not repeated for them. */
    private final java.util.Set<String> knownEmpty = new java.util.HashSet<>();

    /**
     * What the last read found that says the screen is still loading (a spinner, a progress view), or null. The
     * value names the app and the element, so one that turns out to stay for good can be told apart.
     */
    volatile String loading;
    /** Whether the read before the current one found a web page on an agent screen. */
    volatile boolean sawWeb;
    private boolean readingWeb;
    /** Loading indicators that were still there after a wait: they are part of the screen, not a sign of loading. */
    final java.util.Set<String> stuckLoading = new java.util.HashSet<>();

    private static final java.util.regex.Pattern LOADING_ID =
            java.util.regex.Pattern.compile("(?i)(progress|loading|spinner|shimmer|skeleton)");

    private static final java.util.regex.Pattern LOADING_WRAPPER =
            java.util.regex.Pattern.compile("(?i)(container|layout|wrapper|holder|frame|stub)");

    /** Whether the last read of an agent screen had a web page on it. */
    boolean webOnScreen() {
        return readingWeb || sawWeb;
    }

    /** A spinner without a value, or an element whose id says it is one. A bar with a value (a download) is not. */
    private static String loadingKey(AccessibilityNodeInfo n) {
        if (n.getRangeInfo() != null || n.isEditable()) return null;
        String cls = role(n);
        String id = n.getViewIdResourceName();
        String name = id == null ? "" : id.substring(id.indexOf('/') + 1);
        // By class, or by an id that says so. Wrappers named after the spinner they sometimes show (Chrome's
        // toolbar_progress_bar_container, YouTube's loading_layout) are there all the time, and do not count.
        boolean named = LOADING_ID.matcher(name).find() && !LOADING_WRAPPER.matcher(name).find();
        if (!cls.endsWith("ProgressBar") && !named) return null;
        Rect r = new Rect();
        n.getBoundsInScreen(r);
        if (r.isEmpty()) return null;
        return str(n.getPackageName()) + "/" + (name.isEmpty() ? cls : name);
    }

    private JSONObject observeOnce(int display) throws JSONException {
        clearCache();
        emptyWebViews.clear();
        seen.clear();
        loading = null;
        boolean hadWeb = readingWeb;
        readingWeb = false;
        sawWeb = hadWeb;
        JSONArray windows = new JSONArray();
        java.util.Set<String> withOwner = new java.util.LinkedHashSet<>();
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
                    // Handed to the owner, or taken by them. The accessibility window list keeps naming the old
                    // display for a moved task, so leave it out of the agent screen until the agent opens the
                    // app again.
                    withOwner.add(pkg);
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
        followContent();
        JSONObject screen = new JSONObject().put("windows", windows).put("visited", visited);
        if (!withOwner.isEmpty()) screen.put("withOwner", new JSONArray(withOwner));
        return screen;
    }

    private int walk(AccessibilityNodeInfo n, int windowId, int display, int depth, JSONArray out) throws JSONException {
        return walk(n, windowId, display, depth, out, 0);
    }

    /** hidden counts the ancestors right above n that said they were not visible. */
    private int walk(AccessibilityNodeInfo n, int windowId, int display, int depth, JSONArray out, int hidden) throws JSONException {
        int visited = 1;
        if (!n.isVisibleToUser()) {
            // Some containers say they are not visible while what they hold is: the holder Compose wraps classic
            // views in does (the Play Store's "About this app" is one such screen). So look a little below a hidden
            // element before giving up on it. Content that really is hidden says so itself.
            if (hidden >= 2) return visited;
            for (int i = 0; i < n.getChildCount(); i++) {
                AccessibilityNodeInfo c = n.getChild(i);
                if (c != null) visited += walk(c, windowId, display, depth, out, hidden + 1);
            }
            return visited;
        }
        boolean keep = isMeaningful(n);
        if ("WebView".equals(role(n)) && n.getChildCount() == 0) emptyWebViews.add(n);
        if (loading == null && display != 0) {
            String key = loadingKey(n);
            if (key != null && !stuckLoading.contains(key)) loading = key;
        }
        int childDepth = depth;
        // A web page's blocks (paragraphs, headings, table cells, list items) mostly have no text of their own and
        // are not kept, but where one starts and ends is what separates one paragraph from the next.
        String web = webRole(n);
        if (web != null && display != 0) readingWeb = true;
        boolean block = web != null && !INLINE_WEB.contains(web);
        if (block) blockSeq++;
        if (keep) {
            JSONObject o = describe(n, windowId, display, depth);
            if (web != null) {
                o.put("web", true);
                if ("heading".equals(web)) o.put("role", "Heading");
                else if ("link".equals(web)) o.put("role", "Link");
                // A button that opens a menu. Sites often give it no name (a hamburger icon), and "button" with
                // an id says little about what it is for.
                else if ("popUpButton".equals(web)) o.put("role", "MenuButton");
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
        AccessibilityNodeInfo.RangeInfo range = n.getRangeInfo();
        if (range != null && !n.isEditable()) {
            // A slider or progress bar: its lowest, highest and current value.
            o.put("range", new JSONArray().put(range.getMin()).put(range.getMax()).put(range.getCurrent()));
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
        Seen s = new Seen();
        s.o = o;
        s.node = n;
        s.key = windowId + "/" + nodeId(n);
        s.windowId = windowId;
        s.display = display;
        s.depth = depth;
        s.ref = ref;
        seen.add(s);
        return o;
    }

    private int refFor(AccessibilityNodeInfo n, int windowId, int display) {
        String key = windowId + "/" + nodeId(n);
        Integer ref = refByKey.get(key);
        if (ref == null) {
            ref = nextRef++;
            refByKey.put(key, ref);
        }
        bind(ref, n, key, windowId, display);
        return ref;
    }

    private Entry bind(int ref, AccessibilityNodeInfo n, String key, int windowId, int display) {
        Entry e = entryByRef.get(ref);
        if (e == null) {
            e = new Entry();
            entryByRef.put(ref, e);
        }
        e.node = n;
        e.key = key;
        e.windowId = windowId;
        e.display = display;
        return e;
    }

    /**
     * Keeps a ref with what it named. A list reuses its row views: after it redraws, the view that showed one row
     * shows another, and a ref that went by the view would now name a different row. So where an element of this
     * read says exactly what one element of the last read said, and that one has since changed or gone, the ref
     * goes to the element that says it now. Only where there is no doubt: one such element then, and one now.
     */
    private void followContent() throws JSONException {
        // What each element says, with the elements inside it.
        for (int i = 0; i < seen.size(); i++) {
            Seen s = seen.get(i);
            StringBuilder b = new StringBuilder();
            boolean labeled = own(s.o, b);
            int inside = 0;
            for (int j = i + 1; j < seen.size() && b != null; j++) {
                Seen c = seen.get(j);
                if (c.windowId != s.windowId || c.depth <= s.depth) break;
                if (++inside > MAX_SIG_INSIDE) b = null;
                else labeled |= own(c.o, b.append('>').append(c.depth - s.depth).append(' '));
            }
            s.sig = b != null && labeled ? b.toString() : null;
        }
        Map<String, Integer> now = new HashMap<>();
        for (Seen s : seen) if (s.sig != null) now.merge(s.windowId + "/" + s.sig, 1, Integer::sum);
        java.util.Set<Integer> displays = new java.util.HashSet<>();
        for (Seen s : seen) displays.add(s.display);
        // Who said it at the last read: the ref, or 0 when more than one element did.
        Map<String, Integer> before = new HashMap<>();
        for (int display : displays) {
            List<Integer> refs = lastRefs.get(display);
            if (refs == null) continue;
            for (int ref : refs) {
                Entry e = entryByRef.get(ref);
                if (e.sig != null) before.merge(e.windowId + "/" + e.sig, ref, (a, b) -> 0);
            }
        }
        Map<Seen, Integer> moved = new HashMap<>();
        java.util.Set<Integer> taken = new java.util.HashSet<>();
        for (Seen s : seen) {
            if (s.sig == null || now.get(s.windowId + "/" + s.sig) != 1) continue;
            Integer was = before.get(s.windowId + "/" + s.sig);
            if (was == null || was == 0 || was == s.ref) continue;
            moved.put(s, was);
            taken.add(was);
        }
        if (!moved.isEmpty()) {
            // An element whose ref went to another and that follows nothing itself is new as far as anyone can tell.
            for (Seen s : seen) {
                if (taken.contains(s.ref) && !moved.containsKey(s)) moved.put(s, nextRef++);
            }
            for (int ref : taken) {
                Entry e = entryByRef.get(ref);
                Integer mapped = refByKey.get(e.key);
                if (mapped != null && mapped == ref) refByKey.remove(e.key);
            }
            for (Map.Entry<Seen, Integer> m : moved.entrySet()) {
                Seen s = m.getKey();
                // The ref it had, when nothing else took it, named what this view showed before and is gone now.
                if (!taken.contains(s.ref)) entryByRef.get(s.ref).node = null;
                s.ref = m.getValue();
                s.o.put("ref", s.ref);
                refByKey.put(s.key, s.ref);
                bind(s.ref, s.node, s.key, s.windowId, s.display);
            }
        }
        for (int display : displays) lastRefs.put(display, new java.util.ArrayList<>());
        for (Seen s : seen) {
            entryByRef.get(s.ref).sig = s.sig;
            lastRefs.get(s.display).add(s.ref);
        }
        seen.clear();
    }

    /** Adds what one element says of itself to b, and tells whether that included any words. */
    private static boolean own(JSONObject o, StringBuilder b) {
        if (b == null) return false;
        String text = o.optString("text"), desc = o.optString("desc");
        b.append(o.optString("role")).append('|').append(text).append('|').append(desc).append('|').append(o.optString("id"));
        return !text.isEmpty() || !desc.isEmpty();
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

    void clearCache() {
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
        // Agents copy labels from what a read showed them: with runs of spaces and line breaks made one space, and
        // long ones cut off with "…". Compare the same way, and take a cut-off label as the start of one.
        String wanted = squash(label);
        boolean cut = wanted.endsWith("…");
        if (cut) wanted = wanted.substring(0, wanted.length() - 1).trim();
        String[] parts = wanted.split(" \\| ");
        String firstPart = parts.length > 1 ? parts[0].trim() : null;
        long start = SystemClock.uptimeMillis();
        while (true) {
            JSONObject screen = observe(display);
            searched = screen;
            int best = -1;
            int bestScore = 0;
            String bestLabel = null;
            // Rows whose first text is the first part of a joined label, when that is all that told them apart.
            List<Integer> sameStart = new java.util.ArrayList<>();
            // Labels that only contain the wanted words, for telling a single near match from a guess among several.
            java.util.Set<String> near = new java.util.LinkedHashSet<>();
            JSONArray windows = screen.getJSONArray("windows");
            for (int i = 0; i < windows.length(); i++) {
                JSONArray nodes = windows.getJSONObject(i).getJSONArray("nodes");
                // Whether the elements above the current one, by depth, can be tapped.
                boolean[] tappable = new boolean[64];
                for (int j = 0; j < nodes.length(); j++) {
                    JSONObject n = nodes.getJSONObject(j);
                    int depth = Math.min(n.optInt("depth"), tappable.length - 1);
                    boolean inTappable = false;
                    for (int d = 0; d < depth; d++) inTappable |= tappable[d];
                    tappable[depth] = n.optString("flags", "").contains("c");
                    for (int d = depth + 1; d < tappable.length; d++) tappable[d] = false;
                    int score = 0;
                    String matched = null;
                    for (String key : new String[] {"text", "desc", "hint"}) {
                        String v = squash(n.optString(key, ""));
                        if (v.isEmpty()) continue;
                        int was = score;
                        // An exact match always beats a partial one: "Search" must not pick "Voice search".
                        if (v.equals(wanted)) score = Math.max(score, 30);
                        // A row is shown as its texts joined ("Screen mode | Vivid"): its first text names it.
                        else if (firstPart != null && v.equals(firstPart)) {
                            // The texts that follow it are the rest of the row: "Remove | Alice" is the row that
                            // goes on with Alice, not the first row that starts with Remove.
                            boolean wholeRow = true;
                            for (int k = 1; k < parts.length && wholeRow; k++) {
                                JSONObject next = j + k < nodes.length() ? nodes.getJSONObject(j + k) : null;
                                String nv = next == null ? "" : squash(next.optString("text", next.optString("desc", "")));
                                wholeRow = nv.equals(parts[k].trim()) || (k == parts.length - 1 && cut && nv.startsWith(parts[k].trim()));
                            }
                            // A row that reads as asked is as good as an exact match. One that only starts that
                            // way stays below it whatever else speaks for it.
                            score = Math.max(score, wholeRow ? 30 : 26);
                            if (!wholeRow) sameStart.add(n.getInt("ref"));
                        }
                        else if (cut && wanted.length() >= 20 && v.startsWith(wanted)) score = Math.max(score, 25);
                        else if (v.equalsIgnoreCase(wanted)) score = Math.max(score, 20);
                        else if (v.toLowerCase().contains(wanted.toLowerCase())) {
                            score = Math.max(score, 10);
                            near.add(v.length() > 60 ? v.substring(0, 60) + "…" : v);
                        }
                        if (score > was) matched = v;
                    }
                    if (score == 0) continue;
                    String flags = n.optString("flags", "");
                    // Something that takes the action beats plain text with the same words, and so does the text of
                    // a button over a heading: the word "Lap" on the Lap button, not the "Lap" above the lap times.
                    if (flags.contains("c") || flags.contains("e")) score += 3;
                    else if (inTappable) score += 2;
                    if (score > bestScore) {
                        bestScore = score;
                        best = n.getInt("ref");
                        bestLabel = matched;
                    }
                }
            }
            if (best >= 0 && bestScore < 20 && near.size() > 1) {
                // Nothing is called exactly that, and several things contain it: "Delete" must not end up on
                // "Delete all". Naming them lets the agent pick one.
                StringBuilder names = new StringBuilder();
                int shown = 0;
                for (String v : near) {
                    if (shown++ == 5) break;
                    names.append(names.length() == 0 ? "" : ", ").append('"').append(v).append('"');
                }
                throw new RpcError("label_ambiguous", "nothing is labeled exactly \"" + label + "\", and " + near.size()
                        + " elements contain it: " + names + ". Use the full label or a ref");
            }
            if (best >= 0 && sameStart.size() > 1 && sameStart.contains(best)) {
                // Several rows start with those words and none goes on the way the label does. Picking the first
                // could act on another row than the one meant.
                StringBuilder refs = new StringBuilder();
                for (int r : sameStart) refs.append(refs.length() == 0 ? "" : ", ").append("@e").append(r);
                throw new RpcError("label_ambiguous", sameStart.size() + " rows start with \"" + firstPart + "\" (" + refs
                        + ") and none reads \"" + label + "\" as a whole. Use the ref of the row you mean");
            }
            if (best >= 0 && bestScore >= 20) return best;
            if (SystemClock.uptimeMillis() - start >= timeoutMs) {
                // One element contains the words and is not called that. It is not tapped on a guess: "Remove"
                // landed on "Remove offline access" both times an agent asked for it. Its ref is one call away.
                if (best >= 0 && bestLabel != null) {
                    String shown = bestLabel.length() > 60 ? bestLabel.substring(0, 60) + "…" : bestLabel;
                    throw new RpcError("label_near", "nothing is labeled exactly \"" + label + "\". The only element containing it is \""
                            + shown + "\" (@e" + best + "): use its ref if that is what you mean");
                }
                throw new RpcError("label_not_found", "nothing labeled \"" + label + "\" is on screen");
            }
            events.settle(display, events.now(), 150, 300, 600);
        }
    }

    /** The screen the last label search looked at. */
    private volatile JSONObject searched;

    /**
     * What can be tapped on the screen the last label search looked at, by name. A search that scrolled and found
     * nothing uses it to say what it passed: the next call can then name the right one.
     */
    java.util.Set<String> searchedLabels() {
        java.util.Set<String> names = new java.util.LinkedHashSet<>();
        JSONObject screen = searched;
        JSONArray windows = screen == null ? null : screen.optJSONArray("windows");
        if (windows == null) return names;
        for (int i = 0; i < windows.length(); i++) {
            JSONArray nodes = windows.optJSONObject(i).optJSONArray("nodes");
            if (nodes == null) continue;
            boolean[] tappable = new boolean[64];
            for (int j = 0; j < nodes.length(); j++) {
                JSONObject n = nodes.optJSONObject(j);
                int depth = Math.min(n.optInt("depth"), tappable.length - 1);
                boolean inTappable = false;
                for (int d = 0; d < depth; d++) inTappable |= tappable[d];
                tappable[depth] = n.optString("flags", "").contains("c");
                for (int d = depth + 1; d < tappable.length; d++) tappable[d] = false;
                if (!tappable[depth] && !inTappable) continue;
                String v = squash(n.optString("text", ""));
                if (v.isEmpty()) v = squash(n.optString("desc", ""));
                if (!v.isEmpty()) names.add(v.length() > 40 ? v.substring(0, 40) + "…" : v);
            }
        }
        return names;
    }

    /** Text with every run of whitespace (also no-break and thin spaces) made one space, and trimmed. */
    private static String squash(String s) {
        return s.replaceAll("[\\s\\u00a0\\u2000-\\u200b\\u202f\\u3000\\ufeff]+", " ").trim();
    }

    // ------------------------------------------------------------------ actions on refs

    /** Resolves a ref to a live node. Throws when the node is gone from the screen. */
    AccessibilityNodeInfo node(int ref) throws RpcError {
        Entry e = entryByRef.get(ref);
        if (e == null) throw new RpcError("unknown_ref", "@e" + ref + " was never shown. Call observe first");
        if (e.node == null || !e.node.refresh() || !e.node.isVisibleToUser()) {
            throw new RpcError("stale_ref", "@e" + ref + " is no longer on screen");
        }
        // An app that went to the owner's screen keeps its elements alive, and an action on one of them would
        // happen in front of the owner, in the app they are using.
        String pkg = str(e.node.getPackageName());
        // The owner's screen has just shown this app, and whether it left the agent screen is being looked up.
        for (int i = 0; i < 40 && e.display != 0 && ownerLookup.contains(pkg); i++) SystemClock.sleep(25);
        if (e.display != 0 && movedToOwner.contains(pkg)) {
            throw new RpcError("with_owner", "@e" + ref + " belongs to " + pkg + ", which is on the owner's screen now. "
                    + "Opening the app again brings it back to the agent screen");
        }
        return e.node;
    }

    int displayOf(int ref) {
        Entry e = entryByRef.get(ref);
        return e == null ? -1 : e.display;
    }

    /** Every node of a display as Android gives it, kept or not, one per line: for debugging what a read leaves out. */
    String rawTree(int display) {
        clearCache();
        StringBuilder b = new StringBuilder();
        List<AccessibilityWindowInfo> windows = ua.getWindowsOnAllDisplays().get(display);
        if (windows == null) return "";
        for (AccessibilityWindowInfo w : windows) {
            AccessibilityNodeInfo root = w.getRoot();
            if (root != null) rawTree(root, 0, b);
        }
        return b.toString();
    }

    private static void rawTree(AccessibilityNodeInfo n, int depth, StringBuilder b) {
        for (int i = 0; i < depth; i++) b.append(' ');
        Rect r = new Rect();
        n.getBoundsInScreen(r);
        b.append(role(n)).append(" web=").append(webRole(n)).append(" text=").append(n.getText()).append(" desc=").append(n.getContentDescription())
                .append(" visible=").append(n.isVisibleToUser()).append(" checkable=").append(n.isCheckable()).append(" checked=").append(n.isChecked())
                .append(" ").append(r.toShortString()).append('\n');
        for (int i = 0; i < n.getChildCount(); i++) {
            AccessibilityNodeInfo c = n.getChild(i);
            if (c != null) rawTree(c, depth + 1, b);
        }
    }

    /** Performs the "done" action (search, go, send) of the focused text field of a display. False if there is none. */
    boolean imeEnter(int display) {
        try {
            AccessibilityNodeInfo field = node(focusedField(display));
            return field.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.getId());
        } catch (Throwable t) {
            return false;
        }
    }

    /** Taps the middle of an element with a real touch, when the phone and the element allow it. */
    boolean touch(AccessibilityNodeInfo n, int display) {
        try {
            Rect r = new Rect();
            n.getBoundsInScreen(r);
            if (r.isEmpty() && webRole(n) != null) r = showOnScreen(n);
            if (r.isEmpty() || Displays.keyguardLocked() || guard.topWindowAt(display, r.centerX(), r.centerY()) != n.getWindowId()) return false;
            guard.checkPoint(display, r.centerX(), r.centerY());
            input.tap(r.centerX(), r.centerY(), display);
            if (webRole(n) != null) input.tappedWeb(display);
            SystemClock.sleep(200);
            n.refresh();
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    /** The point in the middle of an element, brought into view first when it is part of a web page. */
    int[] center(int ref) throws RpcError {
        AccessibilityNodeInfo n = node(ref);
        Rect r = new Rect();
        n.getBoundsInScreen(r);
        if (r.isEmpty() && webRole(n) != null) r = showOnScreen(n);
        if (r.isEmpty()) throw new RpcError("off_screen", "@e" + ref + " is not in view. Scroll to it first");
        return new int[] {r.centerX(), r.centerY()};
    }

    /**
     * When the last click went in as a touch. Bringing a web element into view comes before it and makes events
     * of its own, so settling has to count from here.
     */
    volatile long actedAt;
    /** Whether the last click was on an element of a web page. */
    volatile boolean actedOnWeb;

    /** Clicks a node, or its nearest clickable ancestor. Falls back to a tap on its center. */
    String click(int ref, boolean longClick) throws Exception {
        AccessibilityNodeInfo n = node(ref);
        AccessibilityNodeInfo target = n;
        while (target != null) {
            Guard.checkBrowserMenuItem(displayOf(ref), target);
            if (longClick ? target.isLongClickable() : target.isClickable()) break;
            target = target.getParent();
        }
        AccessibilityNodeInfo checked = target != null ? target : n;
        Policy.checkTap(str(checked.getPackageName()), Guard.labelOf(checked, n), Guard.windowTexts(checked));
        Rect r = new Rect();
        n.getBoundsInScreen(r);
        // Two cases go in as a real touch when they can. A long press: some apps finish their selection mode only
        // when the finger lifts (Samsung Clock shows its Delete bar then), which the accessibility action never
        // does. And anything in a web page: Chrome accepts the click action on a link and then does not follow it.
        // Touches are dropped while the phone is locked, so then the action is what is left.
        boolean web = webRole(n) != null;
        actedOnWeb = web;
        if (web && r.isEmpty()) r = showOnScreen(n);
        if ((longClick || web) && !r.isEmpty() && n.isVisibleToUser() && !Displays.keyguardLocked()
                && guard.topWindowAt(displayOf(ref), r.centerX(), r.centerY()) == n.getWindowId()) {
            guard.checkPoint(displayOf(ref), r.centerX(), r.centerY());
            actedAt = SystemClock.uptimeMillis();
            try {
                input.press(r.centerX(), r.centerY(), displayOf(ref), longClick ? 700 : 40);
                if (web && !longClick) input.tappedWeb(displayOf(ref));
                return "touch";
            } catch (RpcError e) {
                // The touch was not taken (a secure window refuses injected input). Fall through to the action.
                if (!"input_failed".equals(e.code)) throw e;
            }
        }
        if (web && !longClick) {
            // No touch is possible (a locked phone). A link still says where it leads, so the caller can open that.
            for (AccessibilityNodeInfo link = n; link != null; link = link.getParent()) {
                Bundle extras = link.getExtras();
                CharSequence url = extras == null ? null : extras.getCharSequence("AccessibilityNodeInfo.targetUrl");
                if (url != null && url.toString().startsWith("http")) return "url:" + url;
                if (link.equals(target)) break;
            }
        }
        if (target != null && target.performAction(longClick ? AccessibilityNodeInfo.ACTION_LONG_CLICK : AccessibilityNodeInfo.ACTION_CLICK)) {
            // Web pages often ignore the action, and there was no way to touch: the caller is told.
            return web ? "web_action" : "accessibility";
        }
        // Neither a touch nor the action worked: a plain tap where the element is. Whatever is at that point now
        // gets it, so that is what the checks look at.
        if (r.isEmpty()) throw new RpcError("action_failed", "@e" + ref + " did not take the action, and it has no place on screen to tap");
        guard.checkPoint(displayOf(ref), r.centerX(), r.centerY());
        if (longClick) input.press(r.centerX(), r.centerY(), displayOf(ref), 700);
        else input.tap(r.centerX(), r.centerY(), displayOf(ref));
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

    /** Registers the focused text field of a display and returns its ref, for typing without naming a field. */
    /** Whether the field that has the keyboard's attention is a password field. Keys must not reach it. */
    boolean passwordFocused(int display) throws RpcError, JSONException {
        JSONArray windows = observe(display).getJSONArray("windows");
        for (int i = 0; i < windows.length(); i++) {
            JSONArray nodes = windows.getJSONObject(i).getJSONArray("nodes");
            for (int j = 0; j < nodes.length(); j++) {
                String flags = nodes.getJSONObject(j).optString("flags", "");
                if (flags.contains("p") && flags.contains("f")) return true;
            }
        }
        return false;
    }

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
}
