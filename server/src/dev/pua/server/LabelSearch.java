package dev.pua.server;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Finds the element an agent means by a label. Exact matches win over partial ones, and elements that take actions
 * over plain text. Where the label fits several elements equally well, it picks none: the first "Delete" of five
 * is a guess, and may delete something else than was meant.
 *
 * This class knows nothing of Android, so that it can be tested without a phone (server/test.sh).
 */
final class LabelSearch {

    /** One element of a screen, in reading order. */
    static final class Item {
        int ref;
        int window;
        int depth;
        String text = "";
        String desc = "";
        String hint = "";
        String flags = "";
        boolean inView = true;
        /** Where a link of a web page leads, or null. */
        String url;

        boolean takesText() {
            return flags.contains("e");
        }

        boolean tappable() {
            return flags.contains("c");
        }
    }

    /** At this score and above, an element is called what was asked for. Below it, it only contains the words. */
    static final int CALLED = 20;

    private static final int EXACT = 30;

    /** The best element, or null. */
    Item best;
    int score;
    /** What the best element says. */
    String matched;
    /** Labels that only contain the wanted words, for telling a single near match from a guess among several. */
    final Set<String> near = new LinkedHashSet<>();
    /** Rows whose first text is the first part of a joined label, when that is all that told them apart. */
    final List<Integer> sameStart = new ArrayList<>();
    /** The first part of a joined label ("Remove" of "Remove | Alice"), or null. */
    final String firstPart;
    /** Every element the label fits as well as the best one, when there are several, in reading order. */
    final List<Item> equals = new ArrayList<>();

    /** typing: the element is to take text, and not a tap. */
    LabelSearch(List<Item> items, String label, boolean typing) {
        // Agents copy labels from what a read showed them: with runs of spaces and line breaks made one space, and
        // long ones cut off with "…". Compare the same way, and take a cut-off label as the start of one.
        String wanted = squash(label);
        boolean cut = wanted.endsWith("…");
        if (cut) wanted = wanted.substring(0, wanted.length() - 1).trim();
        String[] parts = wanted.split(" \\| ");
        firstPart = parts.length > 1 ? parts[0].trim() : null;

        int[] scores = new int[items.size()];
        // The element that a tap on each one goes to: itself, or the one around it that can be tapped.
        int[] target = new int[items.size()];
        // Whether an element around it fits the label as well, by score.
        int[] above = new int[items.size()];
        int[] open = new int[64];
        Arrays.fill(open, -1);
        for (int i = 0; i < items.size(); i++) {
            Item n = items.get(i);
            if (i > 0 && items.get(i - 1).window != n.window) Arrays.fill(open, -1);
            int depth = Math.min(n.depth, open.length - 1);
            Arrays.fill(open, depth, open.length, -1);
            target[i] = i;
            boolean inTappable = false;
            for (int d = depth - 1; d >= 0; d--) {
                if (open[d] < 0) continue;
                above[i] = Math.max(above[i], Math.max(scores[open[d]], above[open[d]]));
                if (!inTappable && items.get(open[d]).tappable()) {
                    inTappable = true;
                    if (!n.tappable() && !n.takesText()) target[i] = open[d];
                }
            }
            open[depth] = i;

            int s = 0;
            String said = null;
            // Whether what matched is what is written in a text field, and not the field's name.
            boolean written = false;
            for (int k = 0; k < 3; k++) {
                String v = squash(k == 0 ? n.text : k == 1 ? n.desc : n.hint);
                if (v.isEmpty()) continue;
                int was = s;
                // An exact match always beats a partial one: "Search" must not pick "Voice search".
                if (v.equals(wanted)) s = Math.max(s, EXACT);
                // A row is shown as its texts joined ("Screen mode | Vivid"): its first text names it.
                else if (firstPart != null && v.equals(firstPart)) {
                    // The texts that follow it are the rest of the row: "Remove | Alice" is the row that goes on
                    // with Alice, not the first row that starts with Remove.
                    boolean wholeRow = true;
                    for (int p = 1; p < parts.length && wholeRow; p++) {
                        Item next = i + p < items.size() && items.get(i + p).window == n.window ? items.get(i + p) : null;
                        String nv = next == null ? "" : squash(next.text.isEmpty() ? next.desc : next.text);
                        wholeRow = nv.equals(parts[p].trim()) || (p == parts.length - 1 && cut && nv.startsWith(parts[p].trim()));
                    }
                    // A row that reads as asked is as good as an exact match. One that only starts that way stays
                    // below it whatever else speaks for it.
                    s = Math.max(s, wholeRow ? EXACT : EXACT - 4);
                    if (!wholeRow) sameStart.add(n.ref);
                } else if (cut && wanted.length() >= 20 && v.startsWith(wanted)) s = Math.max(s, 25);
                else if (v.equalsIgnoreCase(wanted)) s = Math.max(s, CALLED);
                else if (v.toLowerCase().contains(wanted.toLowerCase())) {
                    s = Math.max(s, 10);
                    near.add(v.length() > 60 ? v.substring(0, 60) + "…" : v);
                }
                if (s > was) {
                    said = v;
                    written = k == 0 && n.takesText();
                }
            }
            if (s == 0) continue;
            // Something that takes the action beats plain text with the same words, and so does the text of a
            // button over a heading: the word "Lap" on the Lap button, not the "Lap" above the lap times. A field
            // is what takes text. For a tap, what is written in a field is not its name: "7" is the key, not the
            // calculator's display that shows a 7.
            if (n.takesText()) s += typing ? 4 : written ? 1 : 3;
            else if (n.tappable()) s += 3;
            else if (inTappable) s += 2;
            scores[i] = s;
            if (s > score) {
                score = s;
                best = n;
                matched = said;
            }
        }
        if (best != null && score >= CALLED) alike(items, scores, target, above);
    }

    /** Collects the elements the label fits equally well, and settles the cases where that is no real question. */
    private void alike(List<Item> items, int[] scores, int[] target, int[] above) {
        Set<Integer> targets = new LinkedHashSet<>();
        Set<String> urls = new LinkedHashSet<>();
        List<Item> found = new ArrayList<>();
        for (int i = 0; i < items.size(); i++) {
            Item n = items.get(i);
            // Only in the same window: a dialog is in front of the buttons behind it. A field and a button of one
            // name are not mixed up with each other.
            if (scores[i] != score || n.window != best.window || n.takesText() != best.takesText()) continue;
            // An element inside one that fits as well is a part of it, and two texts on one button are one button.
            if (above[i] >= score || !targets.add(target[i])) continue;
            // A picture and a title that link to the same page are one link.
            if (n.url != null && !urls.add(n.url)) continue;
            found.add(n);
        }
        if (found.size() < 2) return;
        // A web page lists what is scrolled out of view too. The one in view is the one the agent saw.
        List<Item> inView = new ArrayList<>();
        for (Item n : found) if (n.inView) inView.add(n);
        if (inView.size() == 1) {
            best = inView.get(0);
            return;
        }
        equals.addAll(inView.isEmpty() ? found : inView);
    }

    /** Text with every run of whitespace (also no-break and thin spaces) made one space, and trimmed. */
    static String squash(String s) {
        return s.replaceAll("[\\s\\u00a0\\u2000-\\u200b\\u202f\\u3000\\ufeff]+", " ").trim();
    }
}
