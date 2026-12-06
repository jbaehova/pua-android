package dev.pua.server;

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

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.HashSet;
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

    private Context context;
    private VirtualDisplay agent;
    private ImageReader reader;
    private HandlerThread readerThread;
    private Image latest;
    private final Object frameLock = new Object();

    /** Root tasks that belonged to the main display before an app launch moved them to the agent display. */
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
        int id = agentId();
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
        if (agent == null) return;
        int id = agentId();
        for (int[] task : rootTasks()) {
            if (task[1] != id) continue;
            if (borrowed.contains(task[0])) moveBackUnderneath(task[0]);
            else exec("am", "stack", "remove", String.valueOf(task[0]));
        }
        borrowed.clear();
        restoreAudio();
        agent.release();
        agent = null;
        // Some tasks (Settings, seen twice on One UI 9) outlive both the removal above and the display release,
        // and keep the display alive in WindowManager. Sweep for them until none is left.
        for (int attempt = 0; attempt < 6; attempt++) {
            SystemClock.sleep(attempt == 0 ? 200 : 300);
            boolean left = false;
            for (int[] task : rootTasks()) {
                if (task[1] != id) continue;
                left = true;
                exec("am", "stack", "remove", String.valueOf(task[0]));
            }
            if (!left) break;
        }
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
                String mode = mutedAudio.remove(pkg);
                if (mode != null) exec("appops", "set", pkg, "PLAY_AUDIO", mode);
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
    private final java.util.Map<String, String> mutedAudio = new java.util.HashMap<>();

    /**
     * Mutes an app opened on the agent screen, so it does not play sound through the owner's speaker. Skipped
     * when the owner is already playing sound from the same app, since the mute would cover the owner's copy too.
     * Returns a note for the agent, or null.
     */
    String muteForAgent(String pkg) {
        if (pkg == null || mutedAudio.containsKey(pkg)) return null;
        String uid = uidOf(pkg);
        if (uid != null && playing(uid)) {
            return "Sound from " + pkg + " is not muted, because the owner is playing sound from it";
        }
        String before = exec("appops", "get", pkg, "PLAY_AUDIO").trim();
        String mode = "default";
        Matcher m = Pattern.compile("PLAY_AUDIO: (\\w+)").matcher(before);
        if (m.find()) mode = m.group(1);
        exec("appops", "set", pkg, "PLAY_AUDIO", "ignore");
        mutedAudio.put(pkg, mode);
        return null;
    }

    private void restoreAudio() {
        for (java.util.Map.Entry<String, String> e : mutedAudio.entrySet()) {
            exec("appops", "set", e.getKey(), "PLAY_AUDIO", e.getValue());
        }
        mutedAudio.clear();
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
    static boolean keyguardLocked() {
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

    // ------------------------------------------------------------------ apps

    JSONArray apps() throws Exception {
        PackageManager pm = context().getPackageManager();
        Intent launcher = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER);
        JSONArray out = new JSONArray();
        Set<String> seen = new HashSet<>();
        for (ResolveInfo ri : pm.queryIntentActivities(launcher, 0)) {
            String pkg = ri.activityInfo.packageName;
            if (!seen.add(pkg)) continue;
            out.put(new JSONObject().put("pkg", pkg).put("label", String.valueOf(ri.loadLabel(pm))));
        }
        return out;
    }

    /** Common names that do not match an app's label, mapped to packages to try in order. */
    private static final String[][] ALIASES = {
            {"calendar", "com.samsung.android.calendar", "com.google.android.calendar"},
            {"캘린더", "com.samsung.android.calendar", "com.google.android.calendar"},
            {"달력", "com.samsung.android.calendar", "com.google.android.calendar"},
            {"keep", "com.google.android.keep"},
            {"notes", "com.samsung.android.app.notes", "com.google.android.keep"},
            {"memo", "com.samsung.android.app.notes", "com.google.android.keep"},
            {"메모", "com.samsung.android.app.notes", "com.google.android.keep"},
            {"노트", "com.samsung.android.app.notes", "com.google.android.keep"},
            {"clock", "com.sec.android.app.clockpackage", "com.google.android.deskclock"},
            {"alarm", "com.sec.android.app.clockpackage", "com.google.android.deskclock"},
            {"timer", "com.sec.android.app.clockpackage", "com.google.android.deskclock"},
            {"시계", "com.sec.android.app.clockpackage", "com.google.android.deskclock"},
            {"알람", "com.sec.android.app.clockpackage", "com.google.android.deskclock"},
            {"calculator", "com.sec.android.app.popupcalculator", "com.google.android.calculator"},
            {"계산기", "com.sec.android.app.popupcalculator", "com.google.android.calculator"},
            {"settings", "com.android.settings"},
            {"설정", "com.android.settings"},
            {"camera", "com.sec.android.app.camera", "com.google.android.GoogleCamera"},
            {"카메라", "com.sec.android.app.camera"},
            {"gallery", "com.sec.android.gallery3d", "com.google.android.apps.photos"},
            {"갤러리", "com.sec.android.gallery3d"},
            {"messages", "com.samsung.android.messaging", "com.google.android.apps.messaging"},
            {"메시지", "com.samsung.android.messaging", "com.google.android.apps.messaging"},
            {"phone", "com.samsung.android.dialer", "com.google.android.dialer"},
            {"전화", "com.samsung.android.dialer", "com.google.android.dialer"},
            {"contacts", "com.samsung.android.app.contacts", "com.google.android.contacts"},
            {"연락처", "com.samsung.android.app.contacts"},
            {"files", "com.sec.android.app.myfiles", "com.google.android.apps.nbu.files"},
            {"내 파일", "com.sec.android.app.myfiles"},
            {"browser", "com.sec.android.app.sbrowser", "com.android.chrome"},
            {"chrome", "com.android.chrome"},
            {"youtube", "com.google.android.youtube"},
            {"유튜브", "com.google.android.youtube"},
            {"kakaotalk", "com.kakao.talk"},
            {"kakao talk", "com.kakao.talk"},
            {"카카오톡", "com.kakao.talk"},
            {"카톡", "com.kakao.talk"},
            {"naver map", "com.nhn.android.nmap"},
            {"naver maps", "com.nhn.android.nmap"},
            {"네이버 지도", "com.nhn.android.nmap"},
            {"네이버지도", "com.nhn.android.nmap"},
            {"naver", "com.nhn.android.search"},
            {"네이버", "com.nhn.android.search"},
            {"coupang", "com.coupang.mobile"},
            {"쿠팡", "com.coupang.mobile"},
            {"baemin", "com.sampleapp"},
            {"배민", "com.sampleapp"},
            {"배달의민족", "com.sampleapp"},
    };

    /** Settings pages that open directly, as settings:NAME. */
    private static final String[][] SETTINGS_PAGES = {
            {"display", "android.settings.DISPLAY_SETTINGS"},
            {"wifi", "android.settings.WIFI_SETTINGS"},
            {"bluetooth", "android.settings.BLUETOOTH_SETTINGS"},
            {"sound", "android.settings.SOUND_SETTINGS"},
            {"notifications", "android.settings.NOTIFICATION_SETTINGS"},
            {"battery", "android.intent.action.POWER_USAGE_SUMMARY"},
            {"apps", "android.settings.MANAGE_APPLICATIONS_SETTINGS"},
            {"location", "android.settings.LOCATION_SOURCE_SETTINGS"},
            {"date", "android.settings.DATE_SETTINGS"},
            {"language", "android.settings.LOCALE_SETTINGS"},
            {"accessibility", "android.settings.ACCESSIBILITY_SETTINGS"},
            {"security", "android.settings.SECURITY_SETTINGS"},
            {"storage", "android.settings.INTERNAL_STORAGE_SETTINGS"},
            {"developer", "android.settings.APPLICATION_DEVELOPMENT_SETTINGS"},
            {"airplane", "android.settings.AIRPLANE_MODE_SETTINGS"},
            {"data", "android.settings.DATA_USAGE_SETTINGS"},
            {"nfc", "android.settings.NFC_SETTINGS"},
            {"about", "android.settings.DEVICE_INFO_SETTINGS"},
            {"update", "android.settings.SYSTEM_UPDATE_SETTINGS"},
            {"keyboard", "android.settings.INPUT_METHOD_SETTINGS"},
            {"privacy", "android.settings.PRIVACY_SETTINGS"},
            {"dnd", "android.settings.ZEN_MODE_SETTINGS"},
            {"vpn", "android.settings.VPN_SETTINGS"},
            {"hotspot", "android.settings.TETHER_SETTINGS"},
            {"accounts", "android.settings.SYNC_SETTINGS"},
            {"default-apps", "android.settings.MANAGE_DEFAULT_APPS_SETTINGS"},
    };

    static String settingsAction(String target) {
        String t = target.trim().toLowerCase(Locale.ROOT);
        if (!t.startsWith("settings:")) return null;
        String page = t.substring("settings:".length()).trim();
        for (String[] e : SETTINGS_PAGES) if (e[0].equals(page)) return e[1];
        return null;
    }

    static String settingsPages() {
        StringBuilder b = new StringBuilder();
        for (String[] e : SETTINGS_PAGES) b.append(b.length() == 0 ? "" : ", ").append("settings:").append(e[0]);
        return b.toString();
    }

    private static String normalize(String s) {
        String t = s.trim().toLowerCase(Locale.ROOT);
        for (String prefix : new String[] {"google ", "samsung ", "galaxy "}) {
            if (t.startsWith(prefix)) t = t.substring(prefix.length());
        }
        if (t.endsWith(" app")) t = t.substring(0, t.length() - 4);
        return t.trim();
    }

    /**
     * Finds the launcher component for a package, an app label or a common name. Tries, in order: the package,
     * the exact label, the label without a "Google" or "Samsung" prefix, an alias, then the best word overlap.
     * When nothing fits, the error lists the closest apps so the agent does not need another call.
     */
    String resolve(String target) throws Exception {
        if (target.contains("/")) return target;
        PackageManager pm = context().getPackageManager();
        Intent launcher = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER);
        List<ResolveInfo> all = pm.queryIntentActivities(launcher, 0);
        String exact = target.trim().toLowerCase(Locale.ROOT);
        String wanted = normalize(target);
        List<String> labels = new ArrayList<>();
        for (ResolveInfo ri : all) labels.add(String.valueOf(ri.loadLabel(pm)));
        for (int i = 0; i < all.size(); i++) {
            ResolveInfo ri = all.get(i);
            String label = labels.get(i).trim().toLowerCase(Locale.ROOT);
            if (ri.activityInfo.packageName.equals(target.trim()) || label.equals(exact)) return component(ri);
        }
        for (int i = 0; i < all.size(); i++) {
            if (normalize(labels.get(i)).equals(wanted)) return component(all.get(i));
        }
        for (String[] alias : ALIASES) {
            if (!alias[0].equals(wanted) && !alias[0].equals(exact)) continue;
            for (int k = 1; k < alias.length; k++) {
                for (ResolveInfo ri : all) if (ri.activityInfo.packageName.equals(alias[k])) return component(ri);
            }
        }
        // Word overlap between the request and each label, as a last guess.
        String[] words = wanted.split("[\\s_-]+");
        int bestScore = 0;
        ResolveInfo best = null;
        List<String> close = new ArrayList<>();
        for (int i = 0; i < all.size(); i++) {
            String label = normalize(labels.get(i));
            String pkg = all.get(i).activityInfo.packageName.toLowerCase(Locale.ROOT);
            int score = 0;
            for (String w : words) {
                if (w.length() < 2) continue;
                if (label.contains(w)) score += 2;
                else if (pkg.contains(w)) score += 1;
            }
            if (score > 0) close.add(labels.get(i) + " (" + all.get(i).activityInfo.packageName + ")");
            if (score > bestScore) {
                bestScore = score;
                best = all.get(i);
            }
        }
        if (best != null && bestScore >= 2 && close.size() == 1) return component(best);
        String hint = close.isEmpty() ? "Call apps to list installed apps" : "Closest: " + String.join(", ", close.subList(0, Math.min(5, close.size())));
        throw new RpcError("app_not_found", "no installed app matches \"" + target + "\". " + hint);
    }

    private static String component(ResolveInfo ri) {
        return ri.activityInfo.packageName + "/" + ri.activityInfo.name;
    }

    private static final String[] DAY_NAMES = {"sun", "mon", "tue", "wed", "thu", "fri", "sat"};

    /**
     * Shortcuts that fill in an app's form through a standard Android intent, so the agent does not have to walk
     * through it: alarm:07:30?days=mon,tue&label=x, timer:180 (seconds, or 3m), and
     * event:?title=x&start=2026-12-06T15:00&end=2026-12-06T16:00&location=y (local time).
     * Returns the package that handles it followed by the "am start" arguments, or null for other targets.
     */
    private List<String> shortcut(String target) throws Exception {
        String t = target.trim();
        String lower = t.toLowerCase(Locale.ROOT);
        String kind = lower.startsWith("alarm:") ? "alarm" : lower.startsWith("timer:") ? "timer" : lower.startsWith("event:") ? "event" : null;
        if (kind == null) return null;
        String rest = t.substring(kind.length() + 1);
        String head = rest;
        java.util.Map<String, String> q = new java.util.HashMap<>();
        int qm = rest.indexOf('?');
        if (qm >= 0) {
            head = rest.substring(0, qm);
            for (String pair : rest.substring(qm + 1).split("&")) {
                int eq = pair.indexOf('=');
                if (eq <= 0) continue;
                String value = pair.substring(eq + 1);
                try {
                    value = java.net.URLDecoder.decode(value.replace("+", "%2B"), "UTF-8");
                } catch (Exception ignored) {
                }
                q.put(pair.substring(0, eq).trim().toLowerCase(Locale.ROOT), value);
            }
        }
        List<String> a = new ArrayList<>();
        if (kind.equals("timer")) {
            Matcher m = Pattern.compile("^(?:(\\d+)h)?(?:(\\d+)m)?(?:(\\d+)s?)?$").matcher(head.trim().toLowerCase(Locale.ROOT));
            int seconds = 0;
            if (m.matches()) {
                if (m.group(1) != null) seconds += Integer.parseInt(m.group(1)) * 3600;
                if (m.group(2) != null) seconds += Integer.parseInt(m.group(2)) * 60;
                if (m.group(3) != null) seconds += Integer.parseInt(m.group(3));
            }
            if (seconds <= 0) throw new RpcError("bad_shortcut", "write a timer as timer:180 (seconds) or timer:3m");
            a.add(packageOf("clock"));
            a.addAll(java.util.Arrays.asList("-a", "android.intent.action.SET_TIMER",
                    "--ei", "android.intent.extra.alarm.LENGTH", String.valueOf(seconds),
                    "--ez", "android.intent.extra.alarm.SKIP_UI", "false"));
            if (q.containsKey("label")) a.addAll(java.util.Arrays.asList("--es", "android.intent.extra.alarm.MESSAGE", q.get("label")));
            return a;
        }
        if (kind.equals("alarm")) {
            Matcher m = Pattern.compile("^(\\d{1,2}):(\\d{2})$").matcher(head.trim());
            if (!m.matches() || Integer.parseInt(m.group(1)) > 23 || Integer.parseInt(m.group(2)) > 59) {
                throw new RpcError("bad_shortcut", "write an alarm as alarm:07:30, with ?days=mon,tue,wed or weekdays, weekend, daily");
            }
            a.add(packageOf("clock"));
            a.addAll(java.util.Arrays.asList("-a", "android.intent.action.SET_ALARM",
                    "--ei", "android.intent.extra.alarm.HOUR", String.valueOf(Integer.parseInt(m.group(1))),
                    "--ei", "android.intent.extra.alarm.MINUTES", String.valueOf(Integer.parseInt(m.group(2))),
                    "--ez", "android.intent.extra.alarm.SKIP_UI", "false"));
            String days = q.containsKey("days") ? q.get("days").toLowerCase(Locale.ROOT) : "";
            days = days.replace("weekdays", "mon,tue,wed,thu,fri").replace("weekend", "sat,sun")
                    .replace("everyday", "daily").replace("daily", "sun,mon,tue,wed,thu,fri,sat");
            List<String> numbers = new ArrayList<>();
            for (String d : days.split("[,\\s]+")) {
                for (int i = 0; i < DAY_NAMES.length; i++) {
                    if (d.startsWith(DAY_NAMES[i]) && !numbers.contains(String.valueOf(i + 1))) numbers.add(String.valueOf(i + 1));
                }
            }
            if (!days.isEmpty() && numbers.isEmpty()) throw new RpcError("bad_shortcut", "days must be names such as mon,tue or weekdays, weekend, daily");
            if (!numbers.isEmpty()) a.addAll(java.util.Arrays.asList("--eial", "android.intent.extra.alarm.DAYS", String.join(",", numbers)));
            if (q.containsKey("label")) a.addAll(java.util.Arrays.asList("--es", "android.intent.extra.alarm.MESSAGE", q.get("label")));
            return a;
        }
        // event
        if (!q.containsKey("start")) throw new RpcError("bad_shortcut", "write an event as event:?title=x&start=2026-12-06T15:00&end=2026-12-06T16:00&location=y");
        long begin;
        long end;
        try {
            java.time.ZoneId zone = java.time.ZoneId.systemDefault();
            begin = java.time.LocalDateTime.parse(q.get("start")).atZone(zone).toInstant().toEpochMilli();
            end = q.containsKey("end") ? java.time.LocalDateTime.parse(q.get("end")).atZone(zone).toInstant().toEpochMilli() : begin + 3_600_000L;
        } catch (Exception e) {
            throw new RpcError("bad_shortcut", "start and end must look like 2026-12-06T15:00, in the phone's local time");
        }
        String calendar = packageOf("calendar");
        a.add(calendar);
        a.addAll(java.util.Arrays.asList("-p", calendar, "-a", "android.intent.action.INSERT", "-d", "content://com.android.calendar/events",
                "--el", "beginTime", String.valueOf(begin), "--el", "endTime", String.valueOf(end)));
        if (q.containsKey("title")) a.addAll(java.util.Arrays.asList("--es", "title", q.get("title")));
        if (q.containsKey("location")) a.addAll(java.util.Arrays.asList("--es", "eventLocation", q.get("location")));
        return a;
    }

    private static String lastLine(String out) {
        String[] lines = out.trim().split("\n");
        return lines[lines.length - 1].trim();
    }

    private String packageOf(String app) throws Exception {
        String component = resolve(app);
        return component.substring(0, component.indexOf('/'));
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
        String settings = settingsAction(target);
        if (target.trim().toLowerCase(Locale.ROOT).startsWith("settings:") && settings == null) {
            // No direct page by that name: open Settings itself, so the agent can go on from there in the same call.
            result.put("unknownSettingsPage", settingsPages());
            target = "com.android.settings";
        }
        boolean urlOpen = false;
        List<String> shortcut = shortcut(target);
        if (shortcut != null) {
            pkg = shortcut.remove(0);
            cmd.addAll(shortcut);
            if (Policy.isBlocked(pkg)) throw new RpcError("blocked_app", pkg + " is blocked for agents");
            result.put("package", pkg).put("shortcut", true);
        } else if (settings != null) {
            cmd.add("-a");
            cmd.add(settings);
            pkg = "com.android.settings";
            result.put("package", pkg);
        } else if (target.contains("://")) {
            cmd.add("-a");
            cmd.add("android.intent.action.VIEW");
            cmd.add("-d");
            cmd.add(target);
            // Find out which app takes the link, so the caller can wait for its window.
            String handler = lastLine(exec("cmd", "package", "resolve-activity", "--brief", "-a", "android.intent.action.VIEW", "-d", target));
            if (handler.contains("/")) {
                pkg = handler.substring(0, handler.indexOf('/'));
                if (Policy.isBlocked(pkg)) throw new RpcError("blocked_app", pkg + " would open this link, and it is blocked for agents");
                result.put("package", pkg);
            } else {
                throw new RpcError("no_app_for_link", "no app on the phone opens this link");
            }
            urlOpen = true;
        } else {
            String component = resolve(target);
            pkg = component.substring(0, component.indexOf('/'));
            if (Policy.isBlocked(pkg)) {
                throw new RpcError("blocked_app", pkg + " is a banking, payment or password app and is blocked for agents. The owner can allow it in pua-android's config");
            }
            cmd.add("-n");
            cmd.add(component);
            result.put("component", component).put("package", pkg);
        }
        Set<Integer> before = new HashSet<>();
        if (display != 0 && pkg != null && shortcut == null && !urlOpen) {
            for (int[] t : rootTasks()) if (t[1] == 0 && pkg.equals(taskPackage(t))) before.add(t[0]);
            // Ask for a separate task, so the owner's own task of this app stays on their screen.
            cmd.add("-f");
            cmd.add(String.valueOf(FLAG_NEW_TASK | FLAG_MULTIPLE_TASK));
        }
        // An app that was handed to the owner comes back as the same task, with whatever the owner did in it.
        Integer handed = pkg == null ? null : handedOff.remove(pkg);
        if (pkg != null) Automation.movedToOwner.remove(pkg);
        if (handed != null && display != 0 && display == agentId()) {
            for (int[] t : rootTasks()) {
                if (t[0] == handed && t[1] == 0) {
                    moveToDisplay(handed, display, true);
                    result.put("package", pkg).put("resumedAfterHandoff", true);
                    String note = muteForAgent(pkg);
                    if (note != null) result.put("audioNote", note);
                    return result;
                }
            }
        }
        String out = exec(cmd.toArray(new String[0]));
        if (out.contains("Error")) throw new RpcError("open_failed", out.trim());
        if (!before.isEmpty()) {
            for (int[] t : rootTasks()) {
                if (t[1] == display && before.contains(t[0])) {
                    borrowed.add(t[0]);
                    result.put("movedFromMainScreen", true);
                }
            }
        }
        if (display != 0 && display == agentId()) {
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

    private static final Pattern ROOT_TASK = Pattern.compile("^RootTask id=(\\d+) .*displayId=(\\d+)");
    private static final Pattern TASK = Pattern.compile("^\\s+taskId=(\\d+): ([^/\\s]+)/");
    private final List<String> lastTaskPackages = new ArrayList<>();

    /** Root tasks as [rootTaskId, displayId, index into lastTaskPackages]. */
    private List<int[]> rootTasks() {
        List<int[]> tasks = new ArrayList<>();
        lastTaskPackages.clear();
        int[] current = null;
        for (String line : exec("am", "stack", "list").split("\n")) {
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

    private Context context() throws Exception {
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
