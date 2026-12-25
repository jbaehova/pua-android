package dev.pua.server;

import android.content.ClipData;
import android.content.ClipDescription;
import android.os.IBinder;
import android.os.PersistableBundle;
import android.os.SystemClock;
import android.view.KeyEvent;
import android.view.accessibility.AccessibilityNodeInfo;

import java.lang.reflect.Method;

/** Pastes text through the system clipboard and puts the owner's clip back afterwards. */
final class Clipboards {

    private static final String SHELL = "com.android.shell";
    /** System UI shows no "Copied" notice for a clip that the shell sets with this extra. */
    private static final String QUIET = "com.android.systemui.SUPPRESS_CLIPBOARD_OVERLAY";

    private Clipboards() {
    }

    static void paste(Input input, AccessibilityNodeInfo field, String text, int display) throws Exception {
        paste(input, field, text, display, false);
    }

    /**
     * Pastes text into a field. With byKey the paste key is pressed even where the field offers a paste action:
     * some fields (those of web pages) accept the action and do nothing.
     */
    static void paste(Input input, AccessibilityNodeInfo field, String text, int display, boolean byKey) throws Exception {
        Object clipboard = service();
        ClipData previous = null;
        try {
            previous = (ClipData) call(clipboard, "getPrimaryClip");
        } catch (Throwable t) {
            System.out.println("clipboard read failed: " + t);
        }
        ClipData clip = ClipData.newPlainText("pua-android", text);
        PersistableBundle extras = new PersistableBundle();
        // Keeps the text out of clipboard previews and history where the platform honors it.
        extras.putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true);
        clip.getDescription().setExtras(extras);
        set(clipboard, clip);
        try {
            if (byKey || !field.performAction(AccessibilityNodeInfo.ACTION_PASTE)) {
                long now = SystemClock.uptimeMillis();
                KeyEvent down = new KeyEvent(now, now, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_PASTE, 0);
                KeyEvent up = new KeyEvent(now, now, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_PASTE, 0);
                if (display >= 0) {
                    Input.setDisplayId(down, display);
                    Input.setDisplayId(up, display);
                }
                input.inject(down);
                input.inject(up);
                SystemClock.sleep(150);
            }
        } finally {
            restore(clipboard, previous);
        }
    }

    /**
     * Checks whether the shell user can read the clipboard back, by writing a probe and reading it. The owner's
     * clip is put back when it could be read. Returns null when it can read, or the reason when it cannot.
     */
    static String probe() throws Exception {
        Object clipboard = service();
        ClipData previous = (ClipData) call(clipboard, "getPrimaryClip");
        String marker = "pua-android-probe-" + SystemClock.uptimeMillis();
        set(clipboard, ClipData.newPlainText("pua-android", marker));
        ClipData back = (ClipData) call(clipboard, "getPrimaryClip");
        boolean readable = back != null && back.getItemCount() > 0 && marker.contentEquals(back.getItemAt(0).getText());
        restore(clipboard, previous);
        return readable ? null : "the shell user cannot read the clipboard, so the owner's clip cannot be restored";
    }

    /** Sets a clip without the "Copied" notice on the owner's screen. */
    private static void set(Object clipboard, ClipData clip) throws Exception {
        PersistableBundle old = clip.getDescription().getExtras();
        PersistableBundle extras = old == null ? new PersistableBundle() : new PersistableBundle(old);
        extras.putBoolean(QUIET, true);
        clip.getDescription().setExtras(extras);
        call(clipboard, "setPrimaryClip", clip);
    }

    private static void restore(Object clipboard, ClipData previous) throws Exception {
        if (previous != null) set(clipboard, previous);
        else call(clipboard, "clearPrimaryClip");
    }

    private static Object service() throws Exception {
        IBinder b = (IBinder) Class.forName("android.os.ServiceManager").getMethod("getService", String.class).invoke(null, "clipboard");
        return Class.forName("android.content.IClipboard$Stub").getMethod("asInterface", IBinder.class).invoke(null, b);
    }

    /**
     * Calls an IClipboard method whose trailing arguments (calling package, attribution tag, user id, device id)
     * changed across Android versions. The leading ClipData argument, when given, is kept.
     */
    private static Object call(Object clipboard, String name, Object... lead) throws Exception {
        for (Method m : clipboard.getClass().getMethods()) {
            if (!m.getName().equals(name)) continue;
            Class<?>[] types = m.getParameterTypes();
            if (types.length < lead.length) continue;
            Object[] args = new Object[types.length];
            int i = 0;
            for (; i < lead.length; i++) args[i] = lead[i];
            boolean stringDone = false;
            for (; i < types.length; i++) {
                if (types[i] == String.class) {
                    args[i] = stringDone ? null : SHELL;
                    stringDone = true;
                } else if (types[i] == int.class) {
                    args[i] = 0;
                } else {
                    args[i] = null;
                }
            }
            return m.invoke(clipboard, args);
        }
        throw new NoSuchMethodException("IClipboard." + name);
    }
}
