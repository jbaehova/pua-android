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

    /** Which element has which ref. */
    private final RefBook refs = new RefBook();
    private final Map<Integer, Entry> entryByRef = new HashMap<>();

    /** The ref the next new element will get: anything at or above it was not on a screen before. */
    int refMark() {
        return refs.mark();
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

    /** Where a ref leads. */
    private static final class Entry {
        /** The element, or null once its view shows something else. */
        AccessibilityNodeInfo node;
        int display;
        int windowId;
        /** The list row the element is in and the list itself, or null. */
        AccessibilityNodeInfo row;
        AccessibilityNodeInfo list;
    }

    /** A row of a list while a screen is read. */
    private static final class RowAt {
        RefBook.Row row;
        AccessibilityNodeInfo node;
        AccessibilityNodeInfo list;
    }

    /** One element of the read in progress. */
    private static final class Seen {
        JSONObject o;
        AccessibilityNodeInfo node;
        RowAt at;
        RefBook.Element element;
    }

    private final List<Seen> seen = new java.util.ArrayList<>();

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
                    visited += walk(root, w.getId(), displayId, 0, nodes, 0, null);
                }
                win.put("nodes", nodes);
                windows.put(win);
            }
        }
        giveRefs();
        JSONObject screen = new JSONObject().put("windows", windows).put("visited", visited);
        if (!withOwner.isEmpty()) screen.put("withOwner", new JSONArray(withOwner));
        return screen;
    }

    /** hidden counts the ancestors right above n that said they were not visible. at is the list row n is in, or null. */
    private int walk(AccessibilityNodeInfo n, int windowId, int display, int depth, JSONArray out, int hidden, RowAt at) throws JSONException {
        int visited = 1;
        if (!n.isVisibleToUser()) {
            // Some containers say they are not visible while what they hold is: the holder Compose wraps classic
            // views in does (the Play Store's "About this app" is one such screen). So look a little below a hidden
            // element before giving up on it. Content that really is hidden says so itself.
            if (hidden >= 2) return visited;
            for (int i = 0; i < n.getChildCount(); i++) {
                AccessibilityNodeInfo c = n.getChild(i);
                if (c != null) visited += walk(c, windowId, display, depth, out, hidden + 1, at);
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
            JSONObject o = describe(n, windowId, display, depth, at);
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
        boolean list = isList(n);
        for (int i = 0; i < n.getChildCount(); i++) {
            AccessibilityNodeInfo c = n.getChild(i);
            if (c == null) continue;
            RowAt in = at;
            if (list) {
                in = new RowAt();
                in.row = new RefBook.Row(viewKey(c), viewKey(n), place(c, n), at == null ? null : at.row);
                in.node = c;
                in.list = n;
            }
            visited += walk(c, windowId, display, childDepth, out, 0, in);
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

    /** Whether an element is a list that reuses the views of its rows. */
    private static boolean isList(AccessibilityNodeInfo n) {
        String cls = role(n);
        return cls.endsWith("RecyclerView") || cls.endsWith("ListView") || cls.endsWith("GridView");
    }

    /** Where a row is in its list and how long the list is, or null when the list does not tell. */
    private static String place(AccessibilityNodeInfo row, AccessibilityNodeInfo list) {
        AccessibilityNodeInfo.CollectionItemInfo item = row.getCollectionItemInfo();
        AccessibilityNodeInfo.CollectionInfo all = list.getCollectionInfo();
        if (item == null || all == null) return null;
        return item.getRowIndex() + "," + item.getColumnIndex() + " of " + all.getRowCount() + "," + all.getColumnCount();
    }

    /** What a row says right now, in the order and with the limits of a read. */
    private static void rowLabels(AccessibilityNodeInfo n, int hidden, List<String> out) {
        if (out.size() >= RefBook.MAX_ROW_LABELS) return;
        boolean visible = n.isVisibleToUser();
        if (!visible && hidden >= 2) return;
        if (visible) for (String label : labels(n)) if (out.size() < RefBook.MAX_ROW_LABELS) out.add(label);
        for (int i = 0; i < n.getChildCount(); i++) {
            AccessibilityNodeInfo c = n.getChild(i);
            if (c != null) rowLabels(c, visible ? 0 : hidden + 1, out);
        }
    }

    /** What an element says by itself: its text and its description. */
    private static List<String> labels(AccessibilityNodeInfo n) {
        List<String> out = new java.util.ArrayList<>(2);
        if (nonEmpty(n.getText()) && !n.isShowingHintText()) out.add(Policy.mask(n.getText().toString()));
        if (nonEmpty(n.getContentDescription())) out.add(Policy.mask(n.getContentDescription().toString()));
        return out;
    }

    private JSONObject describe(AccessibilityNodeInfo n, int windowId, int display, int depth, RowAt at) throws JSONException {
        JSONObject o = new JSONObject().put("depth", depth).put("role", role(n));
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
        s.at = at;
        String text = o.optString("text"), desc = o.optString("desc");
        if (at != null) for (String label : labels(n)) at.row.add(label);
        s.element = new RefBook.Element(viewKey(n), windowId, display, depth,
                role(n) + '|' + text + '|' + desc + '|' + o.optString("id"), !text.isEmpty() || !desc.isEmpty(), at == null ? null : at.row);
        seen.add(s);
        return o;
    }

    /** Names the view behind an element. A view keeps its name for as long as it lives. */
    private static String viewKey(AccessibilityNodeInfo n) {
        return n.getWindowId() + "/" + nodeId(n);
    }

    /** Gives the elements of a read their refs, once all of them are known. */
    private void giveRefs() throws JSONException {
        List<RefBook.Element> read = new java.util.ArrayList<>(seen.size());
        for (Seen s : seen) read.add(s.element);
        for (int ref : refs.assign(read)) entryByRef.get(ref).node = null;
        for (Seen s : seen) {
            s.o.put("ref", s.element.ref);
            Entry e = entryByRef.computeIfAbsent(s.element.ref, k -> new Entry());
            e.node = s.node;
            e.windowId = s.element.window;
            e.display = s.element.display;
            e.row = s.at == null ? null : s.at.node;
            e.list = s.at == null ? null : s.at.list;
        }
        seen.clear();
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
     * Finds an element by its visible text, description or hint, waiting up to timeoutMs for it to appear. Never
     * guesses between elements that the label fits equally well (see LabelSearch). typing: it is to take text.
     */
    int findByLabel(int display, String label, long timeoutMs, boolean typing) throws Exception {
        long start = SystemClock.uptimeMillis();
        while (true) {
            JSONObject screen = observe(display);
            searched = screen;
            LabelSearch found = new LabelSearch(items(screen), label, typing);
            long waited = SystemClock.uptimeMillis() - start;
            if (found.best != null && found.score < LabelSearch.CALLED && found.near.size() > 1) {
                // Nothing is called exactly that, and several things contain it: "Delete" must not end up on
                // "Delete all". Naming them lets the agent pick one.
                StringBuilder names = new StringBuilder();
                int shown = 0;
                for (String v : found.near) {
                    if (shown++ == 5) break;
                    names.append(names.length() == 0 ? "" : ", ").append('"').append(v).append('"');
                }
                throw new RpcError("label_ambiguous", "nothing is labeled exactly \"" + label + "\", and " + found.near.size()
                        + " elements contain it: " + names + ". Use the full label or a ref");
            }
            if (found.best != null && found.sameStart.size() > 1 && found.sameStart.contains(found.best.ref)) {
                // Several rows start with those words and none goes on the way the label does. Picking the first
                // could act on another row than the one meant.
                StringBuilder names = new StringBuilder();
                for (int r : found.sameStart) names.append(names.length() == 0 ? "" : ", ").append("@e").append(r);
                throw new RpcError("label_ambiguous", found.sameStart.size() + " rows start with \"" + found.firstPart + "\" (" + names
                        + ") and none reads \"" + label + "\" as a whole. Use the ref of the row you mean");
            }
            if (found.equals.size() > 1) {
                // While one screen slides over another, both can be there with the same button. Look again before
                // calling it a question.
                if (waited >= 400) throw new RpcError("label_ambiguous", sameLabel(label, found.equals));
                events.settle(display, events.now(), 150, 300, 400);
                SystemClock.sleep(Math.max(50, 400 - (SystemClock.uptimeMillis() - start)));
                continue;
            }
            if (found.best != null && found.score >= LabelSearch.CALLED) return found.best.ref;
            if (waited >= timeoutMs) {
                // One element contains the words and is not called that. It is not tapped on a guess: "Remove"
                // landed on "Remove offline access" both times an agent asked for it. Its ref is one call away.
                if (found.best != null) {
                    String shown = found.matched.length() > 60 ? found.matched.substring(0, 60) + "…" : found.matched;
                    throw new RpcError("label_near", "nothing is labeled exactly \"" + label + "\". The only element containing it is \""
                            + shown + "\" (@e" + found.best.ref + "): use its ref if that is what you mean");
                }
                throw new RpcError("label_not_found", "nothing labeled \"" + label + "\" is on screen");
            }
            events.settle(display, events.now(), 150, 300, 600);
        }
    }

    /** The elements of a read, the way LabelSearch takes them. */
    private List<LabelSearch.Item> items(JSONObject screen) throws JSONException {
        List<LabelSearch.Item> out = new java.util.ArrayList<>();
        JSONArray windows = screen.getJSONArray("windows");
        for (int i = 0; i < windows.length(); i++) {
            JSONArray nodes = windows.getJSONObject(i).getJSONArray("nodes");
            for (int j = 0; j < nodes.length(); j++) {
                JSONObject n = nodes.getJSONObject(j);
                LabelSearch.Item item = new LabelSearch.Item();
                item.ref = n.getInt("ref");
                item.window = i;
                item.depth = n.optInt("depth");
                item.text = n.optString("text", "");
                item.desc = n.optString("desc", "");
                item.hint = n.optString("hint", "");
                item.flags = n.optString("flags", "");
                item.inView = n.optInt("w") > 0 && n.optInt("h") > 0;
                if (n.optBoolean("web")) item.url = linkOf(entryByRef.get(item.ref).node);
                out.add(item);
            }
        }
        return out;
    }

    /** Where a link of a web page leads, or null. */
    private static String linkOf(AccessibilityNodeInfo n) {
        Bundle extras = n == null ? null : n.getExtras();
        CharSequence url = extras == null ? null : extras.getCharSequence("AccessibilityNodeInfo.targetUrl");
        return url == null || url.length() == 0 ? null : url.toString();
    }

    /** Says which elements share a label, each with what stands beside it, so that the agent can pick one. */
    private String sameLabel(String label, List<LabelSearch.Item> equals) {
        StringBuilder names = new StringBuilder();
        for (int i = 0; i < equals.size() && i < 8; i++) {
            LabelSearch.Item item = equals.get(i);
            names.append(i == 0 ? "" : ", ").append("@e").append(item.ref);
            String beside = beside(item, equals);
            if (!beside.isEmpty()) names.append(" (").append(beside).append(')');
        }
        if (equals.size() > 8) names.append(" and ").append(equals.size() - 8).append(" more");
        return equals.size() + " elements are labeled \"" + label + "\": " + names + ". Nothing was done. Use the ref of the one you mean";
    }

    /**
     * What tells one of several equal elements from the others: the first words of the largest part of the screen
     * that holds it and none of the others, or else where it is.
     */
    private String beside(LabelSearch.Item item, List<LabelSearch.Item> equals) {
        java.util.Set<AccessibilityNodeInfo> others = new java.util.HashSet<>();
        for (LabelSearch.Item other : equals) if (other.ref != item.ref) others.add(entryByRef.get(other.ref).node);
        AccessibilityNodeInfo self = entryByRef.get(item.ref).node;
        java.util.Set<String> words = new java.util.LinkedHashSet<>();
        for (AccessibilityNodeInfo part = self; part != null; part = part.getParent()) {
            java.util.Set<String> here = new java.util.LinkedHashSet<>();
            if (!collectBeside(part, others, here, new int[] {0})) break;
            words = here;
        }
        for (String own : labels(self)) words.remove(LabelSearch.squash(own));
        StringBuilder out = new StringBuilder();
        int shown = 0;
        for (String w : words) {
            if (shown++ == 2) break;
            out.append(out.length() == 0 ? "" : " | ").append(w.length() > 40 ? w.substring(0, 40) + "…" : w);
        }
        if (out.length() > 0) return out.toString();
        Rect r = new Rect();
        self.getBoundsInScreen(r);
        return "at " + r.centerX() + "," + r.centerY();
    }

    /** Collects what a part of the screen says. False when one of the others is in it, or when it is too large to be a row. */
    private static boolean collectBeside(AccessibilityNodeInfo n, java.util.Set<AccessibilityNodeInfo> others, java.util.Set<String> out, int[] count) {
        if (others.contains(n) || ++count[0] > 60) return false;
        if (n.isVisibleToUser()) for (String label : labels(n)) out.add(LabelSearch.squash(label));
        for (int i = 0; i < n.getChildCount(); i++) {
            AccessibilityNodeInfo c = n.getChild(i);
            if (c != null && !collectBeside(c, others, out, count)) return false;
        }
        return true;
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
                String v = LabelSearch.squash(n.optString("text", ""));
                if (v.isEmpty()) v = LabelSearch.squash(n.optString("desc", ""));
                if (!v.isEmpty()) names.add(v.length() > 40 ? v.substring(0, 40) + "…" : v);
            }
        }
        return names;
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

    /**
     * Makes sure that a ref still stands for what the agent was shown, right before it is acted on. A list can
     * have moved since the last read, because the owner's data changed or something was still loading, and its
     * views show other rows then. The screen is read again in that case, which takes the ref along to where its
     * row is now, or tells that the row is gone.
     */
    void confirm(int ref) throws RpcError, JSONException {
        Entry e = entryByRef.get(ref);
        if (e == null || e.node == null || e.row == null) return;
        RefBook.Row was = refs.rowOf(ref);
        if (was == null || was.identity == null) return;
        clearCache();
        if (e.row.refresh() && e.list.refresh() && java.util.Objects.equals(was.where, place(e.row, e.list))) {
            List<String> now = new java.util.ArrayList<>();
            rowLabels(e.row, 0, now);
            if (now.equals(was.labels)) return;
        }
        observe(e.display);
        e = entryByRef.get(ref);
        if (e.node == null) {
            throw new RpcError("stale_ref", "@e" + ref + " was in the row \"" + was.identity + "\", and the list has changed since: "
                    + "that row is no longer where it was. Nothing was done");
        }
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
