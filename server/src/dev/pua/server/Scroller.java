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

/** Scrolls an element or the screen, and tells whether anything really moved. */
final class Scroller {

    private final Automation a;

    Scroller(Automation a) {
        this.a = a;
    }

    /** Scrolls the node or its nearest scrollable ancestor. Returns false when nothing moved. */
    boolean scroll(int ref, boolean forward) throws RpcError {
        AccessibilityNodeInfo n = a.node(ref);
        while (n != null && !n.isScrollable()) n = n.getParent();
        if (n == null) throw new RpcError("not_scrollable", "nothing around @e" + ref + " scrolls");
        int action = forward ? AccessibilityNodeInfo.ACTION_SCROLL_FORWARD : AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD;
        String before = signature(n);
        String words = words(n);
        boolean nudged = n.performAction(action) && changed(n, before, moveTimeout(n));
        if (nudged && !words(n).equals(words)) return true;
        // The element took the action and stayed where it was, or moved a little and showed nothing new, as outer
        // containers do. What scrolls may be inside it: try those, larger ones first, but leave number pickers
        // alone, where a scroll changes a value.
        List<AccessibilityNodeInfo> inside = new java.util.ArrayList<>();
        for (int i = 0; i < n.getChildCount(); i++) {
            AccessibilityNodeInfo c = n.getChild(i);
            if (c != null) collectScrollables(c, inside);
        }
        inside.removeIf(Scroller::isPicker);
        inside.sort((x, y) -> Long.compare(area(y), area(x)));
        for (AccessibilityNodeInfo c : inside) {
            String was = signature(n);
            if (c.performAction(action) && changed(n, was, moveTimeout(n))) return true;
        }
        if (nudged) return true;
        return swipeScroll(n, forward, a.displayOf(ref));
    }

    /** How long to wait for a scroll to show. A web page reports where its elements are a few hundred milliseconds late. */
    private static long moveTimeout(AccessibilityNodeInfo n) {
        return webRole(n) != null || "WebView".equals(role(n)) ? 1200 : 500;
    }

    private static boolean isPicker(AccessibilityNodeInfo n) {
        return n.getClassName() != null && n.getClassName().toString().endsWith("Picker");
    }

    /**
     * Scrolls by a swipe over the element, for content that ignores scroll actions (web pages). The swipe runs
     * down the middle, or along the left edge when a number picker sits in the middle, since a swipe over a picker
     * would change its value.
     */
    private boolean swipeScroll(AccessibilityNodeInfo n, boolean forward, int display) {
        Rect r = new Rect();
        n.getBoundsInScreen(r);
        if (r.isEmpty()) return false;
        // Dragging down on content that is already at its top is "pull to refresh": it reloads a web page and
        // whatever was typed into it, and a drag that reaches the top on its way can set it off too. Where the
        // top is cannot be known for sure (a web page reports positions late), so there is no swipe back up.
        // Content that takes scroll actions does not need one, and an agent can still swipe by its own choice.
        if (!forward) return false;
        String before = signature(n);
        int from = r.top + Math.round(r.height() * (forward ? 0.72f : 0.28f));
        int to = r.top + Math.round(r.height() * (forward ? 0.28f : 0.72f));
        List<AccessibilityNodeInfo> pickers = new java.util.ArrayList<>();
        collectScrollables(n, pickers);
        pickers.removeIf(p -> !isPicker(p));
        int x = r.centerX();
        for (int tries = 0; tries < 2; tries++) {
            boolean clear = true;
            for (AccessibilityNodeInfo p : pickers) {
                Rect pr = new Rect();
                p.getBoundsInScreen(pr);
                if (pr.left <= x && x <= pr.right && pr.top <= Math.max(from, to) && pr.bottom >= Math.min(from, to)) clear = false;
            }
            if (clear) break;
            if (tries == 1) return false;
            x = r.left + Math.max(8, r.width() / 20);
        }
        try {
            a.input.swipe(x, from, x, to, 250, display);
        } catch (Exception e) {
            return false;
        }
        return changed(n, before, 700);
    }

    /**
     * Scrolls the screen's main list. Lists (RecyclerView, ListView, ScrollView and the like) are tried before
     * other scrollable containers such as a CoordinatorLayout, larger ones first, until one scrolls.
     */
    boolean scrollScreen(int display, boolean forward) throws RpcError {
        List<AccessibilityNodeInfo> found = candidates(display);
        int action = forward ? AccessibilityNodeInfo.ACTION_SCROLL_FORWARD : AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD;
        boolean nudged = false;
        for (AccessibilityNodeInfo n : found) {
            // Some containers (One UI's CoordinatorLayout reports itself as a ScrollView) accept the action and
            // move nothing, so check that the content changed before settling on one. Others move a little and
            // show nothing new (an outer container folding its header): then the next one is tried as well.
            String before = signature(n);
            String words = words(n);
            if (!n.performAction(action)) continue;
            if (!changed(n, before, moveTimeout(n))) continue;
            if (!words(n).equals(words)) return true;
            nudged = true;
        }
        if (nudged) return true;
        // No scroll action moved anything. Web pages often ignore them, so try a swipe on the best candidate.
        return swipeScroll(found.get(0), forward, display);
    }

