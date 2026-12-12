package dev.pua.server;

import android.os.Build;
import android.util.Base64;
import android.view.KeyEvent;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The methods the host can call. Every method that changes the screen waits for the UI to settle and returns the
 * new screen of the display it acted on, so the agent does not need a separate read.
 */
final class Rpc {

    // Settle thresholds. The config method changes them for experiments.
    private long QUIET_MS = 150;
    private long TRANSITION_QUIET_MS = 300;
    private long FIRST_EVENT_MS = 300;
    private long STEP_QUIET_MS = 150;
    private long STEP_FIRST_EVENT_MS = 250;
    private static final long LABEL_TIMEOUT_MS = 3000;
    private static final int MAX_STEPS = 30;
    private static final int MAX_FIND_SCROLLS = 12;
    /** How many of the elements a failed search scrolled past it names. */
    private static final int MAX_PASSED_NAMES = 12;
    private static final long SETTLE_TIMEOUT_MS = 3000;
    // Chrome hands over what changed on a page in batches, a few hundred milliseconds after the fact.
    private static final java.util.Set<String> BROWSERS = new java.util.HashSet<>(java.util.Arrays.asList(
            "com.android.chrome", "com.sec.android.app.sbrowser", "org.mozilla.firefox", "com.microsoft.emmx",
            "com.brave.browser", "com.naver.whale", "com.opera.browser", "com.duckduckgo.mobile.android"));
    private static final long LOADING_WAIT_MS = 3000;
    /** A screen with no more elements than this, right after an app was opened, is taken for its splash. */
    private static final int SPLASH_ELEMENTS = 1;
    private static final long WEB_QUIET_MS = 450;
    private static final long WEB_FIRST_EVENT_MS = 600;
    private static final long OPEN_TIMEOUT_MS = 6000;

    private static final Map<String, Integer> KEYS = new HashMap<>();

    static {
        KEYS.put("back", KeyEvent.KEYCODE_BACK);
        KEYS.put("home", KeyEvent.KEYCODE_HOME);
        KEYS.put("enter", KeyEvent.KEYCODE_ENTER);
        KEYS.put("delete", KeyEvent.KEYCODE_DEL);
        KEYS.put("backspace", KeyEvent.KEYCODE_DEL);
        KEYS.put("tab", KeyEvent.KEYCODE_TAB);
        KEYS.put("escape", KeyEvent.KEYCODE_ESCAPE);
        KEYS.put("search", KeyEvent.KEYCODE_SEARCH);
        KEYS.put("menu", KeyEvent.KEYCODE_MENU);
        KEYS.put("recents", KeyEvent.KEYCODE_APP_SWITCH);
        KEYS.put("volume_up", KeyEvent.KEYCODE_VOLUME_UP);
        KEYS.put("volume_down", KeyEvent.KEYCODE_VOLUME_DOWN);
        KEYS.put("dpad_up", KeyEvent.KEYCODE_DPAD_UP);
        KEYS.put("dpad_down", KeyEvent.KEYCODE_DPAD_DOWN);
        KEYS.put("dpad_left", KeyEvent.KEYCODE_DPAD_LEFT);
        KEYS.put("dpad_right", KeyEvent.KEYCODE_DPAD_RIGHT);
        KEYS.put("space", KeyEvent.KEYCODE_SPACE);
        KEYS.put("page_up", KeyEvent.KEYCODE_PAGE_UP);
        KEYS.put("page_down", KeyEvent.KEYCODE_PAGE_DOWN);
        // The keyboard's Home and End: the top and the end of a web page, or of the line in a text field. Not
        // "home", which is the phone's home button.
        KEYS.put("page_top", KeyEvent.KEYCODE_MOVE_HOME);
        KEYS.put("page_end", KeyEvent.KEYCODE_MOVE_END);
        KEYS.put("move_home", KeyEvent.KEYCODE_MOVE_HOME);
        KEYS.put("move_end", KeyEvent.KEYCODE_MOVE_END);
    }

    private final Automation automation;
    private final Displays displays;
    private final Server server;
    private int[] mainSize;

    final Power power;

    Rpc(Automation automation, Displays displays, Server server) {
        this.automation = automation;
        this.displays = displays;
        this.server = server;
        this.power = new Power(automation.input);
    }

    /** Requests that read or act on a screen, and so need the phone's screen to be on. */
    private static final java.util.Set<String> NEEDS_SCREEN = new java.util.HashSet<>(java.util.Arrays.asList(
            "observe", "act", "tap", "double_tap", "pinch", "swipe", "scroll", "key", "open", "wait", "batch", "screenshot"));

    Object call(String method, JSONObject p) throws Exception {
        boolean woke = NEEDS_SCREEN.contains(method) && !(paused && ACTIONS.contains(method)) && power.ensureAwake();
        Object result = dispatch(method, p);
        // Say so once the phone had to be woken: its screen is on now, which the owner may notice.
        if (woke && result instanceof JSONObject) ((JSONObject) result).put("wokePhone", true);
        return result;
    }

    /** What an action did: the display it acted on, when it started, and details for the agent. */
    private static final class Done {
        final int display;
        long since;
        final JSONObject info = new JSONObject();
        long timeoutMs = SETTLE_TIMEOUT_MS;
        /** A web page reports a change some time after it happened, so actions on one wait longer for quiet. */
        boolean web;
        /** A link into an app (a search, a place) shows its window first and its results a moment later. */
        boolean loading;
        /** Set for open: the app may still be starting when its window is there. */
        boolean opened;
        /** The element a tap went to, and the ref mark from before it (see Automation.refMark). 0 when not a tap. */
        int tapped;
        int refMark;

        Done(int display, long since) {
            this.display = display;
            this.since = since;
        }
    }

