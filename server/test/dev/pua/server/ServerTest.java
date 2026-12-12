package dev.pua.server;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;

/**
 * Tests for the parts of the phone-side server that need no phone: which ref an element gets (RefBook) and which
 * element a label means (LabelSearch). Plain Java, run by server/test.sh.
 */
public final class ServerTest {

    private static int failed;
    private static int passed;

    public static void main(String[] args) {
        refsStayWithViews();
        refsFollowRows();
        refsOfRowsThatLeft();
        refsOfRowsThatChangeInPlace();
        refsOutsideLists();
        labels();
        sameLabels();
        System.out.println(passed + " checks passed, " + failed + " failed");
        if (failed > 0) System.exit(1);
    }

    private static void check(String what, Object got, Object want) {
        if (want.equals(got)) {
            passed++;
            return;
        }
        failed++;
        System.out.println("FAIL: " + what + "\n  got  " + got + "\n  want " + want);
    }

    // ------------------------------------------------------------------ RefBook

    /** A list on a screen: each row has a view name and its texts. Every text is an element of its own. */
    private static final class Screen {
        final List<RefBook.Element> read = new ArrayList<>();
        final int length;

        /** length: how many rows the list says it has, or 0 when it does not tell. */
        Screen(int length) {
            this.length = length;
        }

        Screen row(String view, int index, String... texts) {
            RefBook.Row row = new RefBook.Row(view, "list", length == 0 ? null : index + " of " + length, null);
            for (String t : texts) if (!t.isEmpty()) row.add(t);
            read.add(new RefBook.Element(view, 1, 5, 1, "Row|||row", false, row));
            for (int i = 0; i < texts.length; i++) {
                read.add(new RefBook.Element(view + "." + i, 1, 5, 2, "Text|" + texts[i] + "||", !texts[i].isEmpty(), row));
            }
            return this;
        }

        Screen plain(String view, String text) {
            read.add(new RefBook.Element(view, 1, 5, 1, "Button|" + text + "||", true, null));
            return this;
        }

        Set<Integer> in(RefBook book) {
            return book.assign(read);
        }

        /** The ref of the n-th text of the row a view shows. */
        int ref(String view, int n) {
            for (RefBook.Element e : read) if (e.view.equals(n < 0 ? view : view + "." + n)) return e.ref;
            return 0;
        }
    }

    private static void refsStayWithViews() {
        RefBook book = new RefBook();
        Screen a = new Screen(2).row("v1", 0, "Alice", "Remove").row("v2", 1, "Bob", "Remove");
        a.in(book);
        check("refs count up in reading order", Arrays.asList(a.ref("v1", -1), a.ref("v1", 0), a.ref("v1", 1), a.ref("v2", -1)), Arrays.asList(1, 2, 3, 4));
        Screen b = new Screen(2).row("v1", 0, "Alice", "Remove").row("v2", 1, "Bob", "Remove");
        check("nothing is gone", b.in(book).size(), 0);
        check("the same screen has the same refs", b.ref("v2", 1), a.ref("v2", 1));
    }

    private static void refsFollowRows() {
        RefBook book = new RefBook();
        Screen a = new Screen(3).row("v1", 0, "Alice", "Remove").row("v2", 1, "Bob", "Remove").row("v3", 2, "Carol", "Remove");
        a.in(book);
        // Alice is deleted and the list draws its rows into the same views again.
        Screen b = new Screen(2).row("v1", 0, "Bob", "Remove").row("v2", 1, "Carol", "Remove");
        Set<Integer> gone = b.in(book);
        check("Bob's button keeps its ref in another view", b.ref("v1", 1), a.ref("v2", 1));
        check("Carol's button too", b.ref("v2", 1), a.ref("v3", 1));
        check("Alice's button is gone", gone.contains(a.ref("v1", 1)), true);
        for (RefBook.Element e : b.read) check("Alice's refs are not used again", e.ref == a.ref("v1", 1) || e.ref == a.ref("v1", 0), false);

        // A new message moves everything down.
        book = new RefBook();
        a = new Screen(2).row("v1", 0, "Alice", "Remove").row("v2", 1, "Bob", "Remove");
        a.in(book);
        b = new Screen(3).row("v1", 0, "Zoe", "Remove").row("v2", 1, "Alice", "Remove").row("v3", 2, "Bob", "Remove");
        b.in(book);
        check("a row that moved down keeps its button's ref", b.ref("v2", 1), a.ref("v1", 1));
        check("the new row gets new refs", b.ref("v1", 1) > a.ref("v2", 1), true);
    }

