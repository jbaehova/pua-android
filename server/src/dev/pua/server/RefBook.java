package dev.pua.server;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Decides which ref each element of a read gets. A ref stands for what the agent was shown, and stays with it.
 *
 * Most elements keep the view they are, so their ref goes by the view. A list is different: it reuses its row
 * views, and after a scroll, a deletion or a new message the view that showed one row shows another. There a ref
 * goes by the row: it moves to the view that shows its row now, and it is gone when no view does. Without that,
 * "Remove" next to Alice could become "Remove" next to Carol between two calls.
 *
 * This class knows nothing of Android, so that it can be tested without a phone (server/test.sh).
 */
final class RefBook {

    /** One row of a list. */
    static final class Row {
        /** The row's view, and the list it is in. */
        final String view;
        final String list;
        /** The row's place and the length of the list, as the list tells them, or null when it does not. */
        final String where;
        /** The row of an outer list that this row's list is in, or null. */
        final Row outer;
        /** What the row says, in reading order. */
        final List<String> labels = new ArrayList<>();
        /** The first thing it says that no other row of the list says, or null. */
        String identity;

        Row(String view, String list, String where, Row outer) {
            this.view = view;
            this.list = list;
            this.where = where;
            this.outer = outer;
        }

        void add(String label) {
            for (Row r = this; r != null; r = r.outer) if (r.labels.size() < MAX_ROW_LABELS) r.labels.add(label);
        }
    }

    /** One element of a read. */
    static final class Element {
        final String view;
        final int window;
        final int display;
        final int depth;
        /**
         * What the element is and says by itself, without the elements inside it: "role|text|description|id". And
         * whether there are words in it.
         */
        final String own;
        final boolean labeled;
        /** The list row it is in, or null. */
        final Row row;
        /** Set by assign. */
        int ref;

        private String sig;
        private String inRow;

        Element(String view, int window, int display, int depth, String own, boolean labeled, Row row) {
            this.view = view;
            this.window = window;
            this.display = display;
            this.depth = depth;
            this.own = own;
            this.labeled = labeled;
            this.row = row;
        }
    }

    /** What is known of a ref from the last read it was in. */
    private static final class Known {
        int window;
        String view;
        String sig;
        String inRow;
        Row row;
    }

    static final int MAX_ROW_LABELS = 30;
    /** Above this many elements inside it, an element is a container, and is never matched by what it says. */
    private static final int MAX_SIG_INSIDE = 30;
    /** How many elements of list rows are remembered after they left the screen, so that they get their ref back. */
    private static final int MAX_REMEMBERED = 4000;