    /** Set by the owner with "pause". While it is set the agent can read screens but not act. */
    private volatile boolean paused;

    /** The owner's pause, taken at once: it does not wait for the request that is running. */
    void pauseNow() {
        paused = true;
    }

    private static final java.util.Set<String> ACTIONS = new java.util.HashSet<>(java.util.Arrays.asList(
            "act", "tap", "double_tap", "pinch", "swipe", "scroll", "key", "open", "wait", "batch", "handoff"));

    private Object dispatch(String method, JSONObject p) throws Exception {
        if (paused && ACTIONS.contains(method)) {
            throw new RpcError("paused", "the owner paused the agent. Do nothing on the phone until the owner resumes it; tell the owner you are waiting");
        }
        switch (method) {
            case "pause":
                paused = true;
                return new JSONObject().put("paused", true);
            case "resume":
                paused = false;
                return new JSONObject().put("paused", false);
            case "handoff": {
                String pkg = displays.handoff();
                return new JSONObject().put("package", pkg);
            }
            case "hello":
                return hello();
            case "observe":
                return observe(p);
            case "act":
            case "tap":
            case "double_tap":
            case "pinch":
            case "swipe":
            case "scroll":
            case "key":
            case "open":
            case "wait":
                return finish(perform(method, p));
            case "batch":
                return batch(p);
            case "apps":
                return new JSONObject().put("apps", displays.targets.apps());
            case "screenshot": {
                int d = display(p, true);
                String blocked = automation.blockedOn(d);
                if (blocked != null) {
                    throw new RpcError("blocked_app", blocked + " is on that screen and is blocked for agents, so no screenshot is taken");
                }
                int maxWidth = p.optInt("maxWidth", 720);
                byte[] jpeg = displays.screenshot(d, maxWidth, p.optInt("quality", 70));
                int[] size = mainSize();
                int shotWidth = Math.min(maxWidth, size[0]);
                return new JSONObject().put("display", d).put("jpeg", Base64.encodeToString(jpeg, Base64.NO_WRAP))
                        .put("screenWidth", size[0]).put("screenHeight", size[1])
                        .put("width", shotWidth).put("height", Math.round(size[1] * (shotWidth / (float) size[0])));
            }
            case "clipboard_probe": {
                String problem = Clipboards.probe();
                return new JSONObject().put("readable", problem == null).put("problem", problem == null ? JSONObject.NULL : problem);
            }
            case "display":
                return displayInfo(p);
            case "debug_events":
                return automation.events.recentEvents(p.optLong("ms", 5000));
            case "debug_node": {
                // Everything Android says about one element, for finding where an app keeps a label.
                android.view.accessibility.AccessibilityNodeInfo n = automation.node(parseRef(p.get("ref")));
                JSONObject extras = new JSONObject();
                if (n.getExtras() != null) for (String k : n.getExtras().keySet()) extras.put(k, String.valueOf(n.getExtras().get(k)));
                return new JSONObject().put("node", n.toString()).put("extras", extras)
                        .put("state", String.valueOf(n.getStateDescription())).put("tooltip", String.valueOf(n.getTooltipText()));
            }
            case "debug_scrollables":
                return new JSONObject().put("candidates", automation.scroller.describeCandidates(display(p, true)));
            case "debug_tree":
                return new JSONObject().put("tree", automation.rawTree(display(p, true)));
            case "debug_borrow":
                displays.markBorrowed(p.getInt("task"));
                return new JSONObject().put("ok", true);
            case "hit":
                return automation.guard.hitInfo(display(p, true), p.getInt("x"), p.getInt("y"));
            case "policy":
                Policy.set(p);
                return new JSONObject().put("ok", true);
            case "config": {
                Displays.assumeLocked = p.optBoolean("assumeLocked", Displays.assumeLocked);
                QUIET_MS = p.optLong("quietMs", QUIET_MS);
                TRANSITION_QUIET_MS = p.optLong("transitionQuietMs", TRANSITION_QUIET_MS);
                FIRST_EVENT_MS = p.optLong("firstEventMs", FIRST_EVENT_MS);
                STEP_QUIET_MS = p.optLong("stepQuietMs", STEP_QUIET_MS);
                STEP_FIRST_EVENT_MS = p.optLong("stepFirstEventMs", STEP_FIRST_EVENT_MS);
                return new JSONObject().put("quietMs", QUIET_MS).put("transitionQuietMs", TRANSITION_QUIET_MS).put("firstEventMs", FIRST_EVENT_MS)
                        .put("stepQuietMs", STEP_QUIET_MS).put("stepFirstEventMs", STEP_FIRST_EVENT_MS);
            }
            case "shutdown": {
                // An agent's session that ends leaves the server to the others that still use it: two agents
                // can share one phone, and the first to finish must not take the screen from under the second.
                // The owner's stop command does not ask, and ends it for everyone.
                if (p.optBoolean("ifAlone", false) && server.clients() > 1) {
                    return new JSONObject().put("ok", false).put("others", server.clients() - 1);
                }
                Thread t = new Thread(() -> {
                    try {
                        Thread.sleep(100);
                    } catch (InterruptedException ignored) {
                    }
                    server.exit("shutdown requested");
                });
                t.start();
                return new JSONObject().put("ok", true);
            }
            default:
                throw new RpcError("unknown_method", "unknown method " + method);
        }
    }

    private JSONObject hello() throws Exception {
        int[] size = mainSize();
        return new JSONObject()
                .put("version", Main.VERSION)
                .put("sdk", Build.VERSION.SDK_INT)
                .put("release", Build.VERSION.RELEASE)
                .put("model", Build.MODEL)
                .put("manufacturer", Build.MANUFACTURER)
                .put("width", size[0]).put("height", size[1]).put("dpi", size[2])
                .put("agentDisplay", displays.agentId())
                .put("startedAt", Main.STARTED_AT)
                .put("build", Main.build)
                .put("paused", paused);
    }