    private static void refsOfRowsThatLeft() {
        for (int length : new int[] {9, 0}) {
            RefBook book = new RefBook();
            Screen a = new Screen(length).row("v1", 0, "Alice", "Remove").row("v2", 1, "Bob", "Remove");
            a.in(book);
            // Scrolled by one row: Alice's view shows Carol.
            Screen b = new Screen(length).row("v2", 1, "Bob", "Remove").row("v1", 2, "Carol", "Remove");
            Set<Integer> gone = b.in(book);
            if (length > 0) {
                check("Alice's button does not become Carol's", b.ref("v1", 1) == a.ref("v1", 1), false);
                check("Alice's button is gone", gone.contains(a.ref("v1", 1)), true);
            }
            // Back up: the agent still has the refs of the first read, whichever view shows Alice now.
            Screen c = new Screen(length).row("v7", 0, "Alice", "Remove").row("v2", 1, "Bob", "Remove");
            c.in(book);
            if (length > 0) check("Alice's button has its ref back", c.ref("v7", 1), a.ref("v1", 1));
            check("Bob's never changed", c.ref("v2", 1), a.ref("v2", 1));
        }
        // Through a placeholder while the list loads.
        RefBook book = new RefBook();
        Screen a = new Screen(9).row("v1", 3, "Alice", "Remove").row("v2", 4, "Bob", "Remove");
        a.in(book);
        new Screen(9).row("v1", 5, "", "").row("v2", 4, "Bob", "Remove").in(book);
        Screen c = new Screen(9).row("v1", 5, "Carol", "Remove").row("v2", 4, "Bob", "Remove");
        c.in(book);
        check("a row that was empty for a moment is still another row", c.ref("v1", 1) == a.ref("v1", 1), false);
        // With a single row on the screen, its button is the only one before and after.
        book = new RefBook();
        a = new Screen(9).row("v1", 3, "Alice", "Remove");
        a.in(book);
        c = new Screen(9).row("v1", 4, "Carol", "Remove");
        c.in(book);
        check("the only button on the screen is still another row's", c.ref("v1", 1) == a.ref("v1", 1), false);
        // All rows replaced at once, with the same length.
        book = new RefBook();
        a = new Screen(3).row("v1", 0, "Alice", "Remove").row("v2", 1, "Bob", "Remove").row("v3", 2, "Carol", "Remove");
        a.in(book);
        Screen d = new Screen(3).row("v1", 0, "Milk", "Remove").row("v2", 1, "Bread", "Remove").row("v3", 2, "Eggs", "Remove");
        d.in(book);
        check("another list in the same views has new refs", d.ref("v2", 1) == a.ref("v2", 1), false);
    }

    private static void refsOfRowsThatChangeInPlace() {
        RefBook book = new RefBook();
        Screen a = new Screen(3).row("v1", 0, "Wi-Fi", "Off").row("v2", 1, "Off").row("v3", 2, "04:59", "Pause");
        a.in(book);
        Screen b = new Screen(3).row("v1", 0, "Wi-Fi", "Connected").row("v2", 1, "On").row("v3", 2, "04:58", "Pause");
        check("a state, a switch and a timer change in place", b.in(book).size(), 0);
        check("the switch keeps its ref", b.ref("v2", 0), a.ref("v2", 0));
        check("the timer's button keeps its ref", b.ref("v3", 1), a.ref("v3", 1));
        // Two timers that run at once are not a replaced list.
        book = new RefBook();
        a = new Screen(2).row("v1", 0, "04:59", "Pause").row("v2", 1, "09:10", "Pause");
        a.in(book);
        b = new Screen(2).row("v1", 0, "04:58", "Pause").row("v2", 1, "09:09", "Pause");
        b.in(book);
        check("two running timers keep their buttons", Arrays.asList(b.ref("v1", 1), b.ref("v2", 1)), Arrays.asList(a.ref("v1", 1), a.ref("v2", 1)));
        // Alarms differ in digits only, and one that is deleted is not the next one.
        book = new RefBook();
        a = new Screen(2).row("v1", 0, "07:20", "Delete").row("v2", 1, "07:30", "Delete");
        a.in(book);
        b = new Screen(1).row("v1", 0, "07:30", "Delete");
        b.in(book);
        check("the next alarm is not the deleted one", b.ref("v1", 1), a.ref("v2", 1));
        book = new RefBook();
        a = new Screen(2).row("v1", 0, "07:20", "Delete");
        a.in(book);
        b = new Screen(1).row("v1", 0, "07:30", "Delete");
        b.in(book);
        check("nor when the next one was not on the screen yet", b.ref("v1", 1) == a.ref("v1", 1), false);
        // Rows without anything of their own give no reason to doubt a ref.
        book = new RefBook();
        a = new Screen(3).row("v1", 0, "Empty").row("v2", 1, "Empty");
        a.in(book);
        b = new Screen(3).row("v1", 1, "Empty").row("v2", 2, "Empty");
        b.in(book);
        check("equal rows keep the refs of their views", b.ref("v1", 0), a.ref("v1", 0));
    }

