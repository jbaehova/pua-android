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
 * Applies the owner's limits to taps: finds the label a tap would hit and the chat it would send in, and asks
 * Policy. Coordinates go through the same checks as elements.
 */
final class Guard {

    private final UiAutomation ua;

    Guard(UiAutomation ua) {
        this.ua = ua;
    }

    /** The label a person would read on a button: its own text or description, else its first labeled child's. */
    static String labelOf(AccessibilityNodeInfo clickable, AccessibilityNodeInfo tapped) {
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
     * Texts in the title row of the node's window, used to tell which chat a send button belongs to. The title
     * row is the first row of labeled elements at the top of the window: the back button, the chat's name and
     * the buttons beside it. What sits under that row does not count, so a pinned notice, a banner or a message
     * that says an allowed chat's name does not unlock sending.
     */
    static java.util.Set<String> windowTexts(AccessibilityNodeInfo n) {
        java.util.Set<String> out = new java.util.HashSet<>();
        AccessibilityWindowInfo w = n.getWindow();
        AccessibilityNodeInfo root = w == null ? n : w.getRoot();
        if (root == null) return out;
        Rect r = new Rect();
        root.getBoundsInScreen(r);
        List<Rect> where = new java.util.ArrayList<>();
        List<String> what = new java.util.ArrayList<>();
        collectTexts(root, where, what, new int[] {0}, r.top + Math.round(r.height() * 0.15f));
        // The row starts at the labeled element that begins highest, and takes in every element whose middle is
        // level with one already in it: a tall back button and the shorter name next to it are one row.
        int first = -1;
        for (int i = 0; i < where.size(); i++) {
            if (first < 0 || where.get(i).top < where.get(first).top) first = i;
        }
        if (first < 0) return out;
        int top = where.get(first).top, bottom = where.get(first).bottom;
        for (boolean grew = true; grew; ) {
            grew = false;
            for (Rect b : where) {
                int mid = b.centerY();
                if (mid < top || mid > bottom) continue;
                if (b.top < top || b.bottom > bottom) {
                    // A row is a bar, not a panel: an element much taller than the first one is a container.
                    if (b.height() > 3 * where.get(first).height()) continue;
                    top = Math.min(top, b.top);
                    bottom = Math.max(bottom, b.bottom);
                    grew = true;
                }
            }
        }
        for (int i = 0; i < where.size(); i++) {
            int mid = where.get(i).centerY();
            if (mid >= top && mid <= bottom) out.add(what.get(i));
        }
        return out;
    }

    private static void collectTexts(AccessibilityNodeInfo n, List<Rect> where, List<String> what, int[] count, int maxTop) {
        if (count[0]++ > 400) return;
        Rect r = new Rect();
        n.getBoundsInScreen(r);
        if (r.top <= maxTop && r.bottom <= maxTop + 40 && r.height() > 0 && n.isVisibleToUser()) {
            if (nonEmpty(n.getText())) {
                where.add(r);
                what.add(n.getText().toString());
            }
            if (nonEmpty(n.getContentDescription())) {
                where.add(r);
                what.add(n.getContentDescription().toString());
            }
        }
        for (int i = 0; i < n.getChildCount(); i++) {
            AccessibilityNodeInfo c = n.getChild(i);
            if (c != null) collectTexts(c, where, what, count, maxTop);
        }
    }

    // Chrome's Custom Tab menu can move the owner's regular Chrome task to this display.
    // The native row ID is the same across languages. Page text never determines this check.
    static void checkBrowserMenuItem(int display, AccessibilityNodeInfo n) throws RpcError {
        if (display > 0 && "com.android.chrome:id/open_in_browser_id".equals(n.getViewIdResourceName())
                && "com.android.chrome".equals(str(n.getPackageName()))) {
            throw new RpcError("browser_window_unavailable", "Open Chrome by name for a separate browser window. "
                    + "Opening this menu item could move the owner's Chrome window.");
        }
    }

    /** Enter or Space can activate a focused menu item. Enter can also send in messaging apps. */
    void checkActivationKey(int display, boolean enter) throws RpcError {
        SparseArray<List<AccessibilityWindowInfo>> all = ua.getWindowsOnAllDisplays();
        List<AccessibilityWindowInfo> windows = all.get(display < 0 ? 0 : display);
        if (windows == null) return;
        for (AccessibilityWindowInfo w : windows) {
            if (!w.isFocused() && !w.isActive()) continue;
            AccessibilityNodeInfo root = w.getRoot();
            if (root == null) continue;
            if (display > 0 && "com.android.chrome".equals(str(root.getPackageName()))) {
                for (AccessibilityNodeInfo n = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT); n != null; n = n.getParent()) {
                    checkBrowserMenuItem(display, n);
                }
            }
            if (enter) Policy.checkTap(str(root.getPackageName()), "Send", windowTexts(root));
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
                checkBrowserMenuItem(display, n);
                boolean labeled = nonEmpty(n.getText()) || nonEmpty(n.getContentDescription());
                if (!n.isClickable() && !n.isLongClickable() && !labeled) continue;
                Policy.checkTap(pkg, labelOf(n, n), texts);
            }
            return; // Windows are ordered top first: the first window with something under the point gets the tap.
        }
    }

    /** The id of the window that gets a touch at a point: the topmost one with something there. -1 if none. */
    int topWindowAt(int display, int x, int y) {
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
}