    /** Settles after an action and returns the new screen with the action's details. */
    private JSONObject finish(Done d) throws Exception {
        if (d.loading) {
            // Settle on the window, then keep settling for as long as more keeps arriving (a splash, then a page,
            // then its results), until nothing has come for 800 ms or four seconds have passed.
            automation.events.settle(d.display, d.since, QUIET_MS, TRANSITION_QUIET_MS, FIRST_EVENT_MS, d.timeoutMs);
            long begun = automation.events.now();
            while (automation.events.now() - begun < 4000) {
                long waited = automation.events.settle(d.display, automation.events.now(), TRANSITION_QUIET_MS, TRANSITION_QUIET_MS, 800, SETTLE_TIMEOUT_MS);
                if (waited >= 800 && !automation.events.since(d.display, automation.events.now() - 800)) break;
            }
            d.since = automation.events.now() - 1;
        }
        JSONObject s = settled(d.display, d.since, d.timeoutMs, d.web);
        if (d.tapped > 0 && d.timeoutMs > 0 && midTransition(s, d.tapped, d.refMark)) {
            // The tapped element is gone and nothing new has come: the screen was read between two states, as a
            // card that opens into an editor is. Give it a moment and read again.
            android.os.SystemClock.sleep(300);
            long extra = automation.events.now();
            JSONObject again = settled(d.display, extra, SETTLE_TIMEOUT_MS, d.web);
            again.put("settledMs", s.optLong("settledMs") + 300 + again.optLong("settledMs"));
            s = again;
        }
        if (d.opened && elements(s) <= SPLASH_ELEMENTS) {
            // An app that has just started shows its window before it has drawn anything (a splash). Reading it now
            // gives an empty screen, so wait for it to fill, but for no more than three seconds in all: some
            // splashes animate without end, and some first screens really are that bare.
            long begun = automation.events.now();
            long budget = 3000;
            while (elements(s) <= SPLASH_ELEMENTS) {
                long left = budget - (automation.events.now() - begun);
                if (left < 200) break;
                automation.events.settle(d.display, automation.events.now(), TRANSITION_QUIET_MS, TRANSITION_QUIET_MS, Math.min(800, left), left);
                left = Math.max(200, budget - (automation.events.now() - begun));
                JSONObject again = settled(d.display, automation.events.now(), Math.min(left, 600), d.web);
                again.put("settledMs", s.optLong("settledMs") + (automation.events.now() - begun));
                s = again;
            }
        }
        if (d.web && d.timeoutMs > 0 && pageNotThereYet(s)) {
            // A tap on a link went to a new page, and the browser shows an empty web view until it has it. Wait
            // for the page the same way an opened link is waited for.
            long begun = automation.events.now();
            automation.waitForWebContent(d.display, 4000, true);
            JSONObject again = settled(d.display, automation.events.now(), SETTLE_TIMEOUT_MS, true);
            again.put("settledMs", s.optLong("settledMs") + (automation.events.now() - begun));
            s = again;
        }
        for (java.util.Iterator<String> it = d.info.keys(); it.hasNext(); ) {
            String k = it.next();
            s.put(k, d.info.get(k));
        }
        return s;
    }

    /** How many elements a read holds, over all its windows. */
    private static int elements(JSONObject screen) {
        JSONArray windows = screen.optJSONArray("windows");
        int count = 0;
        for (int i = 0; windows != null && i < windows.length(); i++) {
            JSONArray nodes = windows.optJSONObject(i).optJSONArray("nodes");
            if (nodes != null) count += nodes.length();
        }
        return count;
    }

    /** Whether a read shows a browser's empty web view and no element of a web page. */
    private static boolean pageNotThereYet(JSONObject screen) {
        JSONArray windows = screen.optJSONArray("windows");
        if (windows == null) return false;
        boolean placeholder = false;
        for (int i = 0; i < windows.length(); i++) {
            JSONArray nodes = windows.optJSONObject(i).optJSONArray("nodes");
            if (nodes == null) continue;
            for (int j = 0; j < nodes.length(); j++) {
                JSONObject n = nodes.optJSONObject(j);
                if (n.optBoolean("web")) return false;
                if ("Web View".equals(n.optString("desc"))) placeholder = true;
            }
        }
        return placeholder;
    }

    /** Whether a read after a tap shows neither the tapped element nor any element that was not there before. */
    private static boolean midTransition(JSONObject screen, int tapped, int refMark) {
        JSONArray windows = screen.optJSONArray("windows");
        if (windows == null) return false;
        for (int i = 0; i < windows.length(); i++) {
            JSONArray nodes = windows.optJSONObject(i).optJSONArray("nodes");
            if (nodes == null) continue;
            for (int j = 0; j < nodes.length(); j++) {
                int ref = nodes.optJSONObject(j).optInt("ref");
                if (ref == tapped || ref >= refMark) return false;
            }
        }
        return true;
    }