    private static void refsOutsideLists() {
        RefBook book = new RefBook();
        Screen a = new Screen(0).plain("b1", "Start").plain("b2", "Reset");
        a.in(book);
        Screen b = new Screen(0).plain("b1", "Stop").plain("b2", "Lap");
        b.in(book);
        check("a button that says something else is the same button", b.ref("b1", -1), a.ref("b1", -1));
        Screen c = new Screen(0).plain("b9", "Stop").plain("b1", "Pause");
        c.in(book);
        check("words that moved to another view take the ref along", c.ref("b9", -1), a.ref("b1", -1));
        check("and leave the view with a new one", c.ref("b1", -1), 3);
    }

    // ------------------------------------------------------------------ LabelSearch

    /** Reads "window depth flags text | desc | hint", one element per line. Its number is its ref. */
    private static List<LabelSearch.Item> items(String... lines) {
        List<LabelSearch.Item> out = new ArrayList<>();
        for (String line : lines) {
            String[] head = line.split(" ", 4);
            String[] says = (head.length > 3 ? head[3] : "").split("/", -1);
            LabelSearch.Item n = new LabelSearch.Item();
            n.ref = out.size() + 1;
            n.window = Integer.parseInt(head[0]);
            n.depth = Integer.parseInt(head[1]);
            n.flags = head[2].replace("-", "").replace("o", "");
            n.inView = !head[2].contains("o");
            n.text = says[0];
            if (says.length > 1) n.desc = says[1];
            if (says.length > 2) n.hint = says[2];
            out.add(n);
        }
        return out;
    }

    private static int find(List<LabelSearch.Item> items, String label, boolean typing) {
        LabelSearch s = new LabelSearch(items, label, typing);
        return s.best == null || s.score < LabelSearch.CALLED ? 0 : s.equals.isEmpty() ? s.best.ref : -s.equals.size();
    }

    private static void labels() {
        check("the exact label, not one that contains it", find(items("0 0 c Voice search", "0 0 c Search"), "Search", false), 2);
        check("the button, not the heading", find(items("0 0 - Lap", "0 0 c /", "0 1 - Lap"), "Lap", false), 3);
        check("not found", find(items("0 0 c Delete all"), "Delete", false), 0);
        check("other case", find(items("0 0 c DELETE"), "Delete", false), 1);
        check("a row by its joined texts", find(items("0 0 c /", "0 1 - Remove", "0 1 - Bob", "0 0 c /", "0 1 - Remove", "0 1 - Alice"), "Remove | Alice", false), 5);
        check("a label cut off by a read", find(items("0 0 c Terms and conditions of this long service"), "Terms and conditions of this…", false), 1);
        check("a line break in a label", find(items("0 0 c Turn\non"), "Turn on", false), 1);
        check("a key, not the display that shows the same", find(items("0 0 ce 7", "0 0 c 7"), "7", false), 2);
        check("a field takes text", find(items("0 0 c /Title", "0 1 ce //Title"), "Title", true), 2);
        check("a field by what it says when nothing else does", find(items("0 0 ce 7"), "7", false), 1);
    }

    private static void sameLabels() {
        String[] rows = {"0 0 - Alice", "0 0 c Remove", "0 0 - Bob", "0 0 c Remove", "0 0 - Carol", "0 0 c Remove"};
        check("three buttons of one name are a question", find(items(rows), "Remove", false), -3);
        LabelSearch s = new LabelSearch(items(rows), "Remove", false);
        check("they come in reading order", Arrays.asList(s.equals.get(0).ref, s.equals.get(1).ref, s.equals.get(2).ref), Arrays.asList(2, 4, 6));
        check("so are three buttons that hold the name", find(items("0 0 c /", "0 1 - Remove", "0 0 c /", "0 1 - Remove"), "Remove", false), -2);
        check("a button and its text are one", find(items("0 0 c /Remove", "0 1 c /Remove"), "Remove", false), 1);
        check("two texts on one button are one", find(items("0 0 c /", "0 1 - Alarm", "0 1 - Alarm"), "Alarm", false), 2);
        check("a dialog is in front of what is behind it", find(items("0 0 c Delete", "1 0 c Delete", "1 0 c Delete"), "Delete", false), 1);
        check("a field and a button of one name", find(items("0 0 ce //Search", "0 0 c /Search"), "Search", false), 1);
        check("the one in view", find(items("0 0 co Add", "0 0 c Add", "0 0 co Add"), "Add", false), 2);
        check("two in view", find(items("0 0 co Add", "0 0 c Add", "0 0 c Add"), "Add", false), -2);
        List<LabelSearch.Item> links = items("0 0 c /News", "0 0 c News", "0 0 c News");
        links.get(0).url = links.get(1).url = "https://example.com/a";
        links.get(2).url = "https://example.com/b";
        check("a picture and a title that link to one page are one link", find(links, "News", false), -2);
        links.get(2).url = "https://example.com/a";
        check("all to one page", find(links, "News", false), 1);
        check("two rows that read the same as a whole", find(items("0 0 c /", "0 1 - Remove", "0 1 - Bob", "0 0 c /", "0 1 - Remove", "0 1 - Bob"), "Remove | Bob", false), -2);
    }
}