    /** For looking into a scroll that went wrong: what scrollScreen would try on this screen, in its order. */
    org.json.JSONArray describeCandidates(int display) throws Exception {
        org.json.JSONArray out = new org.json.JSONArray();
        for (AccessibilityNodeInfo n : candidates(display)) {
            Rect r = new Rect();
            n.getBoundsInScreen(r);
            boolean forward = false;
            for (AccessibilityNodeInfo.AccessibilityAction x : n.getActionList()) forward |= x.getId() == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD;
            out.put(new org.json.JSONObject().put("class", String.valueOf(n.getClassName())).put("bounds", r.toShortString())
                    .put("rank", listRank(n)).put("forward", forward).put("web", String.valueOf(webRole(n)))
                    .put("text", String.valueOf(n.getText())).put("desc", String.valueOf(n.getContentDescription())));
        }
        return out;
    }

    /** What can move the screen, the likeliest first: lists before other containers, larger before smaller. */
    private List<AccessibilityNodeInfo> candidates(int display) throws RpcError {
        SparseArray<List<AccessibilityWindowInfo>> all = a.ua.getWindowsOnAllDisplays();
        List<AccessibilityWindowInfo> windows = all.get(display);
        List<AccessibilityNodeInfo> found = new java.util.ArrayList<>();
        if (windows != null) {
            // The window on top first: with a menu or a sheet open over a list, it is the sheet that has to move.
            // The list behind it takes scroll actions just as well, and would scroll unseen.
            List<AccessibilityWindowInfo> top = new java.util.ArrayList<>(windows);
            top.sort((x, y) -> y.getLayer() - x.getLayer());
            for (AccessibilityWindowInfo w : top) {
                if (w.getType() != AccessibilityWindowInfo.TYPE_APPLICATION) continue;
                AccessibilityNodeInfo root = w.getRoot();
                // An app that went to the owner's screen is still listed here for a while: it is theirs now.
                if (root != null && display != 0 && Automation.movedToOwner.contains(String.valueOf(root.getPackageName()))) continue;
                if (root != null) collectScrollables(root, found);
                boolean any = !found.isEmpty();
                // A number picker scrolls too, but that changes its value: never as a way to move the screen.
                found.removeIf(Scroller::isPicker);
                // A window that only holds pickers (a time dialog) ends the search: what is behind it stays put.
                if (any) break;
            }
        }
        if (found.isEmpty()) throw new RpcError("not_scrollable", "nothing scrolls on this screen");
        found.sort((a, b) -> {
            int la = listRank(a);
            int lb = listRank(b);
            if (la != lb) return la - lb;
            return Long.compare(area(b), area(a));
        });
        return found;
    }

    /** Waits for a node's content to differ from a signature taken before an action. */
    private boolean changed(AccessibilityNodeInfo n, String before, long timeoutMs) {
        boolean there = true;
        long start = SystemClock.uptimeMillis();
        while (SystemClock.uptimeMillis() - start < timeoutMs) {
            SystemClock.sleep(80);
            a.clearCache();
            // An element can be away for a moment while its screen is laid out again. That alone is no scroll.
            there = n.refresh();
            if (there && !signature(n).equals(before)) {
                stabilize(n);
                return true;
            }
        }
        // It stayed away: what was on the screen has been replaced.
        return !there;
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
            a.clearCache();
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
        appendSignature(n, b, new int[] {0, 0}, true);
        return b.toString();
    }

    /** The same texts without their positions, to tell whether a scroll brought anything new into view. */
    private static String words(AccessibilityNodeInfo n) {
        StringBuilder b = new StringBuilder();
        appendSignature(n, b, new int[] {0, 0}, false);
        return b.toString();
    }

    /** count[0] is how many elements went into the signature, count[1] how many were looked at. */
    private static void appendSignature(AccessibilityNodeInfo n, StringBuilder b, int[] count, boolean positions) {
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
                b.append(c.getText()).append(c.getContentDescription());
                // Rows can all say the same and sit at the same heights after a scroll by whole rows. Their place
                // in the list still tells that it moved.
                AccessibilityNodeInfo.CollectionItemInfo item = c.getCollectionItemInfo();
                if (item != null) b.append('#').append(item.getRowIndex());
                if (positions) b.append('@').append(r.top);
                b.append(';');
            }
            appendSignature(c, b, count, positions);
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
}