    /** Performs one action without reading the screen afterwards. */
    private Done perform(String method, JSONObject p) throws Exception {
        pointsFromRefs(method, p);
        boolean touch = "tap".equals(method) || "double_tap".equals(method) || "pinch".equals(method) || "swipe".equals(method);
        if (touch && Displays.keyguardLocked()) {
            // Android drops injected touches while the phone is locked. Saying so beats a gesture that silently
            // does nothing.
            throw new RpcError("phone_locked", "the phone is locked, and a locked phone takes no touches. Act on elements by ref or label instead (act), or ask the owner to unlock the phone");
        }
        switch (method) {
            case "act":
                return act(p);
            case "tap": {
                int d = display(p, true);
                automation.guard.checkPoint(d, p.getInt("x"), p.getInt("y"));
                Done done = new Done(d, automation.events.now());
                long hold = p.optLong("holdMs", 40);
                if (hold > 40) automation.input.press(p.getInt("x"), p.getInt("y"), d, hold);
                else automation.input.tap(p.getInt("x"), p.getInt("y"), d);
                if (hold <= 40 && automation.webOnScreen()) automation.input.tappedWeb(d);
                return done;
            }
            case "double_tap": {
                int d = display(p, true);
                automation.guard.checkPoint(d, p.getInt("x"), p.getInt("y"));
                Done done = new Done(d, automation.events.now());
                // The first tap can bring something up under the same point (a confirmation), so what is there is
                // checked again before the second one.
                automation.input.tap(p.getInt("x"), p.getInt("y"), d);
                android.os.SystemClock.sleep(40);
                automation.clearCache();
                automation.guard.checkPoint(d, p.getInt("x"), p.getInt("y"));
                automation.input.tap(p.getInt("x"), p.getInt("y"), d);
                return done;
            }
            case "pinch": {
                int d = display(p, true);
                Done done = new Done(d, automation.events.now());
                boolean in = !"out".equals(p.optString("direction", "in"));
                int small = 150;
                int large = 700;
                automation.input.pinch(p.getInt("x"), p.getInt("y"), in ? small : large, in ? large : small, p.optLong("durationMs", 400), d);
                return done;
            }
            case "swipe": {
                int d = display(p, true);
                Done done = new Done(d, automation.events.now());
                if (p.optBoolean("drag")) {
                    automation.guard.checkPoint(d, p.getInt("x1"), p.getInt("y1"));
                    automation.input.drag(p.getInt("x1"), p.getInt("y1"), p.getInt("x2"), p.getInt("y2"), d);
                    // What the drop does comes after the finger lifts, so settling counts from there.
                    done.since = automation.events.now();
                } else {
                    automation.input.swipe(p.getInt("x1"), p.getInt("y1"), p.getInt("x2"), p.getInt("y2"), p.optLong("durationMs", 300), d);
                    done.web = automation.webOnScreen();
                }
                return done;
            }
            case "scroll": {
                int d = display(p, true);
                Done done = new Done(d, automation.events.now());
                done.info.put("moved", automation.scroller.scrollScreen(d, !"up".equals(p.optString("direction", "down"))));
                // A web page says where its elements are a little late: wait for that before reading the new view.
                done.web = automation.webOnScreen();
                return done;
            }
            case "key":
                return key(p);
            case "open": {
                int d = display(p, true);
                Done done = new Done(d, automation.events.now());
                done.timeoutMs = OPEN_TIMEOUT_MS;
                done.opened = true;
                JSONObject r = displays.open(p.getString("target"), d);
                String pkg = r.optString("package", "");
                String link = p.getString("target").trim().toLowerCase(java.util.Locale.ROOT);
                if (!pkg.isEmpty() && !automation.waitForWindow(pkg, d, OPEN_TIMEOUT_MS)) {
                    r.put("windowTimedOut", true);
                    // Some apps refuse other displays and come up on the owner's screen instead.
                    if (d != 0 && displays.displayOfPackage(pkg) == 0) r.put("openedOnMain", true);
                } else if (link.startsWith("http://") || link.startsWith("https://")) {
                    // A browser's window is there before its page is: wait for the page, so the answer has it.
                    automation.waitForWebContent(d, 4000, BROWSERS.contains(pkg));
                    done.web = true;
                } else if (link.contains("://")) {
                    done.loading = true;
                }
                for (java.util.Iterator<String> it = r.keys(); it.hasNext(); ) {
                    String k = it.next();
                    done.info.put(k, r.get(k));
                }
                return done;
            }
            case "wait":
                return waitFor(p);
            default:
                throw new RpcError("unknown_method", "unknown method " + method);
        }
    }

    /**
     * Lets a gesture name elements instead of coordinates: "ref" stands for x,y and "ref2" for x2,y2. The
     * gesture then goes to the middle of the element, on the display the element is on.
     */
    private void pointsFromRefs(String method, JSONObject p) throws Exception {
        if (!"tap".equals(method) && !"double_tap".equals(method) && !"pinch".equals(method) && !"swipe".equals(method)) return;
        if (p.has("ref") && !p.has("x")) {
            int ref = parseRef(p.get("ref"));
            automation.confirm(ref);
            int[] c = automation.center(ref);
            p.put("x", c[0]).put("y", c[1]).put("x1", c[0]).put("y1", c[1]);
            if (!p.has("display")) p.put("display", automation.displayOf(ref));
            else sameScreen(ref, display(p, true));
        }
        if (p.has("ref2") && !p.has("x2")) {
            int ref2 = parseRef(p.get("ref2"));
            automation.confirm(ref2);
            int[] c = automation.center(ref2);
            p.put("x2", c[0]).put("y2", c[1]);
        }
    }

    /**
     * A ref belongs to the screen it was read from. A call for one screen with a ref from the other is refused: an
     * agent that read the owner's screen and then acts without saying so would be tapping in front of the owner.
     */
    private void sameScreen(int ref, int asked) throws RpcError {
        int has = automation.displayOf(ref);
        if (has < 0 || has == asked) return;
        throw new RpcError("other_screen", "@e" + ref + " is on " + (has == 0 ? "the owner's main screen" : "the agent screen")
                + ", and this call is for " + (asked == 0 ? "the main screen" : "the agent screen")
                + ". Use display \"" + (has == 0 ? "main" : "agent") + "\" to act on it there");
    }

