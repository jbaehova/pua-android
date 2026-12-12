package dev.pua.server;

import android.content.ComponentName;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.PixelFormat;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.media.Image;
import android.media.ImageReader;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.Looper;
import android.os.SystemClock;
import android.util.AtomicFile;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The agent's background display, app launching and screenshots.
 *
 * Flags were chosen from tests on a Galaxy S25 with One UI 9: no system decorations, so One UI does not
 * treat it as a DeX desktop; OWN_FOCUS and STEAL_TOP_FOCUS_DISABLED, so the owner's screen keeps focus and keyboard.
 */
final class Displays {

    /** Names of apps, settings pages and shortcuts. */
    final Targets targets = new Targets(this);

    private static final String[] AGENT_FLAGS = {
            "PUBLIC", "OWN_CONTENT_ONLY", "SUPPORTS_TOUCH", "DESTROY_CONTENT_ON_REMOVAL", "TRUSTED",
            "ALWAYS_UNLOCKED", "TOUCH_FEEDBACK_DISABLED", "OWN_FOCUS", "STEAL_TOP_FOCUS_DISABLED",
            // ALWAYS_UNLOCKED only takes effect outside the default display group. Without its own group, apps on
            // the agent display get no windows while the phone is locked.
            "OWN_DISPLAY_GROUP",
    };
    private static final int IME_POLICY_HIDE = 2;
    private static final int FLAG_NEW_TASK = 0x10000000;
    private static final int FLAG_MULTIPLE_TASK = 0x08000000;
    private static final String SETTINGS = "com.android.settings";
    private static final String SAMSUNG_BROWSER = "com.sec.android.app.sbrowser";

    private Context context;
    private VirtualDisplay agent;
    private ImageReader reader;
    private HandlerThread readerThread;
    private Image latest;
    private final Object frameLock = new Object();

    /** Owner root tasks to return if found on the agent display during shutdown. */
    private final Set<Integer> borrowed = new HashSet<>();

    // ------------------------------------------------------------------ agent display

    int agentId() {
        return agent == null ? -1 : agent.getDisplay().getDisplayId();
    }

