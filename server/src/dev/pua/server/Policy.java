package dev.pua.server;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Limits the owner sets on the host. Enforced here, on the phone side, so that no tool call (act, batch, a tap by
 * coordinates) can get around them. The agent has no method to change them; the host sends them once per connection.
 */
final class Policy {

    private static final Set<String> blocked = new HashSet<>();
    private static final Set<String> messaging = new HashSet<>();
    private static final Set<String> allowSendIn = new HashSet<>();
    private static boolean allowRisky = false;

    /** Buttons that pay, buy, order or move money. Matched against a button's whole label. */
    private static final Pattern RISKY = Pattern.compile(
            // Paying and ordering, and what commits the owner without a payment step: booking a ticket or a room,
            // calling a taxi. Words that only name a section ("예약 탭", "예약내역") do not end in one of these.
            "^(.{0,12}(결제|구매|주문하기|주문 하기|송금|이체|입금|충전하기|후원하기|바로구매|구매하기|결제하기"
                    + "|예매|예매하기|예약하기|예약 하기|바로예약|바로 예약|예약 확정|호출하기|택시 호출|배달 주문)"
                    + "|(pay|pay now|buy|buy now|place order|order now|purchase|checkout|check out|confirm payment|send money"
                    + "|transfer|subscribe|donate|book now|reserve now|request ride)( \\S+)?)$",
            Pattern.CASE_INSENSITIVE);

    private static final Pattern SEND = Pattern.compile("^(send|전송|보내기|send message|메시지 보내기)$", Pattern.CASE_INSENSITIVE);

    /** One-time codes next to words that announce them. */
    private static final Pattern CODE_CONTEXT = Pattern.compile(
            "(인증|확인 ?번호|승인 ?번호|보안 ?코드|코드|verification|verify|one[- ]time|otp|passcode|security code|code)",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern CODE = Pattern.compile("(?<![\\d.,:])\\d{4,8}(?![\\d.,:])");

    private Policy() {
    }

    static synchronized void set(JSONObject p) {
        blocked.clear();
        messaging.clear();
        allowSendIn.clear();
        add(blocked, p.optJSONArray("blockedPackages"));
        add(messaging, p.optJSONArray("messagingPackages"));
        add(allowSendIn, p.optJSONArray("allowSendIn"));
        allowRisky = p.optBoolean("allowRisky", false);
    }

    private static void add(Set<String> set, JSONArray a) {
        if (a == null) return;
        for (int i = 0; i < a.length(); i++) set.add(a.optString(i).trim());
    }

    static synchronized boolean isBlocked(String pkg) {
        return pkg != null && blocked.contains(pkg);
    }

    static synchronized boolean isMessaging(String pkg) {
        return pkg != null && messaging.contains(pkg);
    }

    static synchronized boolean sendAllowedIn(Set<String> textsOnScreen) {
        for (String t : textsOnScreen) if (allowSendIn.contains(t.trim())) return true;
        return false;
    }

    /** Throws when tapping an element with this label needs the owner. */
    static synchronized void checkTap(String pkg, String label, Set<String> textsOnScreen) throws RpcError {
        if (isBlocked(pkg)) {
            throw new RpcError("blocked_app", pkg + " is blocked for agents. The owner can allow it in pua-android's config");
        }
        String l = label == null ? "" : label.trim().replaceAll("\\s+", " ");
        if (!allowRisky && !l.isEmpty() && RISKY.matcher(l).matches()) {
            throw new RpcError("needs_owner", "\"" + l + "\" looks like a payment, order, booking or money transfer. Ask the owner to do this step on the phone");
        }
        if (isMessaging(pkg) && SEND.matcher(l).matches() && !sendAllowedIn(textsOnScreen)) {
            throw new RpcError("needs_owner", "sending messages is only allowed in chats the owner listed in pua-android's config. Ask the owner to send it");
        }
    }

    /** Replaces one-time codes in text that talks about codes. */
    static String mask(String text) {
        if (text == null || text.length() < 4 || !CODE_CONTEXT.matcher(text).find()) return text;
        Matcher m = CODE.matcher(text);
        if (!m.find()) return text;
        return m.replaceAll("[code hidden]");
    }

    static String lower(String s) {
        return s == null ? "" : s.toLowerCase(Locale.ROOT);
    }
}