    private Done act(JSONObject p) throws Exception {
        int ref;
        String wanted = p.optString("action", "click");
        if (p.has("label") && !p.has("ref")) {
            ref = findLabel(p);
        } else if (!p.has("ref") && ("type".equals(wanted) || "set_text".equals(wanted))) {
            // No field named: type into the one that has focus.
            ref = automation.focusedField(display(p, true));
        } else {
            ref = p.getInt("ref");
            automation.confirm(ref);
            if (p.has("display")) {
                automation.node(ref);
                sameScreen(ref, display(p, true));
            }
        }
        Done done = new Done(automation.displayOf(ref), automation.events.now());
        String action = p.optString("action", "click");
        if ("click".equals(action) || "tap".equals(action)) {
            done.tapped = ref;
            done.refMark = automation.refMark();
        }
        String via = "accessibility";
        switch (action) {
            case "click":
            case "tap":
                via = automation.click(ref, false);
                done.since = Math.max(done.since, automation.actedAt);
                done.web = automation.actedOnWeb;
                break;
            case "long_click":
            case "long_press":
                via = automation.click(ref, true);
                done.since = Math.max(done.since, automation.actedAt);
                break;
            case "set_text":
                done.info.put("textVia", automation.text.setText(ref, p.getString("text"), p.optString("method", "auto")));
                break;
            case "type":
                done.info.put("textVia", automation.text.type(ref, p.getString("text"), p.optString("method", "auto")));
                break;
            case "scroll_down":
                done.info.put("moved", automation.scroller.scroll(ref, true));
                done.web = automation.webOnScreen();
                break;
            case "scroll_up":
                done.info.put("moved", automation.scroller.scroll(ref, false));
                done.web = automation.webOnScreen();
                break;
            default:
                throw new RpcError("bad_action", "unknown action " + action);
        }
        if (via.startsWith("url:")) {
            // A link on a locked phone: open where it leads instead of the touch it needs.
            displays.open(via.substring(4), done.display);
            done.since = automation.events.now();
            done.timeoutMs = OPEN_TIMEOUT_MS;
            via = "link";
        }
        done.info.put("via", via).put("ref", ref);
        return done;
    }

    /**
     * Reads a screen. With "more", it also scrolls down that many screens (at most 5) and returns each one in
     * "pages", so a long list or article takes one call. The screen is left where the reading ended.
     */
    private JSONObject observe(JSONObject p) throws Exception {
        int d = display(p, false);
        JSONObject first = automation.observe(d);
        int more = Math.min(p.optInt("more", 0), 5);
        if (more <= 0 || d < 0 || paused) return first;
        JSONArray pages = new JSONArray();
        java.util.Set<Integer> seen = new java.util.HashSet<>();
        addRefs(first, seen);
        for (int i = 0; i < more; i++) {
            long since = automation.events.now();
            boolean moved;
            try {
                moved = automation.scroller.scrollScreen(d, true);
            } catch (RpcError e) {
                break;
            }
            if (!moved) break;
            automation.events.settle(d, since, QUIET_MS, TRANSITION_QUIET_MS, FIRST_EVENT_MS, SETTLE_TIMEOUT_MS);
            JSONObject page = automation.observe(d);
            // The list moved, so new elements must be there. If the tree has not caught up yet, read once more.
            if (!addRefs(page, seen)) {
                android.os.SystemClock.sleep(400);
                page = automation.observe(d);
                addRefs(page, seen);
            }
            pages.put(page);
        }
        boolean reachedEnd = pages.length() < more;
        // Reading must not leave the screen somewhere else: go back up as far as it went down.
        for (int i = 0; i < pages.length(); i++) {
            long since = automation.events.now();
            try {
                if (!automation.scroller.scrollScreen(d, false)) break;
            } catch (RpcError e) {
                break;
            }
            automation.events.settle(d, since, STEP_QUIET_MS, TRANSITION_QUIET_MS, STEP_FIRST_EVENT_MS, SETTLE_TIMEOUT_MS);
        }
        JSONObject back = automation.observe(d);
        return first.put("pages", pages).put("reachedEnd", reachedEnd).put("final", back).put("back", sameView(first, back));
    }

    /**
     * Whether two reads show the same part of a screen: most of what the first one had is there, at the same
     * height. Scrolling back by as many screens as it went down can end elsewhere: the last screen of a list is
     * mostly a short one.
     */
    private static boolean sameView(JSONObject first, JSONObject now) {
        java.util.Map<Integer, Integer> heights = new java.util.HashMap<>();
        for (JSONObject n : nodesOf(now)) heights.put(n.optInt("ref"), n.optInt("y"));
        List<JSONObject> were = nodesOf(first);
        int there = 0;
        for (JSONObject n : were) {
            Integer y = heights.get(n.optInt("ref"));
            if (y != null && Math.abs(y - n.optInt("y")) <= 60) there++;
        }
        return there * 4 >= were.size() * 3;
    }

    private static List<JSONObject> nodesOf(JSONObject screen) {
        List<JSONObject> out = new java.util.ArrayList<>();
        JSONArray windows = screen.optJSONArray("windows");
        for (int i = 0; windows != null && i < windows.length(); i++) {
            JSONArray nodes = windows.optJSONObject(i).optJSONArray("nodes");
            for (int j = 0; nodes != null && j < nodes.length(); j++) out.add(nodes.optJSONObject(j));
        }
        return out;
    }