    private int next = 1;
    private final Map<String, Integer> byView = new HashMap<>();
    private final Map<Integer, Known> known = new HashMap<>();
    /** The refs of the last read of each display. */
    private final Map<Integer, List<Integer>> lastRead = new HashMap<>();
    /** The rows of the last read of each display. */
    private final Map<Integer, Collection<Row>> lastRows = new HashMap<>();
    /** Elements of list rows by row and by what they say. */
    private final LinkedHashMap<String, Integer> byRow = new LinkedHashMap<String, Integer>(256, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, Integer> eldest) {
            return size() > MAX_REMEMBERED;
        }
    };

    /** The ref the next new element will get: anything at or above it was not on a screen before. */
    int mark() {
        return next;
    }

    /** The row a ref was in when it was last read, or null. */
    Row rowOf(int ref) {
        Known k = known.get(ref);
        return k == null ? null : k.row;
    }

    /**
     * Gives every element of a read its ref, in reading order. Returns the refs that are gone: their view is
     * still there and shows something else now.
     */
    Set<Integer> assign(List<Element> read) {
        Map<String, Row> rows = new LinkedHashMap<>();
        Set<Integer> displays = new HashSet<>();
        for (Element e : read) {
            displays.add(e.display);
            for (Row r = e.row; r != null; r = r.outer) rows.put(r.view, r);
        }
        identify(rows.values());
        sign(read);

        Map<String, Integer> now = new HashMap<>();
        for (Element e : read) {
            if (e.sig != null) now.merge(e.sig, 1, Integer::sum);
            if (e.inRow != null) now.merge(e.inRow, 1, Integer::sum);
        }
        // Who said it at the last read: the ref, or 0 when more than one element did.
        Map<String, Integer> before = new HashMap<>();
        Map<String, Row> rowsBefore = new HashMap<>();
        for (int display : displays) {
            for (int ref : lastRead.getOrDefault(display, new ArrayList<>())) {
                Known k = known.get(ref);
                if (k.sig != null) before.merge(k.sig, ref, (a, b) -> 0);
            }
            for (Row r : lastRows.getOrDefault(display, new ArrayList<>())) rowsBefore.put(r.view, r);
        }

        // An element that says exactly what one element said before has that one's ref, wherever it is now. Only
        // where there is no doubt: one such element then, and one now.
        Set<Integer> taken = new HashSet<>();
        for (Element e : read) {
            int was = 0;
            if (e.sig != null && now.get(e.sig) == 1) was = before.getOrDefault(e.sig, 0);
            if (was == 0 && e.inRow != null && now.get(e.inRow) == 1) was = byRow.getOrDefault(e.inRow, 0);
            if (was != 0 && taken.add(was)) e.ref = was;
        }
        Rows compared = new Rows(rowsBefore, rows);
        Set<Integer> gone = new LinkedHashSet<>();
        for (Element e : read) {
            if (e.ref != 0) continue;
            Integer had = byView.get(e.view);
            if (had != null && !taken.contains(had)) {
                Row was = known.get(had).row;
                if (was == null || e.row == null || compared.same(was, e.row)) {
                    taken.add(had);
                    e.ref = had;
                    continue;
                }
            }
            e.ref = next++;
        }
        for (Element e : read) {
            Integer had = byView.get(e.view);
            if (had != null && had != e.ref && !taken.contains(had)) gone.add(had);
        }
        remember(read, rows.values(), displays, gone);
        return gone;
    }

    private void remember(List<Element> read, Collection<Row> rows, Set<Integer> displays, Set<Integer> gone) {
        for (int ref : gone) {
            Known k = known.get(ref);
            if (k != null && k.view != null) byView.remove(k.view, ref);
        }
        for (Element e : read) {
            Known k = known.get(e.ref);
            if (k == null) known.put(e.ref, k = new Known());
            else if (!e.view.equals(k.view)) byView.remove(k.view, e.ref);
            if (k.inRow != null && !k.inRow.equals(e.inRow)) byRow.remove(k.inRow, e.ref);
            k.window = e.window;
            k.view = e.view;
            k.sig = e.sig;
            k.inRow = e.inRow;
            // A row that is empty for a moment (a placeholder while it loads) does not make the ref forget which
            // row it was in: what comes next may be another one.
            if (e.row == null || !e.row.labels.isEmpty() || k.row == null) k.row = e.row;
            if (e.inRow != null) byRow.merge(e.inRow, e.ref, (a, b) -> a.equals(b) ? a : 0);
        }
        for (Element e : read) byView.put(e.view, e.ref);
        for (int display : displays) {
            lastRead.put(display, new ArrayList<>());
            lastRows.put(display, rows);
        }
        for (Element e : read) lastRead.get(e.display).add(e.ref);
    }

    /** Finds what tells each row of a list from the others: "Alice", and not the "Remove" that every row has. */
    static void identify(Collection<Row> rows) {
        Map<String, Integer> times = new HashMap<>();
        for (Row r : rows) for (String label : new HashSet<>(r.labels)) times.merge(r.list + "\n" + label, 1, Integer::sum);
        for (Row r : rows) {
            r.identity = null;
            for (String label : r.labels) {
                if (times.get(r.list + "\n" + label) == 1) {
                    r.identity = label;
                    break;
                }
            }
        }
    }

    /** Works out what each element says with the elements inside it, and what it says as a part of its row. */
    private static void sign(List<Element> read) {
        for (int i = 0; i < read.size(); i++) {
            Element e = read.get(i);
            StringBuilder b = new StringBuilder(e.own);
            boolean labeled = e.labeled;
            int inside = 0;
            for (int j = i + 1; j < read.size() && b != null; j++) {
                Element c = read.get(j);
                if (c.window != e.window || c.depth <= e.depth) break;
                if (++inside > MAX_SIG_INSIDE) {
                    b = null;
                } else {
                    labeled |= c.labeled;
                    b.append('>').append(c.depth - e.depth).append(' ').append(c.own);
                }
            }
            e.sig = b != null && labeled ? e.window + "/" + b : null;
            if (e.row == null || e.row.identity == null) continue;
            // The "Remove" of a row says nothing of whose it is, also when it is the only one on the screen: it is
            // known by its row alone.
            if (e.sig != null && b.indexOf("|" + e.row.identity + "|") < 0) e.sig = null;
            e.inRow = e.window + "/" + e.row.list + "\n" + e.row.identity + "\n" + e.own;
        }
    }

    /** Compares the rows of two reads. */
    static final class Rows {
        /** The view that showed a row in the read before, by list and identity. */
        private final Map<String, String> placeBefore = new HashMap<>();
        /** Lists in which most rows say something else than before: what they list was replaced. */
        private final Set<String> replaced = new HashSet<>();

        Rows(Map<String, Row> before, Map<String, Row> now) {
            for (Row r : before.values()) if (r.identity != null) placeBefore.put(r.list + "\n" + r.identity, r.view);
            Map<String, int[]> counts = new HashMap<>();
            for (Row r : now.values()) {
                Row was = before.get(r.view);
                if (was == null || was.identity == null || r.labels.isEmpty()) continue;
                int[] c = counts.computeIfAbsent(r.list, k -> new int[2]);
                c[0]++;
                if (!says(r, was.identity)) c[1]++;
            }
            for (Map.Entry<String, int[]> c : counts.entrySet()) {
                if (c.getValue()[1] >= 2 && c.getValue()[1] * 2 > c.getValue()[0]) replaced.add(c.getKey());
            }
        }

        /** Whether a view that showed one row still shows that row, possibly with another state or time in it. */
        boolean same(Row was, Row now) {
            if (was.identity == null || now.labels.isEmpty() || now.labels.contains(was.identity)) return true;
            // It no longer says what told it from the others. A list that moved tells another place or another
            // length.
            if (was.where != null && now.where != null && !was.where.equals(now.where)) return false;
            // What it says now was in another row: the rows moved along.
            String from = now.identity == null ? null : placeBefore.get(now.list + "\n" + now.identity);
            if (from != null && !from.equals(now.view)) return false;
            // The same place in the same list. A running timer counts on, and a switch that is alone in its row
            // goes from "On" to "Off". Only when the rows around it changed too is it another list.
            return says(now, was.identity) || !replaced.contains(now.list);
        }

        /** Whether a row says a label, or the same with other digits in it ("04:59" and "04:58"). */
        private static boolean says(Row r, String label) {
            if (r.labels.contains(label)) return true;
            String shape = shape(label);
            if (shape.equals(label)) return false;
            for (String l : r.labels) if (shape(l).equals(shape)) return true;
            return false;
        }

        private static String shape(String s) {
            return s.replaceAll("[0-9]+", "#");
        }
    }
}
