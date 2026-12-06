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
        return n.performAction(forward ? AccessibilityNodeInfo.ACTION_SCROLL_FORWARD : AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD);
    }

    /**
     * Scrolls the screen's main list. Lists (RecyclerView, ListView, ScrollView and the like) are tried before
     * other scrollable containers such as a CoordinatorLayout, larger ones first, until one scrolls.
     */
    boolean scrollScreen(int display, boolean forward) throws RpcError {
        SparseArray<List<AccessibilityWindowInfo>> all = a.ua.getWindowsOnAllDisplays();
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
            a.input.swipe(x, from, x, to, 250, display);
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
            a.clearCache();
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
}
