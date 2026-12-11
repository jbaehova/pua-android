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
 * What open can be asked for: an app by name, package or common alias, a settings page, or a shortcut that
 * fills in an alarm, a timer or a calendar event.
 */
final class Targets {

    private final Displays displays;

    Targets(Displays displays) {
        this.displays = displays;
    }

    JSONArray apps() throws Exception {
        PackageManager pm = displays.context().getPackageManager();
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
            {"play store", "com.android.vending"},
            {"플레이 스토어", "com.android.vending"},
            {"플레이스토어", "com.android.vending"},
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
            {"battery", "com.samsung.android.sm.ACTION_BATTERY", "android.intent.action.POWER_USAGE_SUMMARY"},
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

    /**
     * The intent action and the package behind settings:NAME, or null when there is no such page. A page can list
     * several actions, a phone maker's own first: the first one this phone has is used.
     */
    static String[] settingsPage(String target) {
        String t = target.trim().toLowerCase(Locale.ROOT);
        if (!t.startsWith("settings:")) return null;
        String page = t.substring("settings:".length()).trim();
        for (String[] e : SETTINGS_PAGES) {
            if (!e[0].equals(page)) continue;
            for (int i = 1; i < e.length; i++) {
                String[] lines = Displays.exec("cmd", "package", "resolve-activity", "--brief", "-a", e[i]).trim().split("\n");
                String handler = lines[lines.length - 1].trim();
                if (handler.contains("/")) return new String[] {e[i], handler.substring(0, handler.indexOf('/'))};
            }
        }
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
        PackageManager pm = displays.context().getPackageManager();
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
            // An app whose label is in another script is asked for by the name in its package: "musinsa" for
            // 무신사 (com.musinsa.store). That counts as much as a word of the label does, and so does a longer word
            // that such a name starts with: "hollys" for 할리스 (com.kr.hollyscoffee).
            List<String> names = names(pkg);
            int score = 0;
            for (String w : words) {
                if (w.length() < 2) continue;
                boolean startsName = false;
                if (w.length() >= 5) for (String name : names) startsName |= name.startsWith(w);
                if (label.contains(w) || (w.length() >= 3 && names.contains(w)) || startsName) score += 2;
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

    private static final List<String> DOMAIN_PARTS = java.util.Arrays.asList(
            "com", "net", "org", "co", "kr", "io", "me", "app", "jp", "us", "de", "uk", "edu", "ac", "or", "ne", "go", "dev", "ai", "tv");

    /**
     * The parts of a package name that name the maker or the app: "musinsa" in com.musinsa.store, "yanolja" in
     * com.cultsotry.yanolja.nativeapp. The domain ending is left out, and so is the last part when there are
     * others, since that one mostly says what kind of thing it is (store, browser, search).
     */
    static List<String> names(String pkg) {
        List<String> names = new ArrayList<>();
        for (String part : pkg.split("\\.")) {
            if (!DOMAIN_PARTS.contains(part)) names.add(part);
        }
        if (names.size() > 1) names.remove(names.size() - 1);
        return names;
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
    List<String> shortcut(String target) throws Exception {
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

    private String packageOf(String app) throws Exception {
        String component = resolve(app);
        return component.substring(0, component.indexOf('/'));
    }
}
