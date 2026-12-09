package dev.pua.server;

import android.os.IBinder;
import android.os.SystemClock;
import android.view.KeyEvent;

import java.lang.reflect.Method;

/**
 * Wakes a sleeping phone for the agent and lets it sleep again afterwards.
 *
 * The agent display sleeps with the phone: once the screen has gone off, apps on it stop and show nothing. So a
 * request that needs a screen turns the phone's screen on first. That does not unlock anything: the owner's
 * screen shows the lock screen, and the agent display works behind it. While requests keep coming the phone is
 * kept awake, and when they stop, or the server exits, a phone that was woken here and is still locked goes
 * back to sleep.
 */
final class Power {

    /** How long after the last request the phone is kept awake: about as long as an agent thinks between two steps. */
    private static final long KEEP_AWAKE_MS = 45_000;

    private final Input input;
    private Object powerManager;
    private volatile long lastUse;
    private volatile boolean wokeHere;
    private Thread keeper;

    Power(Input input) {
        this.input = input;
        try {
            IBinder b = (IBinder) Class.forName("android.os.ServiceManager").getMethod("getService", String.class).invoke(null, "power");
            powerManager = Class.forName("android.os.IPowerManager$Stub").getMethod("asInterface", IBinder.class).invoke(null, b);
        } catch (Throwable t) {
            System.out.println("no power manager: " + t);
        }
    }

    /** Whether the phone's screen is on (it may still be locked). True when that cannot be found out. */
    boolean awake() {
        if (powerManager == null) return true;
        try {
            return (boolean) powerManager.getClass().getMethod("isInteractive").invoke(powerManager);
        } catch (Throwable t) {
            return true;
        }
    }

    /** Makes sure the screen is on before a request that needs it. Returns true when it had to be turned on. */
    synchronized boolean ensureAwake() {
        lastUse = SystemClock.uptimeMillis();
        if (awake()) return false;
        // An injected wake key first. Right after the server starts it is sometimes not taken, so the shell's own
        // command is the second try.
        for (int attempt = 0; attempt < 3 && !awake(); attempt++) {
            try {
                if (attempt == 0) input.key(KeyEvent.KEYCODE_WAKEUP, 0);
                else Displays.exec("input", "keyevent", "KEYCODE_WAKEUP");
            } catch (Throwable t) {
                System.out.println("wake failed: " + t);
            }
            long start = SystemClock.uptimeMillis();
            while (!awake() && SystemClock.uptimeMillis() - start < 1200) SystemClock.sleep(50);
            if (attempt > 0) System.out.println("wake attempt " + attempt + ": awake=" + awake());
        }
        if (!awake()) return false;
        poke();
        // Apps on the agent display were stopped with the screen. Give them a moment to come back.
        SystemClock.sleep(500);
        wokeHere = true;
        if (keeper == null || !keeper.isAlive()) {
            keeper = new Thread(this::keepAwake, "pua-keep-awake");
            keeper.setDaemon(true);
            keeper.start();
        }
        return true;
    }

    /** Runs while a phone woken here is in use: keeps its screen from timing out, then lets it sleep. */
    private void keepAwake() {
        while (wokeHere) {
            SystemClock.sleep(2000);
            if (!awake()) {
                // The owner, or the lock screen's own timeout, turned it off. The next request wakes it again.
                wokeHere = false;
                return;
            }
            if (SystemClock.uptimeMillis() - lastUse > KEEP_AWAKE_MS) {
                release();
                return;
            }
            poke();
        }
    }

    /** Tells the phone that it is in use, which restarts the screen timeout. */
    private void poke() {
        try {
            for (Method m : powerManager.getClass().getMethods()) {
                if (!m.getName().equals("userActivity")) continue;
                long now = SystemClock.uptimeMillis();
                // (displayId, time, event, flags) since Android 13, (time, event, flags) before.
                if (m.getParameterTypes().length == 4) m.invoke(powerManager, 0, now, 0, 0);
                else if (m.getParameterTypes().length == 3) m.invoke(powerManager, now, 0, 0);
                else continue;
                return;
            }
        } catch (Throwable t) {
            // Not allowed here: a wake key counts as use too.
            try {
                input.key(KeyEvent.KEYCODE_WAKEUP, 0);
            } catch (Throwable ignored) {
            }
        }
    }

    /**
     * Lets a phone that was woken here sleep again. A phone the owner has unlocked in the meantime is theirs
     * again and is left alone.
     */
    synchronized void release() {
        if (!wokeHere) return;
        wokeHere = false;
        try {
            if (awake() && Displays.reallyLocked()) input.key(KeyEvent.KEYCODE_SLEEP, 0);
        } catch (Throwable t) {
            System.out.println("sleep failed: " + t);
        }
    }
}