    /** Adds a snapshot's refs to the set and reports whether any of them was new. */
    private static boolean addRefs(JSONObject snapshot, java.util.Set<Integer> seen) {
        boolean added = false;
        JSONArray windows = snapshot.optJSONArray("windows");
        if (windows == null) return false;
        for (int i = 0; i < windows.length(); i++) {
            JSONArray nodes = windows.optJSONObject(i).optJSONArray("nodes");
            if (nodes == null) continue;
            for (int j = 0; j < nodes.length(); j++) {
                if (seen.add(nodes.optJSONObject(j).optInt("ref"))) added = true;
            }
        }
        return added;
    }

    /** Finds an element by label. With scroll set, it scrolls the screen down to look for one that is not there. */
    private int findLabel(JSONObject p) throws Exception {
        int d = display(p, true);
        String label = p.getString("label");
        boolean scroll = p.optBoolean("scroll", false);
        String action = p.optString("action", "click");
        boolean typing = "type".equals(action) || "set_text".equals(action);
        // An element that only contains the words is not what was asked for: with scroll, look further down for
        // one that is called that, and name the near one if there is none.
        String near = null;
        try {
            return automation.findByLabel(d, label, scroll ? 600 : p.optLong("labelTimeoutMs", LABEL_TIMEOUT_MS), typing);
        } catch (RpcError e) {
            if (!scroll || !("label_not_found".equals(e.code) || "label_near".equals(e.code))) throw e;
            if ("label_near".equals(e.code)) near = e.getMessage();
        }
        // What can be tapped further down and was not on the screen at the start, in the order it came by.
        java.util.Set<String> atStart = automation.searchedLabels();
        JSONObject start = automation.observe(d);
        java.util.Set<String> passed = new java.util.LinkedHashSet<>();
        int scrolled = 0;
        for (int i = 0; i < MAX_FIND_SCROLLS; i++) {
            long since = automation.events.now();
            boolean moved = automation.scroller.scrollScreen(d, true);
            if (moved) scrolled++;
            automation.events.settle(d, since, STEP_QUIET_MS, TRANSITION_QUIET_MS, STEP_FIRST_EVENT_MS, SETTLE_TIMEOUT_MS);
            try {
                return automation.findByLabel(d, label, 300, typing);
            } catch (RpcError e) {
                if (!("label_not_found".equals(e.code) || "label_near".equals(e.code))) throw e;
                if (near == null && "label_near".equals(e.code)) near = e.getMessage();
            }
            if (!moved) break;
            for (String name : automation.searchedLabels()) {
                if (!atStart.contains(name)) passed.add(name);
            }
        }
        // Not there. A search must not leave the screen somewhere else: go back up as far as it went down.
        for (int i = 0; i < scrolled; i++) {
            long since = automation.events.now();
            try {
                if (!automation.scroller.scrollScreen(d, false)) break;
            } catch (RpcError e) {
                break;
            }
            automation.events.settle(d, since, STEP_QUIET_MS, TRANSITION_QUIET_MS, STEP_FIRST_EVENT_MS, SETTLE_TIMEOUT_MS);
        }
        String where = "also after scrolling down " + (scrolled < MAX_FIND_SCROLLS ? "to the end" : scrolled + " screens")
                + (sameView(start, automation.observe(d)) ? ". The screen is back where it started" : ". The screen is scrolled back up, and not quite where it started");
        // An agent that guessed the name ("Remove" for "Move to trash") gets the names it could have asked for.
        if (!passed.isEmpty()) {
            StringBuilder names = new StringBuilder();
            int shown = 0;
            for (String name : passed) {
                if (shown++ == MAX_PASSED_NAMES) break;
                names.append(shown == 1 ? "" : ", ").append('"').append(name).append('"');
            }
            where += ". Further down it passed " + names + (passed.size() > MAX_PASSED_NAMES ? " and " + (passed.size() - MAX_PASSED_NAMES) + " more" : "");
        }
        if (near != null) throw new RpcError("label_near", near + ". Nothing with exactly that label was found, " + where);
        throw new RpcError("label_not_found", "nothing labeled \"" + label + "\" was found, " + where);
    }

    private Done key(JSONObject p) throws Exception {
        int d = display(p, true);
        String name = p.getString("key").toLowerCase(Locale.ROOT);
        Integer code = KEYS.get(name);
        boolean printable = code != null && code == KeyEvent.KEYCODE_SPACE;
        if (code == null && name.matches("[a-z0-9]")) {
            // A letter or a digit, for pages and games that listen for the key itself: typed text arrives without
            // key events. Never a number taken as a raw key code: "5" would be the call key.
            code = KeyEvent.keyCodeFromString("KEYCODE_" + name.toUpperCase(Locale.ROOT));
            printable = true;
        }
        if (code == null || code == KeyEvent.KEYCODE_UNKNOWN) {
            throw new RpcError("bad_key", "unknown key " + name + ". Known keys: " + new java.util.TreeSet<>(KEYS.keySet()) + ", and single letters and digits");
        }
        if (printable && automation.passwordFocused(d)) {
            throw new RpcError("needs_owner", "this is a password field. Ask the owner to type it");
        }
        if (code == KeyEvent.KEYCODE_HOME && d != 0) {
            throw new RpcError("no_home", "the agent display has no home screen. Use open to start an app");
        }
        if (code == KeyEvent.KEYCODE_APP_SWITCH && d != 0) {
            throw new RpcError("no_recents", "recent apps are only on the main screen");
        }
        if (code == KeyEvent.KEYCODE_ENTER || code == KeyEvent.KEYCODE_SPACE) {
            automation.guard.checkActivationKey(d, code == KeyEvent.KEYCODE_ENTER);
        }
        Done done = new Done(d, automation.events.now());
        try {
            automation.input.key(code, d);
        } catch (RpcError e) {
            // Keys cannot be injected into some windows (a browser's Incognito tab, which is a secure window).
            // Enter still has a way in: the focused field's own "done" action, which is what the key would do.
            if (code != KeyEvent.KEYCODE_ENTER || !automation.imeEnter(d)) throw e;
            done.info.put("via", "field");
        }
        done.web = automation.webOnScreen();
        return done;
    }