    synchronized int ensureAgent(int width, int height, int dpi) throws Exception {
        if (agent != null) return agentId();
        int flags = 0;
        for (String name : AGENT_FLAGS) {
            try {
                Field f = DisplayManager.class.getDeclaredField("VIRTUAL_DISPLAY_FLAG_" + name);
                f.setAccessible(true);
                flags |= f.getInt(null);
            } catch (NoSuchFieldException ignored) {
                // Older Android versions lack some flags. The display still works, with weaker focus isolation.
            }
        }
        Constructor<DisplayManager> ctor = DisplayManager.class.getDeclaredConstructor(Context.class);
        ctor.setAccessible(true);
        DisplayManager dm = ctor.newInstance(context());

        readerThread = new HandlerThread("pua-frames");
        readerThread.start();
        reader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 3);
        reader.setOnImageAvailableListener(r -> {
            Image img = r.acquireLatestImage();
            if (img == null) return;
            synchronized (frameLock) {
                if (latest != null) latest.close();
                latest = img;
            }
        }, new Handler(readerThread.getLooper()));
        agent = dm.createVirtualDisplay("pua-android", width, height, dpi, reader.getSurface(), flags);
        released = false;
        int id = agentId();
        rememberDisplay(id);
        try {
            setImePolicy(id, IME_POLICY_HIDE);
        } catch (Throwable t) {
            System.out.println("ime policy not set: " + t);
        }
        return id;
    }

    /** Test hook: treat a task on the agent display as if it had come from the main screen. */
    void markBorrowed(int rootTaskId) {
        borrowed.add(rootTaskId);
    }

    /** Moves borrowed tasks back, removes the agent's own tasks, then releases the display. */
    synchronized void releaseAll() {
        released = true;
        if (agent == null) {
            restoreAudio();
            return;
        }
        int id = agentId();
        for (int[] task : rootTasks()) {
            if (task[1] != id) continue;
            releaseTask(task[0]);
        }
        restoreAudio();
        agent.release();
        agent = null;
        if (sweep(id)) forgetDisplay();
        borrowed.clear();
        synchronized (frameLock) {
            if (latest != null) {
                latest.close();
                latest = null;
            }
        }
        reader.setOnImageAvailableListener(null, null);
        reader.close();
        reader = null;
        readerThread.quitSafely();
        readerThread = null;
    }

    /**
     * Removes what is still on a display that is gone. Settings shows its pages side by side on large screens, and
     * the frames it keeps for that stay behind in an empty task when its pages go away with the display. Such a
     * task outlives the display and keeps it alive in WindowManager. Returns whether nothing is left.
     */
    private boolean sweep(int id) {
        for (int attempt = 0; attempt < 6; attempt++) {
            SystemClock.sleep(attempt == 0 ? 200 : 300);
            if (!releaseTasks(id)) return true;
        }
        // Seen once: the empty task stayed whatever was asked. It goes when Settings ends, which nobody notices
        // unless they have Settings open themselves. No other app is ever ended this way: ending the clock would
        // take its alarms with it.
        boolean onlySettings = true, owners = false;
        for (int[] task : rootTasks()) {
            boolean settings = SETTINGS.equals(taskPackage(task));
            if (task[1] == id) onlySettings &= settings;
            else owners |= settings;
        }
        if (onlySettings && !owners) {
            System.out.println("ending Settings: its empty task stays on display " + id);
            exec("am", "force-stop", SETTINGS);
            SystemClock.sleep(500);
        }
        if (!releaseTasks(id)) return true;
        System.out.println("tasks are left on display " + id);
        return false;
    }

    /** Releases every task of a display, and reports whether there was one. */
    private boolean releaseTasks(int id) {
        boolean any = false;
        for (int[] task : rootTasks()) {
            if (task[1] != id) continue;
            any = true;
            releaseTask(task[0]);
        }
        return any;
    }

    /** Names the agent display of this run, for the next one: "boot-id display-id". Display ids start over with a boot. */
    private static final File DISPLAY_FILE = new File("/data/local/tmp/pua-android-display");

    private static String bootId() {
        return readLine(new File("/proc/sys/kernel/random/boot_id"));
    }

    private static String readLine(File f) {
        try (java.io.BufferedReader r = new java.io.BufferedReader(new java.io.FileReader(f))) {
            String line = r.readLine();
            return line == null ? "" : line.trim();
        } catch (IOException e) {
            return "";
        }
    }

    private static void rememberDisplay(int id) {
        try (FileOutputStream out = new FileOutputStream(DISPLAY_FILE)) {
            out.write((bootId() + " " + id + "\n").getBytes(StandardCharsets.UTF_8));
        } catch (IOException e) {
            System.out.println("could not note the agent display: " + e);
        }
    }

    private static void forgetDisplay() {
        DISPLAY_FILE.delete();
    }

    /**
     * Puts right what a server left behind that ended without releasing anything, because it was killed: sound
     * that is still off, and a task that keeps its display alive. Only for a process that holds the socket, so
     * that it never takes things from a server that is running.
     */
    void recover() {
        restoreLeftoverMutes();
        String[] noted = readLine(DISPLAY_FILE).split(" ");
        if (noted.length != 2) return;
        if (!noted[0].isEmpty() && noted[0].equals(bootId()) && noted[1].matches("[1-9][0-9]*")) {
            int id = Integer.parseInt(noted[1]);
            boolean left = false;
            for (int[] task : rootTasks()) left |= task[1] == id;
            if (left) {
                System.out.println("display " + id + " of an earlier run still has tasks");
                if (!sweep(id)) return;
            }
        }
        forgetDisplay();
    }

    private void releaseTask(int rootTaskId) {
        if (borrowed.contains(rootTaskId)) moveBackUnderneath(rootTaskId);
        else exec("am", "stack", "remove", String.valueOf(rootTaskId));
    }

    /**
     * Moves a task that came from the owner's screen back there, underneath whatever the owner is looking at.
     * "am display move-stack" would put it on top and show it to the owner.
     */
    private static void moveBackUnderneath(int rootTaskId) {
        moveToMain(rootTaskId, false);
    }

    private static void moveToMain(int rootTaskId, boolean onTop) {
        moveToDisplay(rootTaskId, 0, onTop);
    }

    private static void moveToDisplay(int rootTaskId, int display, boolean onTop) {
        try {
            IBinder b = (IBinder) Class.forName("android.os.ServiceManager").getMethod("getService", String.class).invoke(null, "activity_task");
            Object atm = Class.forName("android.app.IActivityTaskManager$Stub").getMethod("asInterface", IBinder.class).invoke(null, b);
            atm.getClass().getMethod("moveRootTaskToDisplayOnTopOrBottom", int.class, int.class, boolean.class).invoke(atm, rootTaskId, display, onTop);
        } catch (Throwable t) {
            System.out.println("moving a task to display " + display + " failed, using am: " + t);
            exec("am", "display", "move-stack", String.valueOf(rootTaskId), String.valueOf(display));
        }
    }

    /** Tasks handed to the owner, by package, so that opening the app again brings the same task back. */
    private final java.util.Map<String, Integer> handedOff = new java.util.HashMap<>();

    /**
     * Hands the agent screen's current app to the owner: its task moves to the top of the owner's screen, with
     * sound back on. Used when a step needs the owner, such as a login or a payment. Returns the app's package.
     */
    synchronized String handoff() throws RpcError {
        if (agent != null) {
            int id = agentId();
            for (int[] task : rootTasks()) {
                if (task[1] != id) continue;
                String pkg = taskPackage(task);
                unmute(pkg);
                moveToMain(task[0], true);
                borrowed.remove(task[0]);
                handedOff.put(pkg, task[0]);
                Automation.movedToOwner.add(pkg);
                return pkg;
            }
        }
        throw new RpcError("nothing_to_hand_off", "the agent screen has no app to hand to the owner");
    }

    /** The display a package's task is on, or -1 when it has none. */
    int displayOfPackage(String pkg) {
        for (int[] task : rootTasks()) {
            if (pkg.equals(taskPackage(task))) return task[1];
        }
        return -1;
    }

    // ------------------------------------------------------------------ audio

    /** Previous PLAY_AUDIO mode of each package this session muted. */
    private final java.util.Map<String, String> mutedAudio = new java.util.concurrent.ConcurrentHashMap<>();
    /** Apps the owner started using on their own screen while this session had them muted. They stay unmuted. */
    private final Set<String> ownerUses = java.util.concurrent.ConcurrentHashMap.newKeySet();

    /**
     * Mutes an app opened on the agent screen, so it does not play sound through the owner's speaker. Skipped
     * when the owner is already playing sound from the same app, since the mute would cover the owner's copy too.
     * Returns a note for the agent, or null.
     */
    synchronized String muteForAgent(String pkg) {
        if (pkg == null || mutedAudio.containsKey(pkg) || NEVER_MUTED.contains(pkg)) return null;
        // A mute asked for by a window event can get its turn after the agent screen was released. Nothing would
        // undo it then.
        if (released) return null;
        String uid = uidOf(pkg);
        if (uid != null && playing(uid)) {
            return "Sound from " + pkg + " is not muted, because the owner is playing sound from it";
        }
        if (audioRecord == null) return "Could not record the original audio setting; sound was left as it was";
        String mode = audioMode(pkg);
        if (mode == null) return "Could not read the original audio setting; sound was left as it was";
        if ("ignore".equals(mode) || "deny".equals(mode)) return null;
        mutedAudio.put(pkg, mode);
        if (!rememberMuted()) {
            mutedAudio.remove(pkg);
            return "Could not record the original audio setting; sound was left as it was";
        }
        if (!setAudioMode(pkg, "ignore")) return "Could not mute audio for " + pkg;
        return null;
    }

    private static final Pattern PACKAGE_AUDIO = Pattern.compile("(?m)^PLAY_AUDIO: (allow|ignore|deny|default|foreground)\\b");
    private static final Pattern DEFAULT_AUDIO = Pattern.compile("(?m)^Default mode: (allow|ignore|deny|default|foreground)\\b");

    private String audioMode(String pkg) {
        String out = exec("appops", "get", "--user", audioUser, pkg, "PLAY_AUDIO").trim();
        Matcher mode = PACKAGE_AUDIO.matcher(out);
        if (mode.find()) return mode.group(1);
        // No package override. The platform default for PLAY_AUDIO on the tested Galaxy is allow.
        if ("No operations.".equals(out)) return "allow";
        mode = DEFAULT_AUDIO.matcher(out);
        return out.startsWith("No operations.") && mode.find() ? mode.group(1) : null;
    }

    private boolean setAudioMode(String pkg, String mode) {
        return exec("appops", "set", "--user", audioUser, pkg, "PLAY_AUDIO", mode).trim().isEmpty()
                && mode.equals(audioMode(pkg));
    }

    /** Set when the agent screen is released for good, so that late mutes are dropped. */
    private volatile boolean released;

    /** Parts of the system that show windows everywhere and must keep their sound. */
    private static final Set<String> NEVER_MUTED = new HashSet<>(java.util.Arrays.asList(
            "android", "com.android.systemui", "com.samsung.android.honeyboard", "com.google.android.inputmethod.latin",
            "com.sec.android.app.launcher", "com.android.permissioncontroller"));

    /**
     * Whatever shows a window on the agent display gets muted, however it got there: a link that another app
     * took, or an app that one of the agent's apps started.
     */
    void muteIfOnAgent(int display, String pkg) {
        if (pkg == null) return;
        if (display == 0) {
            // The owner is using this app on their own screen. Their sound comes first: an app that stays silent
            // in the owner's hands is worse than a sound from the agent screen.
            if (mutedAudio.containsKey(pkg) && ownerUses.add(pkg)) muter.execute(() -> unmute(pkg));
            // It may also have left the agent screen: the owner tapped its icon, or a link in another app, and
            // the phone moved its task to where they are. Looked up at most once a second, off this thread.
            Long checked = agentApps.get(pkg);
            long now = SystemClock.uptimeMillis();
            if (checked != null && now - checked > 1000 && !Automation.movedToOwner.contains(pkg)) {
                agentApps.put(pkg, now);
                Automation.ownerLookup.add(pkg);
                muter.execute(() -> {
                    try {
                        if (!released && onlyOnOwnerScreen(pkg)) Automation.movedToOwner.add(pkg);
                    } finally {
                        Automation.ownerLookup.remove(pkg);
                    }
                });
            }
            return;
        }
        if (agent == null || display != agentId()) return;
        if (!NEVER_MUTED.contains(pkg)) agentApps.putIfAbsent(pkg, 0L);
        if (mutedAudio.containsKey(pkg) || NEVER_MUTED.contains(pkg) || ownerUses.contains(pkg)) return;
        muter.execute(() -> {
            try {
                if (!ownerUses.contains(pkg)) muteForAgent(pkg);
            } catch (Throwable t) {
                System.out.println("mute failed: " + t);
            }
        });
    }

    /** Apps that showed a window on the agent screen, with when each was last looked up after showing on the owner's. */
    private final java.util.Map<String, Long> agentApps = new java.util.concurrent.ConcurrentHashMap<>();

    /**
     * Whether an app has a task on the owner's screen and none on the agent screen: the owner took it. The
     * accessibility window list goes on naming the agent screen for such a task, so the task list is asked.
     */
    private boolean onlyOnOwnerScreen(String pkg) {
        try {
            int id = agentId();
            if (id < 0) return false;
            boolean onMain = false;
            int display = -1;
            boolean top = false;
            for (String line : exec("am", "stack", "list").split("\n")) {
                Matcher m = ROOT_TASK.matcher(line);
                if (m.find()) {
                    display = Integer.parseInt(m.group(2));
                    top = true;
                    continue;
                }
                Matcher t = TASK.matcher(line);
                if (!t.find() || !top) continue;
                top = false;
                if (!pkg.equals(t.group(2))) continue;
                if (display == id) return false;
                if (display == 0) onMain = true;
            }
            return onMain;
        } catch (Throwable t) {
            return false;
        }
    }

    private final java.util.concurrent.ExecutorService muter = java.util.concurrent.Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "pua-mute");
        t.setDaemon(true);
        return t;
    });

    private synchronized void unmute(String pkg) {
        String original = mutedAudio.get(pkg);
        if (original == null) return;
        String current = audioMode(pkg);
        if (current == null) return;
        // Only undo PUA's ignore. The owner may have chosen another mode during the session.
        if ("ignore".equals(current) && !setAudioMode(pkg, original)) return;
        mutedAudio.remove(pkg);
        rememberMuted();
    }

    private static final String MUTED_FILE = "/data/local/tmp/pua-android-muted";
    private String audioUser;
    private AtomicFile audioRecord;

    /** Persist the original modes before muting, keeping the last complete record across crashes. */
    private boolean rememberMuted() {
        if (mutedAudio.isEmpty()) {
            audioRecord.delete();
            return true;
        }
        StringBuilder b = new StringBuilder();
        for (java.util.Map.Entry<String, String> e : mutedAudio.entrySet()) {
            b.append(e.getKey()).append(' ').append(e.getValue()).append('\n');
        }
        FileOutputStream out = null;
        try {
            out = audioRecord.startWrite();
            out.write(b.toString().getBytes(StandardCharsets.UTF_8));
            audioRecord.finishWrite(out);
            return true;
        } catch (IOException e) {
            if (out != null) audioRecord.failWrite(out);
            System.out.println("could not save audio settings: " + e);
            return false;
        }
    }

    private synchronized void restoreLeftoverMutes() {
        audioUser = exec("am", "get-current-user").trim();
        if (!audioUser.matches("[0-9]+")) return;
        String path = "0".equals(audioUser) ? MUTED_FILE : MUTED_FILE + "-" + audioUser;
        audioRecord = new AtomicFile(new File(path));
        try (java.io.BufferedReader r = new java.io.BufferedReader(new java.io.InputStreamReader(
                audioRecord.openRead(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = r.readLine()) != null) {
                String[] parts = line.trim().split("\\s+");
                if (parts.length != 2 || !parts[0].matches("[\\w.]+")
                        || !parts[1].matches("allow|ignore|default|foreground|deny|errored")) {
                    throw new IOException("invalid saved audio setting");
                }
                mutedAudio.put(parts[0], "errored".equals(parts[1]) ? "deny" : parts[1]);
            }
        } catch (FileNotFoundException e) {
            if (!new File(path).exists()) return;
            audioRecord = null;
            System.out.println("could not open audio settings: " + e);
            return;
        } catch (IOException e) {
            mutedAudio.clear();
            audioRecord = null;
            System.out.println("could not read audio settings: " + e);
            return;
        }
        restoreAudio();
    }

    private synchronized void restoreAudio() {
        for (String pkg : new ArrayList<>(mutedAudio.keySet())) unmute(pkg);
    }

    private static String uidOf(String pkg) {
        Matcher m = Pattern.compile("uid:(\\d+)").matcher(exec("cmd", "package", "list", "packages", "-U", pkg));
        return m.find() ? m.group(1) : null;
    }

    /** True when the audio service lists a started player for the uid. */
    private static boolean playing(String uid) {
        for (String line : exec("dumpsys", "audio").split("\n")) {
            if (line.contains("u/pid:" + uid + "/") && line.contains("state:started")) return true;
        }
        return false;
    }

    /** Whether the phone is locked. Touches on any display are dropped while it is. */
    /** Set through "config" to try the paths for a locked phone without locking it. */
    static volatile boolean assumeLocked;

    static boolean keyguardLocked() {
        return assumeLocked || reallyLocked();
    }

    /** Whether the lock screen is up, whatever assumeLocked says. */
    static boolean reallyLocked() {
        try {
            IBinder b = (IBinder) Class.forName("android.os.ServiceManager").getMethod("getService", String.class).invoke(null, "window");
            Object wm = Class.forName("android.view.IWindowManager$Stub").getMethod("asInterface", IBinder.class).invoke(null, b);
            return (boolean) wm.getClass().getMethod("isKeyguardLocked").invoke(wm);
        } catch (Throwable t) {
            return false;
        }
    }

    private static void setImePolicy(int display, int policy) throws Exception {
        IBinder b = (IBinder) Class.forName("android.os.ServiceManager").getMethod("getService", String.class).invoke(null, "window");
        Object wm = Class.forName("android.view.IWindowManager$Stub").getMethod("asInterface", IBinder.class).invoke(null, b);
        wm.getClass().getMethod("setDisplayImePolicy", int.class, int.class).invoke(wm, display, policy);
    }

    /** Among the apps that take a link, the one with the closest match: the one a start goes to. */
    private static String bestHandler(String link) {
        String best = null;
        long bestMatch = -1;
        long match = 0;
        for (String line : exec("cmd", "package", "query-activities", "--brief", "-a", "android.intent.action.VIEW", "-d", link).split("\n")) {
            Matcher m = Pattern.compile("match=0x([0-9a-fA-F]+)").matcher(line);
            if (m.find()) {
                match = Long.parseLong(m.group(1), 16);
                continue;
            }
            String t = line.trim();
            if (t.contains("/") && !t.contains(" ") && match > bestMatch) {
                bestMatch = match;
                best = t;
            }
        }
        return best;
    }

    private static String lastLine(String out) {
        String[] lines = out.trim().split("\n");
        return lines[lines.length - 1].trim();
    }

    /** Starts an app or URL on a display. Returns details the agent may need, such as a borrowed task. */
    JSONObject open(String target, int display) throws Exception {
        JSONObject result = new JSONObject();
        List<String> cmd = new ArrayList<>();
        cmd.add("am");
        cmd.add("start");
        cmd.add("--display");
        cmd.add(String.valueOf(display));
        String pkg = null;
        String[] settings = Targets.settingsPage(target);
        if (target.trim().toLowerCase(Locale.ROOT).startsWith("settings:") && settings == null) {
            // No direct page by that name: open Settings itself, so the agent can go on from there in the same call.
            result.put("unknownSettingsPage", Targets.settingsPages());
            target = "com.android.settings";
        }
        boolean urlOpen = false;
        boolean browserLink = false;
        String component = null;
        List<String> shortcut = targets.shortcut(target);
        if (shortcut != null) {
            pkg = shortcut.remove(0);
            cmd.addAll(shortcut);
            if (Policy.isBlocked(pkg)) throw new RpcError("blocked_app", pkg + " is blocked for agents");
            result.put("package", pkg).put("shortcut", true);
        } else if (settings != null) {
            cmd.add("-a");
            cmd.add(settings[0]);
            pkg = settings[1];
            if (Policy.isBlocked(pkg)) throw new RpcError("blocked_app", pkg + " is blocked for agents");
            result.put("package", pkg);
        } else if (target.contains("://")) {
            cmd.add("-a");
            cmd.add("android.intent.action.VIEW");
            cmd.add("-d");
            cmd.add(target);
            // Browsers that open VIEW links in regular tabs can use this ID to reuse the caller's tab.
            cmd.add("--es");
            cmd.add("com.android.browser.application_id");
            cmd.add("dev.pua.android");
            // Find out which app takes the link, so the caller can wait for its window.
            String handler = lastLine(exec("cmd", "package", "resolve-activity", "--brief", "-a", "android.intent.action.VIEW", "-d", target));
            boolean chooser = handler.startsWith("android/");
            if (chooser) {
                // Several apps take this link (a YouTube link: YouTube and the browser), and the answer names the
                // system's chooser. Starting the link still goes to the best match, so that is the app to expect.
                String best = bestHandler(target);
                if (best != null) handler = best;
            }
            if (handler.contains("/")) {
                pkg = handler.substring(0, handler.indexOf('/'));
                if (Policy.isBlocked(pkg)) throw new RpcError("blocked_app", pkg + " would open this link, and it is blocked for agents");
                result.put("package", pkg);
            } else {
                throw new RpcError("no_app_for_link", "no app on the phone opens this link");
            }
            urlOpen = true;
            browserLink = !chooser && (target.regionMatches(true, 0, "https://", 0, 8)
                    || target.regionMatches(true, 0, "http://", 0, 7));
        } else {
            component = targets.resolve(target);
            pkg = component.substring(0, component.indexOf('/'));
            if (Policy.isBlocked(pkg)) {
                throw new RpcError("blocked_app", pkg + " is a banking, payment or password app and is blocked for agents. The owner can allow it in pua-android's config");
            }
            result.put("component", component).put("package", pkg);
        }
        // An app that was handed to the owner comes back as the same task, with whatever the owner did in it.
        Integer handed = pkg == null ? null : handedOff.remove(pkg);
        if (pkg != null) Automation.movedToOwner.remove(pkg);
        if (handed != null && display != 0 && display == agentId()) {
            for (int[] t : rootTasks()) {
                if (t[0] == handed && t[1] == 0) {
                    moveToDisplay(handed, display, true);
                    result.put("package", pkg).put("resumedAfterHandoff", true);
                    ownerUses.remove(pkg);
                    String note = muteForAgent(pkg);
                    if (note != null) result.put("audioNote", note);
                    return result;
                }
            }
        }
        boolean isolatedBrowser = display != 0 && ("com.android.chrome".equals(pkg) || SAMSUNG_BROWSER.equals(pkg))
                && (browserLink || (component != null && !target.contains("/")));
        Set<Integer> before = new HashSet<>();
        String browserStack = null;
        if (isolatedBrowser) {
            // The VIEW dispatcher in both browsers can move an existing owner task, even with MULTIPLE_TASK.
            browserStack = exec("am", "stack", "list");
            for (int[] t : rootTasks(browserStack)) if (t[1] == 0 && pkg.equals(taskPackage(t))) before.add(t[0]);
            if (browserLink && "com.android.chrome".equals(pkg)) {
                // A later browser action can reparent an owner task after the launch check has finished.
                borrowed.addAll(before);
                // A second tabbed activity can still select the URL in the owner's Chrome window.
                // A Custom Tab renders the agent's URL outside the regular tab model.
                cmd.add("-p");
                cmd.add(pkg);
                cmd.add("--esn");
                cmd.add("android.support.customtabs.extra.SESSION");
                cmd.add("--ei");
                cmd.add("android.support.customtabs.extra.TITLE_VISIBILITY");
                cmd.add("1"); // CustomTabsIntent.SHOW_PAGE_TITLE
                cmd.add("-f");
                cmd.add(String.valueOf(FLAG_NEW_TASK | FLAG_MULTIPLE_TASK));
            } else {
                if (component == null) component = targets.resolve(pkg);
                component = browserWindow(cmd, pkg, component, display, browserStack);
                result.put("component", component);
            }
        } else if (display != 0 && pkg != null && shortcut == null && !urlOpen) {
            for (int[] t : rootTasks()) if (t[1] == 0 && pkg.equals(taskPackage(t))) before.add(t[0]);
            cmd.add("-f");
            cmd.add(String.valueOf(FLAG_NEW_TASK | FLAG_MULTIPLE_TASK));
        }
        if (component != null) {
            cmd.add("-n");
            cmd.add(component);
        }
        String out = exec(cmd.toArray(new String[0]));
        if (!before.isEmpty()) {
            for (int[] t : rootTasks()) {
                if (t[1] == display && before.contains(t[0])) {
                    borrowed.add(t[0]);
                    if (isolatedBrowser) {
                        // A browser build may redirect even an explicit launch back to the owner's window.
                        boolean wasVisible = Pattern.compile("(?m)^\\s*taskId=" + t[0] + ": .* visible=true\\b")
                                .matcher(browserStack).find();
                        moveToMain(t[0], wasVisible);
                        throw new RpcError("browser_window_unavailable", "The browser reused the owner's window.");
                    }
                    result.put("movedFromMainScreen", true);
                }
            }
        }
        if (out.startsWith("Error") || out.contains("\nError") || out.contains("Exception occurred while executing")) {
            throw new RpcError("open_failed", out.trim());
        }
        if (display != 0 && display == agentId()) {
            // The agent asked for this app by name: it is the agent's again, until the owner uses it.
            if (pkg != null) ownerUses.remove(pkg);
            String note = muteForAgent(pkg);
            if (note != null) result.put("audioNote", note);
        }
        return result;
    }

    // ------------------------------------------------------------------ screenshots

    /** JPEG of a display, scaled so its width is at most maxWidth. */
    byte[] screenshot(int display, int maxWidth, int quality) throws Exception {
        Bitmap bmp;
        if (display == agentId() && agent != null) {
            bmp = agentFrame();
        } else {
            byte[] png = execBytes("screencap", "-p");
            bmp = BitmapFactory.decodeByteArray(png, 0, png.length);
            if (bmp == null) throw new RpcError("screenshot_failed", "screencap returned no image");
        }
        if (maxWidth > 0 && bmp.getWidth() > maxWidth) {
            int h = Math.round(bmp.getHeight() * (maxWidth / (float) bmp.getWidth()));
            bmp = Bitmap.createScaledBitmap(bmp, maxWidth, h, true);
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        bmp.compress(Bitmap.CompressFormat.JPEG, quality, out);
        return out.toByteArray();
    }

    private Bitmap agentFrame() throws RpcError {
        synchronized (frameLock) {
            if (latest == null) throw new RpcError("no_frame", "the agent display has not drawn a frame yet");
            Image.Plane plane = latest.getPlanes()[0];
            ByteBuffer buf = plane.getBuffer();
            int w = latest.getWidth();
            int h = latest.getHeight();
            int stridePixels = plane.getRowStride() / plane.getPixelStride();
            Bitmap full = Bitmap.createBitmap(stridePixels, h, Bitmap.Config.ARGB_8888);
            buf.rewind();
            full.copyPixelsFromBuffer(buf);
            return stridePixels == w ? full : Bitmap.createBitmap(full, 0, 0, w, h);
        }
    }

    // ------------------------------------------------------------------ tasks

    /** Choose a full browser window. Samsung publishes a separate singleTask activity for each window. */
    private static String browserWindow(List<String> cmd, String pkg, String launcher, int display, String stack) throws RpcError {
        ComponentName primary = ComponentName.unflattenFromString(launcher);
        if (primary == null || !pkg.equals(primary.getPackageName())) {
            throw new RpcError("open_failed", "No launcher activity for " + pkg);
        }
        Set<ComponentName> candidates = new LinkedHashSet<>();
        boolean samsung = SAMSUNG_BROWSER.equals(pkg);
        if (samsung) {
            String windows = exec("cmd", "package", "query-activities", "--components", "-a",
                    SAMSUNG_BROWSER + ".INTENT_NEW_TAB", "-p", pkg);
            for (String line : windows.split("\n")) {
                ComponentName c = ComponentName.unflattenFromString(line.trim());
                if (c != null && pkg.equals(c.getPackageName()) && !c.equals(primary)) candidates.add(c);
            }
        }
        candidates.add(primary);
        int onDisplay = -1;
        for (String line : stack.split("\n")) {
            Matcher root = ROOT_TASK.matcher(line);
            if (root.find()) {
                onDisplay = Integer.parseInt(root.group(2));
                continue;
            }
            Matcher task = TASK.matcher(line);
            if (!task.find() || !pkg.equals(task.group(2))) continue;
            ComponentName c = ComponentName.unflattenFromString(task.group(2) + "/" + task.group(3));
            if (!candidates.contains(c)) continue;
            if (onDisplay == display) {
                cmd.add("--task");
                cmd.add(task.group(1));
                cmd.add("-f");
                cmd.add(String.valueOf(FLAG_NEW_TASK));
                return c.flattenToShortString();
            }
            if (samsung) candidates.remove(c);
        }
        if (onDisplay < 0) throw new RpcError("browser_window_unavailable", "Could not inspect the active browser tasks.");
        if (candidates.isEmpty()) throw new RpcError("browser_window_unavailable",
                "All Samsung Internet windows are in use on another display.");
        cmd.add("-f");
        cmd.add(String.valueOf(FLAG_NEW_TASK | FLAG_MULTIPLE_TASK));
        return candidates.iterator().next().flattenToShortString();
    }

    private static final Pattern ROOT_TASK = Pattern.compile("^RootTask id=(\\d+) .*displayId=(\\d+)");
    private static final Pattern TASK = Pattern.compile("^\\s+taskId=(\\d+): ([^/\\s]+)/(\\S+)");
    private final List<String> lastTaskPackages = new ArrayList<>();

    /** Root tasks as [rootTaskId, displayId, index into lastTaskPackages]. */
    private List<int[]> rootTasks() {
        return rootTasks(exec("am", "stack", "list"));
    }

    private List<int[]> rootTasks(String stack) {
        List<int[]> tasks = new ArrayList<>();
        lastTaskPackages.clear();
        int[] current = null;
        for (String line : stack.split("\n")) {
            Matcher m = ROOT_TASK.matcher(line);
            if (m.find()) {
                current = new int[] {Integer.parseInt(m.group(1)), Integer.parseInt(m.group(2)), lastTaskPackages.size()};
                lastTaskPackages.add("");
                tasks.add(current);
                continue;
            }
            Matcher t = TASK.matcher(line);
            if (t.find() && current != null && lastTaskPackages.get(current[2]).isEmpty()) {
                lastTaskPackages.set(current[2], t.group(2));
            }
        }
        return tasks;
    }

    private String taskPackage(int[] task) {
        return lastTaskPackages.get(task[2]);
    }

    // ------------------------------------------------------------------ util

    Context context() throws Exception {
        if (context != null) return context;
        if (Looper.getMainLooper() == null) Looper.prepareMainLooper();
        Class<?> at = Class.forName("android.app.ActivityThread");
        Constructor<?> c = at.getDeclaredConstructor();
        c.setAccessible(true);
        Object thread = c.newInstance();
        Field cur = at.getDeclaredField("sCurrentActivityThread");
        cur.setAccessible(true);
        cur.set(null, thread);
        Field sys = at.getDeclaredField("mSystemThread");
        sys.setAccessible(true);
        sys.setBoolean(thread, true);
        // One UI's CompatSandbox reads ActivityThread.getConfiguration(), which needs a ConfigurationController.
        try {
            Class<?> ccClass = Class.forName("android.app.ConfigurationController");
            Class<?> internal = Class.forName("android.app.ActivityThreadInternal");
            Constructor<?> ccCtor = ccClass.getDeclaredConstructor(internal);
            ccCtor.setAccessible(true);
            Field cc = at.getDeclaredField("mConfigurationController");
            cc.setAccessible(true);
            cc.set(thread, ccCtor.newInstance(thread));
        } catch (Throwable t) {
            System.out.println("configuration controller workaround failed: " + t);
        }
        Method get = at.getDeclaredMethod("getSystemContext");
        context = new ShellContext((Context) get.invoke(thread));
        return context;
    }

    /** A context that reports itself as the shell package, which owns the virtual display. */
    private static final class ShellContext extends ContextWrapper {
        ShellContext(Context base) {
            super(base);
        }

        @Override
        public String getPackageName() {
            return "com.android.shell";
        }

        @Override
        public String getOpPackageName() {
            return "com.android.shell";
        }

        @Override
        public android.content.AttributionSource getAttributionSource() {
            return new android.content.AttributionSource.Builder(2000).setPackageName("com.android.shell").build();
        }

        @Override
        public Context getApplicationContext() {
            return this;
        }
    }

    static String exec(String... cmd) {
        try {
            return new String(execBytes(cmd), "UTF-8");
        } catch (Exception e) {
            return "Error: " + e;
        }
    }

    static byte[] execBytes(String... cmd) throws Exception {
        Process p = new ProcessBuilder(cmd).redirectErrorStream(true).start();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (InputStream in = p.getInputStream()) {
            byte[] buf = new byte[65536];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        }
        p.waitFor();
        return out.toByteArray();
    }

    static long now() {
        return SystemClock.uptimeMillis();
    }
}