    private Done waitFor(JSONObject p) throws Exception {
        int d = display(p, true);
        if (p.optString("text", "").isEmpty()) {
            // No text to look for: a plain pause. In a batch it counts from when the previous step acted, so
            // "start, pause 5000, stop" lets five seconds pass between the two taps.
            long ms = Math.min(p.optLong("timeoutMs", 1000), 10_000);
            long now = automation.events.now();
            long from = Math.min(now, p.optLong("pauseFrom", now));
            Done pause = new Done(d, now);
            pause.timeoutMs = 0;
            if (from + ms > now) android.os.SystemClock.sleep(from + ms - now);
            pause.info.put("found", true).put("paused", true).put("waitedMs", automation.events.now() - from);
            return pause;
        }
        String text = p.getString("text");
        boolean gone = p.optBoolean("gone", false);
        long timeout = p.optLong("timeoutMs", 10_000);
        long start = Displays.now();
        Done done = new Done(d, start);
        done.timeoutMs = 0;
        while (true) {
            boolean present = contains(automation.observe(d), text);
            if (present != gone) {
                done.info.put("found", true).put("waitedMs", Displays.now() - start);
                return done;
            }
            if (Displays.now() - start > timeout) {
                done.info.put("found", false).put("timedOut", true).put("waitedMs", Displays.now() - start);
                return done;
            }
            automation.events.settle(d, automation.events.now(), QUIET_MS, 1000, 1000);
        }
    }

    /**
     * Runs steps in order. Between steps it waits only briefly for the UI; at the end it settles fully and returns
     * the screen once. Stops at the first step that fails, and returns the screen as it is then.
     */
    private JSONObject batch(JSONObject p) throws Exception {
        JSONArray steps = p.getJSONArray("steps");
        if (steps.length() == 0) throw new RpcError("bad_batch", "steps is empty");
        if (steps.length() > MAX_STEPS) throw new RpcError("bad_batch", "at most " + MAX_STEPS + " steps per batch");
        JSONArray results = new JSONArray();
        Done last = null;
        for (int i = 0; i < steps.length(); i++) {
            JSONObject step = steps.getJSONObject(i);
            if (!step.has("display") && p.has("display")) step.put("display", p.get("display"));
            JSONObject result = new JSONObject().put("step", i + 1).put("do", step.optString("do"));
            try {
                // The owner's pause takes effect between steps, and a long batch keeps the phone awake as it goes.
                if (paused) throw new RpcError("paused", "the owner paused the agent. Do nothing on the phone until the owner resumes it; tell the owner you are waiting");
                power.ensureAwake();
                String method;
                Done done;
                try {
                    method = toMethod(step);
                    step.remove("pauseFrom");
                    if ("wait".equals(method) && last != null) step.put("pauseFrom", last.since);
                    done = perform(method, step);
                } catch (org.json.JSONException e) {
                    // A step with a parameter missing: the steps before it ran, and the agent must be told so.
                    String detail = e.getMessage() == null ? "" : e.getMessage().replace("No value for ", "missing parameter: ");
                    throw new RpcError("bad_request", detail);
                }
                last = done;
                result.put("ok", true);
                for (java.util.Iterator<String> it = done.info.keys(); it.hasNext(); ) {
                    String k = it.next();
                    result.put(k, done.info.get(k));
                }
                results.put(result);
                if ("wait".equals(method) && !done.info.optBoolean("found")) {
                    throw new RpcError("wait_timed_out", "\"" + step.optString("text") + "\" did not " + (step.optBoolean("gone") ? "disappear" : "appear"));
                }
                if (i < steps.length() - 1) {
                    automation.events.settle(done.display, done.since, STEP_QUIET_MS, TRANSITION_QUIET_MS, STEP_FIRST_EVENT_MS, done.timeoutMs == 0 ? 0 : SETTLE_TIMEOUT_MS);
                }
            } catch (RpcError e) {
                if (!result.has("ok")) results.put(result.put("ok", false));
                result.put("ok", false).put("code", e.code).put("error", e.getMessage());
                int d = last != null ? last.display : display(step, true);
                JSONObject s = settled(d, last != null ? last.since : automation.events.now(), SETTLE_TIMEOUT_MS);
                return s.put("steps", results).put("stoppedAt", i + 1);
            }
        }
        JSONObject s = finish(last);
        return s.put("steps", results);
    }

    /** Maps a batch step's "do" to a method, filling in that method's parameter names. */
    private static String toMethod(JSONObject step) throws Exception {
        String what = step.optString("do", "");
        switch (what) {
            case "scroll_down":
            case "scroll_up":
                if (step.optString("ref").isEmpty() && step.optString("label").isEmpty()) {
                    step.put("direction", "scroll_up".equals(what) ? "up" : "down");
                    return "scroll";
                }
                // Fall through: a targeted scroll acts on the named element.
            case "tap":
            case "long_press":
            case "type":
            case "set_text":
                step.put("action", what);
                boolean typing = "type".equals(what) || "set_text".equals(what);
                if (!step.has("ref") && !step.has("label") && !typing) throw new RpcError("bad_step", what + " needs ref or label");
                if (step.has("ref")) step.put("ref", parseRef(step.get("ref")));
                return "act";
            case "press":
                return "key";
            case "open":
                step.put("target", step.optString("app", step.optString("target")));
                return "open";
            case "wait":
                return "wait";
            case "tap_xy":
                return "tap";
            case "double_tap_xy":
                return "double_tap";
            case "pinch_open":
                step.put("direction", "in");
                return "pinch";
            case "pinch_close":
                step.put("direction", "out");
                return "pinch";
            case "long_press_xy":
                step.put("holdMs", 700);
                return "tap";
            case "swipe":
            case "drag":
                if (step.has("x")) step.put("x1", step.getInt("x")).put("y1", step.getInt("y"));
                step.put("drag", "drag".equals(what));
                return "swipe";
            case "scroll":
                return "scroll";
            default:
                throw new RpcError("bad_step", "unknown step \"" + what + "\"");
        }
    }

    private static int parseRef(Object v) throws RpcError {
        if (v instanceof Number) return ((Number) v).intValue();
        String s = v.toString().trim().replaceFirst("^@?e?", "");
        try {
            return Integer.parseInt(s);
        } catch (NumberFormatException e) {
            throw new RpcError("bad_ref", "\"" + v + "\" is not a ref. Refs look like @e12");
        }
    }

    private JSONObject displayInfo(JSONObject p) throws Exception {
        String action = p.optString("action", "info");
        if ("release".equals(action)) {
            displays.releaseAll();
        } else if ("create".equals(action)) {
            display(new JSONObject().put("display", "agent"), true);
        }
        int[] size = mainSize();
        return new JSONObject().put("agentDisplay", displays.agentId())
                .put("width", size[0]).put("height", size[1]).put("dpi", size[2]);
    }

    /** Settles after an action that started at since, then returns the screen of the display it acted on. */
    private JSONObject settled(int display, long since, long timeoutMs) throws Exception {
        return settled(display, since, timeoutMs, false);
    }

    private JSONObject settled(int display, long since, long timeoutMs, boolean web) throws Exception {
        long waited = automation.events.settle(display, since, web ? WEB_QUIET_MS : QUIET_MS, web ? WEB_QUIET_MS : TRANSITION_QUIET_MS,
                web ? WEB_FIRST_EVENT_MS : FIRST_EVENT_MS, timeoutMs);
        boolean stillChanging = automation.events.stillChanging;
        JSONObject screen = automation.observe(display);
        // A spinner on the screen means what the action asked for is still on its way. Wait for it to go, for a
        // while: the answer should show the result, not the wait for it.
        String loading = automation.loading;
        if (loading != null && timeoutMs > 0) {
            long begun = automation.events.now();
            while (loading != null && automation.events.now() - begun < LOADING_WAIT_MS) {
                android.os.SystemClock.sleep(200);
                screen = automation.observe(display);
                loading = automation.loading;
            }
            if (loading != null) {
                // It never went: it belongs to this screen. Do not wait for it again.
                automation.stuckLoading.add(loading);
                System.out.println("loading indicator stays: " + loading);
            } else {
                automation.events.settle(display, automation.events.now(), QUIET_MS, TRANSITION_QUIET_MS, FIRST_EVENT_MS, SETTLE_TIMEOUT_MS);
                screen = automation.observe(display);
            }
            waited += automation.events.now() - begun;
        }
        screen.put("settledMs", waited).put("display", display);
        if (stillChanging) screen.put("stillChanging", true);
        return screen;
    }

    /**
     * Reads the display parameter: "agent" (created on first use), "main" or a display id. When required is
     * false, a missing parameter means every display.
     */
    private int display(JSONObject p, boolean required) throws Exception {
        Object v = p.opt("display");
        if (v == null || JSONObject.NULL.equals(v) || "all".equals(v)) {
            if (!required) return -1;
            v = "agent";
        }
        if (v instanceof Number) return ((Number) v).intValue();
        String s = v.toString();
        if ("main".equals(s)) return 0;
        if ("agent".equals(s)) {
            int[] size = mainSize();
            return displays.ensureAgent(size[0], size[1], size[2]);
        }
        try {
            return Integer.parseInt(s);
        } catch (NumberFormatException e) {
            throw new RpcError("bad_display", "display must be \"agent\", \"main\" or a number");
        }
    }

    private int[] mainSize() {
        if (mainSize != null) return mainSize;
        int w = 1080;
        int h = 2340;
        int dpi = 480;
        Matcher m = Pattern.compile("(\\d+)x(\\d+)").matcher(lastLine(Displays.exec("wm", "size")));
        if (m.find()) {
            w = Integer.parseInt(m.group(1));
            h = Integer.parseInt(m.group(2));
        }
        Matcher d = Pattern.compile("(\\d+)").matcher(lastLine(Displays.exec("wm", "density")));
        if (d.find()) dpi = Integer.parseInt(d.group(1));
        mainSize = new int[] {w, h, dpi};
        return mainSize;
    }

    private static String lastLine(String s) {
        String[] lines = s.trim().split("\n");
        return lines[lines.length - 1];
    }

    /** True when any node's text, description or hint contains the given text. */
    private static boolean contains(JSONObject screen, String text) {
        JSONArray windows = screen.optJSONArray("windows");
        if (windows == null) return false;
        for (int i = 0; i < windows.length(); i++) {
            // The window's title is shown to the agent too (a web page's title, a dialog's), so it counts.
            if (windows.optJSONObject(i).optString("title").contains(text)) return true;
            JSONArray nodes = windows.optJSONObject(i).optJSONArray("nodes");
            if (nodes == null) continue;
            for (int j = 0; j < nodes.length(); j++) {
                JSONObject n = nodes.optJSONObject(j);
                // What sits in a text field does not count: after typing a search, the wait is for its results,
                // and the words just typed would end it at once.
                boolean field = n.optString("flags").contains("e");
                if ((!field && n.optString("text").contains(text)) || n.optString("desc").contains(text) || n.optString("hint").contains(text)) {
                    return true;
                }
            }
        }
        return false;
    }
}
