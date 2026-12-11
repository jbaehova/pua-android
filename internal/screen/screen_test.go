package screen

import (
	"bufio"
	"encoding/json"
	"fmt"
	"os"
	"reflect"
	"strings"
	"testing"
)

func TestNodeLine(t *testing.T) {
	tests := []struct {
		name   string
		node   Node
		coords bool
		want   string
	}{
		{"button with text", Node{Ref: 6, Role: "Button", Text: "7", Flags: "c"}, false, `@e6 button "7"`},
		{"text and different description", Node{Ref: 12, Role: "Button", Text: "×", Desc: "Multiplication", Flags: "c"}, false, `@e12 button "×" desc="Multiplication"`},
		{"same description is not repeated", Node{Ref: 2, Role: "Switch", Text: "Wi-Fi", Desc: "Wi-Fi", Flags: "cX"}, false, `@e2 switch "Wi-Fi" [on]`},
		{"description only", Node{Ref: 1, Role: "ImageView", Desc: "알림", Flags: "c"}, false, `@e1 image "알림" [tap]`},
		{"korean input with hint", Node{Ref: 51, Role: "EditText", Text: "장보기 목록", Hint: "Title", Flags: "clef"}, false, `@e51 input "장보기 목록" hint="Title" [long focused]`},
		{"hint only", Node{Ref: 4, Role: "AutoCompleteTextView", Hint: "쿠팡에서 검색하세요!", ID: "edit_text", Flags: "cle"}, false, `@e4 input hint="쿠팡에서 검색하세요!" [long]`},
		{"id when nothing else names it", Node{Ref: 9, Role: "LinearLayout", ID: "search_plate", Flags: "c"}, false, `@e9 group #search_plate [tap]`},
		{"unknown class is a group", Node{Ref: 3, Role: "SomethingCustom"}, false, `@e3 group`},
		{"editable non-input", Node{Ref: 5, Role: "View", Text: "x", Flags: "e"}, false, `@e5 group "x" [edit]`},
		{"all flags in order", Node{Ref: 7, Role: "View", Text: "a", Flags: "clesXxfSDp"}, false, `@e7 group "a" [tap long edit scroll on off focused selected disabled password]`},
		{"unchecked checkbox", Node{Ref: 8, Role: "CheckBox", ID: "checkbox", Flags: "cx"}, false, `@e8 checkbox #checkbox [off]`},
		{"slider with its value and scale", Node{Ref: 46, Role: "SeekBar", Text: "90", Range: []float64{0, 1500, 900}}, false, `@e46 slider "90" value=900 (0 to 1500)`},
		{"a web button that opens a menu", Node{Ref: 2, Role: "MenuButton", ID: "main-menu-input", Flags: "c"}, false, `@e2 menu-button #main-menu-input`},
		{"coordinates", Node{Ref: 6, Role: "Button", Text: "7", Flags: "c", X: 161, Y: 1434}, true, `@e6 button "7" (161,1434)`},
		{"quotes and whitespace", Node{Ref: 10, Role: "TextView", Text: "  say \"hi\"\n\tnow <b>&</b> \\ "}, false, `@e10 text "say \"hi\" now <b>&</b> \\"`},
		{"long korean label is clipped by characters", Node{Ref: 11, Role: "Button", Text: strings.Repeat("가", 101)}, false, `@e11 button "` + strings.Repeat("가", 100) + `…"`},
		{"exactly one hundred characters is not clipped", Node{Ref: 11, Role: "Button", Text: strings.Repeat("가", 100)}, false, `@e11 button "` + strings.Repeat("가", 100) + `"`},
		{"plain text gets room to be read", Node{Ref: 11, Role: "TextView", Text: strings.Repeat("가", 501)}, false, `@e11 text "` + strings.Repeat("가", 500) + `…"`},
		{"tappable text is a control, so it stays short", Node{Ref: 11, Role: "TextView", Text: strings.Repeat("가", 101), Flags: "c"}, false, `@e11 text "` + strings.Repeat("가", 100) + `…" [tap]`},
		{"description and hint clip at sixty", Node{Ref: 13, Role: "TextView", Text: "t", Desc: strings.Repeat("나", 61), Hint: strings.Repeat("다", 61)}, false,
			`@e13 text "t" desc="` + strings.Repeat("나", 60) + `…" hint="` + strings.Repeat("다", 60) + `…"`},
	}
	for _, tt := range tests {
		t.Run(tt.name, func(t *testing.T) {
			if got := NodeLine(tt.node, tt.coords); got != tt.want {
				t.Errorf("NodeLine()\n got: %s\nwant: %s", got, tt.want)
			}
		})
	}
}

func app(display int, pkg, title string, focused bool, nodes ...Node) Window {
	return Window{Display: display, Type: "app", Pkg: pkg, Title: title, Focused: focused, Nodes: nodes}
}

func TestCustomTabTitle(t *testing.T) {
	toolbar := []Node{
		{Role: "LinearLayout", ID: "title_url_container"},
		{Depth: 1, Role: "TextView", ID: "title_bar", Text: "First page"},
	}
	opts := Options{AgentDisplay: 7}
	w := app(7, "com.android.chrome", "Chrome", true, toolbar...)
	if got := header(&w, opts); got != "# agent screen: Chrome: First page (com.android.chrome) [focused]" {
		t.Fatal(got)
	}
	w.Nodes[1].Text = "Next\npage"
	if got := windowTitle(&w, opts); got != "Chrome: Next page" {
		t.Fatal(got)
	}
	// A document can use the same IDs as the toolbar.
	w.Nodes = append([]Node{{Role: "WebView"}}, toolbar...)
	w.Nodes[1].Depth, w.Nodes[2].Depth = 1, 2
	if got := windowTitle(&w, opts); got != "Chrome" {
		t.Fatalf("page content used as window title: %q", got)
	}
}

func TestFormat(t *testing.T) {
	keep := app(7, "com.google.android.keep", "Keep Notes", true,
		Node{Ref: 51, Depth: 0, Role: "EditText", Hint: "Title", Flags: "cle"},
		Node{Ref: 54, Depth: 1, Role: "EditText", Text: "우유", Flags: "clef"},
		Node{Ref: 57, Depth: 14, Role: "TextView", Text: "List item"},
	)
	tests := []struct {
		name string
		snap Snapshot
		opts Options
		want string
	}{
		{"nothing", Snapshot{}, Options{AgentDisplay: 7}, "(nothing on this screen)"},
		{"agent screen with indentation capped at ten", Snapshot{Windows: []Window{keep}}, Options{AgentDisplay: 7},
			"# agent screen: Keep Notes (com.google.android.keep) [focused]\n" +
				"@e51 input hint=\"Title\" [long]\n" +
				" @e54 input \"우유\" [long focused]\n" +
				"          @e57 text \"List item\""},
		{"other display when no agent display", Snapshot{Windows: []Window{keep}}, Options{AgentDisplay: -1},
			"# display 7: Keep Notes (com.google.android.keep) [focused]\n" +
				"@e51 input hint=\"Title\" [long]\n" +
				" @e54 input \"우유\" [long focused]\n" +
				"          @e57 text \"List item\""},
		{"main screen, title equal to package", Snapshot{Windows: []Window{app(0, "com.android.chrome", "com.android.chrome", false, Node{Ref: 1, Role: "WebView", Flags: "s"})}}, Options{AgentDisplay: 7},
			"# main screen: com.android.chrome\n@e1 web [scroll]"},
		{"keyboard shows as one line", Snapshot{Windows: []Window{{Display: 0, Type: "keyboard", Pkg: "com.samsung.android.honeyboard", Nodes: []Node{{Ref: 1, Role: "View", Text: "ㅂ"}}}}}, Options{AgentDisplay: 7},
			"# main screen: keyboard is open (com.samsung.android.honeyboard)"},
		{"blocked window hides content", Snapshot{Windows: []Window{{Display: 7, Type: "app", Pkg: "viva.republica.toss", Title: "Toss", Blocked: true}}}, Options{AgentDisplay: 7},
			"# agent screen: viva.republica.toss is blocked for agents, content hidden"},
		{"system windows only when focused or active", Snapshot{Windows: []Window{
			{Display: 0, Type: "system", Pkg: "com.android.systemui", Nodes: []Node{{Ref: 1, Role: "TextView", Text: "hidden"}}},
			{Display: 0, Type: "system", Pkg: "android", Title: "Dialog", Active: true, Nodes: []Node{{Ref: 2, Role: "Button", Text: "허용", Flags: "c"}}},
			{Display: 0, Type: "system", Pkg: "com.android.systemui", Title: "Shade", Focused: true, Nodes: []Node{{Ref: 3, Role: "TextView", Text: "shown"}}},
			{Display: 0, Type: "app", Pkg: "empty.app", Title: "Empty", Focused: true},
		}}, Options{AgentDisplay: 7},
			"# main screen: Dialog (android) [system]\n@e2 button \"허용\"\n# main screen: Shade (com.android.systemui) [system, focused]\n@e3 text \"shown\""},
		{"coordinates", Snapshot{Windows: []Window{app(0, "p", "T", false, Node{Ref: 1, Role: "Button", Text: "OK", X: 10, Y: 20})}}, Options{AgentDisplay: -1, Coords: true},
			"# main screen: T (p)\n@e1 button \"OK\" (10,20)"},
	}
	for _, tt := range tests {
		t.Run(tt.name, func(t *testing.T) {
			if got := Format(&tt.snap, tt.opts); got != tt.want {
				t.Errorf("Format()\n got: %q\nwant: %q", got, tt.want)
			}
		})
	}
}

func TestDiff(t *testing.T) {
	const head = "# agent screen: Calculator (calc) [focused]"
	calc := func(field string, extra ...Node) *Snapshot {
		nodes := []Node{
			{Ref: 4, Role: "EditText", Text: field, Flags: "clef"},
			{Ref: 6, Role: "Button", Text: "7", Flags: "c"},
			{Ref: 10, Role: "Button", Text: "8", Flags: "c"},
			{Ref: 12, Role: "Button", Text: "×", Desc: "Multiplication", Flags: "c"},
			{Ref: 21, Role: "Button", Text: "=", Desc: "Calculation", Flags: "c"},
			{Ref: 22, Role: "Button", Text: "지우기", Flags: "c"},
		}
		return &Snapshot{Windows: []Window{app(7, "calc", "Calculator", true, append(nodes, extra...)...)}}
	}
	preview := Node{Ref: 25, Role: "TextView", Text: "56", Desc: "Result preview 56"}
	opts := Options{AgentDisplay: 7}
	tests := []struct {
		name     string
		prev     *Snapshot
		next     *Snapshot
		want     string
		wantFull bool
	}{
		{"no previous screen gives the full screen", nil, calc("0"), Format(calc("0"), opts), true},
		{"no change", calc("0"), calc("0"), head + "\n(no visible change)", false},
		{"changed", calc("입력 0"), calc("입력 7"), head + "\n~ @e4 input \"입력 7\" [long focused]  (was input \"입력 0\" [long focused])", false},
		{"changed and added", calc("7 Times"), calc("7 Times 8", preview),
			head + "\n~ @e4 input \"7 Times 8\" [long focused]  (was input \"7 Times\" [long focused])\n+ @e25 text \"56\" desc=\"Result preview 56\"", false},
		{"removed", calc("56", preview), calc("56"), head + "\n- @e25 text \"56\" desc=\"Result preview 56\"", false},
		{"changed, added and removed are listed in that order", calc("a", preview), calc("b", Node{Ref: 30, Role: "TextView", Text: "새 항목"}),
			head + "\n~ @e4 input \"b\" [long focused]  (was input \"a\" [long focused])\n+ @e30 text \"새 항목\"\n- @e25 text \"56\" desc=\"Result preview 56\"", false},
		{"window change gives the full screen", calc("0"),
			&Snapshot{Windows: []Window{app(7, "com.android.settings", "Settings", true, Node{Ref: 100, Role: "TextView", Text: "Display"})}},
			"# agent screen: Settings (com.android.settings) [focused]\n@e100 text \"Display\"", true},
		{"majority change gives the full screen", calc("0"),
			&Snapshot{Windows: []Window{app(7, "calc", "Calculator", true,
				Node{Ref: 4, Role: "EditText", Text: "1", Flags: "clef"},
				Node{Ref: 6, Role: "Button", Text: "가", Flags: "c"},
				Node{Ref: 10, Role: "Button", Text: "나", Flags: "c"},
				Node{Ref: 12, Role: "Button", Text: "다", Flags: "c"},
				Node{Ref: 21, Role: "Button", Text: "=", Desc: "Calculation", Flags: "c"},
				Node{Ref: 22, Role: "Button", Text: "지우기", Flags: "c"},
			)}},
			"# agent screen: Calculator (calc) [focused]\n@e4 input \"1\" [long focused]\n@e6 button \"가\"\n@e10 button \"나\"\n@e12 button \"다\"\n@e21 button \"=\" desc=\"Calculation\"\n@e22 button \"지우기\"", true},
	}
	for _, tt := range tests {
		t.Run(tt.name, func(t *testing.T) {
			got, full := Diff(tt.prev, tt.next, opts)
			if got != tt.want || full != tt.wantFull {
				t.Errorf("Diff()\n got: %q full=%v\nwant: %q full=%v", got, full, tt.want, tt.wantFull)
			}
		})
	}
}

func TestParseRef(t *testing.T) {
	good := map[string]int{"@e12": 12, "e12": 12, "12": 12, " @e7 ": 7, "@3": 3, "@e0": 0}
	for in, want := range good {
		got, err := ParseRef(in)
		if err != nil || got != want {
			t.Errorf("ParseRef(%q) = %d, %v; want %d", in, got, err, want)
		}
	}
	for _, in := range []string{"", "@", "e", "@e", "저장", "Save", "@e12a", "@@e1", "ee1", "-1", "1 2", "@e99999999999999999999999"} {
		if _, err := ParseRef(in); err == nil {
			t.Errorf("ParseRef(%q) succeeded, want an error", in)
		}
	}
	_, err := ParseRef("저장")
	if want := `"저장" is not a ref. Refs look like @e12`; err == nil || err.Error() != want {
		t.Errorf("ParseRef error = %v, want %s", err, want)
	}
}

// TestShownLeavesOutChildrenThatRepeatTheirParent covers the folding that keeps web pages short.
func TestShownLeavesOutChildrenThatRepeatTheirParent(t *testing.T) {
	nodes := []Node{
		{Ref: 1, Depth: 0, Role: "WebView", Flags: "s"},
		{Ref: 2, Depth: 1, Role: "TextView", Text: "is the"},
		{Ref: 3, Depth: 1, Role: "View", Text: "capital", Flags: "c"},
		{Ref: 4, Depth: 2, Role: "TextView", Text: "capital"},
		{Ref: 5, Depth: 1, Role: "View", Desc: "[b]", Flags: "c"},
		{Ref: 6, Depth: 2, Role: "TextView", Text: "["},
		{Ref: 7, Depth: 2, Role: "TextView", Text: "b"},
		{Ref: 8, Depth: 2, Role: "TextView", Text: "]"},
		// The child says more than the parent: kept.
		{Ref: 9, Depth: 1, Role: "View", Text: "Area", Flags: "c"},
		{Ref: 10, Depth: 2, Role: "TextView", Text: "Area", Desc: "Area Tab 1 of 9"},
		// The child can be tapped and the parent cannot: kept.
		{Ref: 11, Depth: 1, Role: "View", Text: "More"},
		{Ref: 12, Depth: 2, Role: "TextView", Text: "More", Flags: "c"},
		// The label is not just the children joined: kept.
		{Ref: 13, Depth: 1, Role: "View", Desc: "07:30, Every day", Flags: "c"},
		{Ref: 14, Depth: 2, Role: "TextView", Text: "07:30"},
		{Ref: 15, Depth: 2, Role: "TextView", Text: "Every day"},
		// A switch among the children: kept.
		{Ref: 16, Depth: 1, Role: "View", Text: "Wi-Fi", Flags: "c"},
		{Ref: 17, Depth: 2, Role: "TextView", Text: "Wi-Fi"},
		{Ref: 18, Depth: 2, Role: "Switch", Flags: "cX"},
		// The same words one level further down, inside the one thing to tap: left out too.
		{Ref: 19, Depth: 1, Role: "View", Text: "Deep", Flags: "cS"},
		{Ref: 20, Depth: 2, Role: "Link", Text: "Deep", Flags: "c"},
		{Ref: 21, Depth: 3, Role: "TextView", Text: "Deep"},
		// The label said twice more inside: left out.
		{Ref: 35, Depth: 1, Role: "Button", Text: "Delete", Flags: "c"},
		{Ref: 36, Depth: 2, Role: "TextView", Text: "Delete"},
		{Ref: 37, Depth: 2, Role: "TextView", Text: "Delete"},
		// Two things to tap inside: kept, since they may lead to different places.
		{Ref: 32, Depth: 1, Role: "View", Text: "Title Author", Flags: "c"},
		{Ref: 33, Depth: 2, Role: "Link", Text: "Title", Flags: "c"},
		{Ref: 34, Depth: 2, Role: "Link", Text: "Author", Flags: "c"},
		// A container that does nothing and only reads out its contents goes, and the contents stay.
		{Ref: 22, Depth: 1, Role: "View", Text: "Flag of Seoul Flag Official seal Seal"},
		{Ref: 23, Depth: 2, Role: "View", Text: "Flag of Seoul Flag"},
		{Ref: 24, Depth: 3, Role: "View", Desc: "Flag of Seoul", Flags: "c"},
		{Ref: 25, Depth: 4, Role: "Image", Desc: "Flag of Seoul"},
		{Ref: 26, Depth: 3, Role: "TextView", Text: "Flag"},
		{Ref: 27, Depth: 2, Role: "View", Text: "Official seal Seal"},
		{Ref: 28, Depth: 3, Role: "Image", Desc: "Official seal"},
		{Ref: 29, Depth: 3, Role: "TextView", Text: "Seal"},
		// It says something its contents do not: kept.
		{Ref: 30, Depth: 1, Role: "View", Text: "Population (2026)"},
		{Ref: 31, Depth: 2, Role: "TextView", Text: "Population"},
	}
	var refs []int
	for _, n := range shown(nodes) {
		refs = append(refs, n.Ref)
	}
	want := []int{1, 2, 3, 5, 9, 10, 12, 13, 14, 15, 16, 17, 18, 19, 35, 32, 33, 34, 24, 26, 28, 29, 30, 31}
	if !reflect.DeepEqual(refs, want) {
		t.Errorf("shown refs = %v, want %v", refs, want)
	}
	snap := &Snapshot{Windows: []Window{{Display: 2, Type: "app", Pkg: "com.android.chrome", Nodes: nodes[:5]}}}
	got := Format(snap, Options{AgentDisplay: 2})
	wantText := "# agent screen: com.android.chrome\n@e1 web [scroll]\n @e2 text \"is the {@e3 capital} {@e5 [b]}\""
	if got != wantText {
		t.Errorf("Format()\n got: %q\nwant: %q", got, wantText)
	}
	// A folded child that changes does not show up as a change of its own.
	next := &Snapshot{Windows: []Window{{Display: 2, Type: "app", Pkg: "com.android.chrome", Nodes: append([]Node{}, nodes[:5]...)}}}
	if text, full := Diff(snap, next, Options{AgentDisplay: 2}); full || !strings.HasSuffix(text, "(no visible change)") {
		t.Errorf("Diff of the same folded screen = %q, full=%v", text, full)
	}
}

func TestWebCheckboxesComeWithANoteAboutTheirState(t *testing.T) {
	page := func() *Snapshot {
		return &Snapshot{Windows: []Window{{Display: 2, Type: "app", Pkg: "com.android.chrome", Nodes: []Node{
			{Ref: 1, Depth: 0, Role: "Heading", Text: "Order", Web: true},
			{Ref: 2, Depth: 0, Role: "CheckBox", Desc: "Bacon", Flags: "c", Web: true},
		}}}}
	}
	if got := Format(page(), Options{AgentDisplay: 2}); !strings.HasSuffix(got, webControlsNote) {
		t.Errorf("Format() = %q, want the note about web checkboxes at the end", got)
	}
	if got, _ := Diff(page(), page(), Options{AgentDisplay: 2}); !strings.HasSuffix(got, "(no visible change)\n"+webControlsNote) {
		t.Errorf("Diff() = %q, want the note after no visible change", got)
	}
	// A checkbox of an app says whether it is on, and needs no note.
	native := &Snapshot{Windows: []Window{{Display: 2, Type: "app", Pkg: "app", Nodes: []Node{{Ref: 1, Role: "CheckBox", Text: "Bacon", Flags: "cx"}}}}}
	if got := Format(native, Options{AgentDisplay: 2}); strings.Contains(got, "web page") {
		t.Errorf("Format() of an app's checkbox = %q", got)
	}
}

func TestLongWebPageIsListedFromWhatIsInView(t *testing.T) {
	words := strings.Repeat("word ", 12) // 60 characters
	page := func(above, inView, below int) []Node {
		nodes := []Node{{Ref: 1, Depth: 0, Role: "WebView", Y: 1000, H: 2000, Flags: "s"}}
		ref := 2
		add := func(n int, y, h int) {
			for i := 0; i < n; i++ {
				nodes = append(nodes, Node{Ref: ref, Depth: 1, Role: "TextView", Text: fmt.Sprintf("%s%d.", words, ref), Y: y, H: h, W: 800, Web: true, Break: true})
				ref++
			}
		}
		add(above, 0, 0)     // squeezed flat against the top edge
		add(inView, 900, 40) // in view
		add(below, 2000, 0)  // squeezed flat against the bottom edge
		return append(nodes, Node{Ref: 9999, Depth: 0, Role: "Button", Text: "Toolbar", Flags: "c"})
	}

	// A short page comes whole, also the part above the view.
	small := page(5, 10, 5)
	if kept, above, below := PageWindow(small, WebBudget, false); len(kept) != len(small) || above+below != 0 {
		t.Errorf("short page: kept %d of %d, above %d, below %d", len(kept), len(small), above, below)
	}

	// A long one starts at what is in view and stops at the budget. What is not part of the page stays.
	long := page(50, 100, 400)
	kept, above, below := PageWindow(long, WebBudget, false)
	if above != 50 || below == 0 || below >= 400 {
		t.Errorf("long page: above %d (want 50), below %d (want some of the 400)", above, below)
	}
	if kept[0].Ref != 1 || kept[1].Ref != 52 || kept[len(kept)-1].Ref != 9999 {
		t.Errorf("long page keeps refs %d, %d ... %d; want the web view, the first element in view, and the toolbar", kept[0].Ref, kept[1].Ref, kept[len(kept)-1].Ref)
	}
	text := Format(&Snapshot{Windows: []Window{{Display: 2, Type: "app", Pkg: "com.android.chrome", Nodes: long}}}, Options{AgentDisplay: 2})
	if !strings.Contains(text, "50 elements above it and") || !strings.Contains(text, "observe with more") {
		t.Errorf("Format() of a long page lacks the note about what is left out:\n%.300s", text[len(text)-300:])
	}
	if len(text) > 2*WebBudget {
		t.Errorf("Format() of a long page is %d characters", len(text))
	}

	// Hidden helpers of a page have no size at all and sit in the corner: they are not "above".
	helper := append([]Node{long[0], {Ref: 5000, Depth: 1, Role: "Button", ID: "menu", Web: true, Flags: "c"}}, long[1:]...)
	if kept, above, _ := PageWindow(helper, WebBudget, false); above != 50 || kept[1].Ref != 5000 {
		t.Errorf("page with a hidden helper: above %d (want 50), second kept ref %d (want the helper)", above, kept[1].Ref)
	}

	// Reading on after a scroll: of the elements not listed yet, those above the view are left out as well.
	rest, above, _ := PageWindowOf(long, long[1:20], WebBudget)
	if len(rest) != 0 || above != 19 {
		t.Errorf("reading on: kept %d, above %d; want nothing kept of 19 elements above the view", len(rest), above)
	}
}

func TestRowsOfTextsAreOneLine(t *testing.T) {
	nodes := []Node{
		{Ref: 1, Depth: 0, Role: "RecyclerView", Flags: "s"},
		// A setting and its value.
		{Ref: 2, Depth: 1, Role: "LinearLayout", Flags: "c"},
		{Ref: 3, Depth: 2, Role: "TextView", Text: "Screen mode"},
		{Ref: 4, Depth: 2, Role: "TextView", Text: "Vivid"},
		// A menu entry.
		{Ref: 5, Depth: 1, Role: "LinearLayout", Flags: "c"},
		{Ref: 6, Depth: 2, Role: "TextView", Text: "Delete"},
		// A switch in the row does something else than the row: its lines stay.
		{Ref: 7, Depth: 1, Role: "LinearLayout", Flags: "c"},
		{Ref: 8, Depth: 2, Role: "TextView", Text: "Eye comfort shield"},
		{Ref: 9, Depth: 2, Role: "Switch", Flags: "cx"},
		// A row that cannot be tapped stays as it is.
		{Ref: 10, Depth: 1, Role: "LinearLayout", ID: "header"},
		{Ref: 11, Depth: 2, Role: "TextView", Text: "Brightness"},
		// A text that can be tapped by itself stays too.
		{Ref: 12, Depth: 1, Role: "LinearLayout", Flags: "c"},
		{Ref: 13, Depth: 2, Role: "TextView", Text: "Learn more", Flags: "c"},
		// An icon that carries the label, and the same words again as text.
		{Ref: 14, Depth: 1, Role: "LinearLayout", Flags: "c"},
		{Ref: 15, Depth: 2, Role: "View", Desc: "Directions"},
		{Ref: 16, Depth: 1, Role: "LinearLayout", Flags: "c"},
		{Ref: 17, Depth: 2, Role: "ImageView", Desc: "Offers"},
		{Ref: 18, Depth: 2, Role: "TextView", Text: "Offers"},
	}
	want := []string{
		"@e1 list [scroll]",
		` @e2 group "Screen mode | Vivid" [tap]`,
		` @e5 group "Delete" [tap]`,
		" @e7 group [tap]",
		`  @e8 text "Eye comfort shield"`,
		"  @e9 switch [off]",
		" @e10 group #header",
		`  @e11 text "Brightness"`,
		" @e12 group [tap]",
		`  @e13 text "Learn more" [tap]`,
		` @e14 group "Directions" [tap]`,
		` @e16 group "Offers" [tap]`,
	}
	if got := Lines(nodes, false); !reflect.DeepEqual(got, want) {
		t.Errorf("Lines()\n got:\n%s\nwant:\n%s", strings.Join(got, "\n"), strings.Join(want, "\n"))
	}
}

func TestDiffShowsTheScreenWhenRowsChangePlaces(t *testing.T) {
	row := func(ref int, name string) Node { return Node{Ref: ref, Depth: 0, Role: "TextView", Text: name} }
	prev := &Snapshot{Windows: []Window{{Display: 2, Type: "app", Pkg: "clock", Nodes: []Node{row(1, "San Francisco"), row(2, "Seoul"), row(3, "London")}}}}
	next := &Snapshot{Windows: []Window{{Display: 2, Type: "app", Pkg: "clock", Nodes: []Node{row(2, "Seoul"), row(1, "San Francisco"), row(3, "London")}}}}
	got, full := Diff(prev, next, Options{AgentDisplay: 2})
	if !full || !strings.Contains(got, "@e2 text \"Seoul\"\n@e1 text \"San Francisco\"") {
		t.Errorf("Diff() = %q, full=%v; want the whole screen in its new order", got, full)
	}
	if got, full := Diff(prev, prev, Options{AgentDisplay: 2}); full || !strings.HasSuffix(got, "(no visible change)") {
		t.Errorf("Diff() of the same screen = %q, full=%v", got, full)
	}
}

// TestWebTextIsJoinedIntoProse covers the joining of text and inline links inside a web page.
func TestWebTextIsJoinedIntoProse(t *testing.T) {
	link := func(ref int, words string) Node {
		return Node{Ref: ref, Depth: 1, Role: "View", Text: words, Flags: "c"}
	}
	text := func(ref int, words string) Node { return Node{Ref: ref, Depth: 1, Role: "TextView", Text: words} }
	nodes := []Node{
		{Ref: 1, Depth: 0, Role: "WebView", Flags: "s"},
		// A menu: links in one block.
		link(2, "Article"),
		link(3, "Talk"),
		// A button is a block of its own, as the phone-side server marks it, and short blocks share a line.
		{Ref: 4, Depth: 1, Role: "Button", Text: "Search", Flags: "c", Break: true},
		{Ref: 5, Depth: 1, Role: "TextView", Text: "Seoul", Break: true},
		text(6, ", officially"),
		link(7, "Seoul Special Metropolitan City"),
		text(8, ", is the"),
		link(9, "capital"),
		text(10, "of"),
		link(11, "South Korea"),
		text(12, "."),
		// An input ends the run.
		{Ref: 13, Depth: 1, Role: "EditText", Hint: "Search Wikipedia", Flags: "ce"},
		text(14, "Alone after the field"),
	}
	snap := func() *Snapshot {
		return &Snapshot{Windows: []Window{{Display: 2, Type: "app", Pkg: "com.android.chrome", Nodes: append([]Node{}, nodes...)}}}
	}
	got := Format(snap(), Options{AgentDisplay: 2})
	want := strings.Join([]string{
		"# agent screen: com.android.chrome",
		"@e1 web [scroll]",
		` @e2 text "{@e2 Article} {@e3 Talk} | {@e4 Search}"`,
		` @e5 text "Seoul, officially {@e7 Seoul Special Metropolitan City}, is the {@e9 capital} of {@e11 South Korea}."`,
		` @e13 input hint="Search Wikipedia"`,
		` @e14 text "Alone after the field"`,
	}, "\n")
	if got != want {
		t.Errorf("Format()\n got:\n%s\nwant:\n%s", got, want)
	}

	// With coordinates every element keeps its own line, since each needs its point.
	withCoords := Format(snap(), Options{AgentDisplay: 2, Coords: true})
	if !strings.Contains(withCoords, `@e9 group "capital" [tap] (0,0)`) {
		t.Errorf("coords output joined the text:\n%s", withCoords)
	}

	// Outside a web page nothing is joined.
	native := snap()
	native.Windows[0].Nodes[0].Role = "ScrollView"
	if out := Format(native, Options{AgentDisplay: 2}); !strings.Contains(out, ` @e9 group "capital" [tap]`) {
		t.Errorf("native text was joined:\n%s", out)
	}

	// A block of the page (a paragraph, a table cell) starts a line of its own, and so does a heading.
	blocks := []Node{
		{Ref: 1, Depth: 0, Role: "WebView"},
		{Ref: 2, Depth: 1, Role: "Heading", Text: "History"},
		text(3, "Seoul was founded in"),
		{Ref: 4, Depth: 1, Role: "Link", Text: "18 BC", Flags: "c"},
		text(5, "."),
		{Ref: 6, Depth: 1, Role: "TextView", Text: "The next paragraph", Break: true},
		{Ref: 7, Depth: 1, Role: "Link", Text: "goes on", Flags: "c"},
		{Ref: 8, Depth: 1, Role: "Link", Text: "960px-Seoul_%28cropped%29.jpg?utm_source=x", Flags: "c"},
		{Ref: 9, Depth: 1, Role: "Link", Text: "Menu", Flags: "c", Break: true},
		// Short blocks in a row share a line: the cells of a table, the hours of a forecast.
		{Ref: 10, Depth: 1, Role: "Heading", Text: "Forecast", Break: true},
		{Ref: 11, Depth: 1, Role: "View", Text: "21시", Break: true},
		{Ref: 12, Depth: 1, Role: "TextView", Text: "흐림", Break: true},
		{Ref: 13, Depth: 1, Role: "TextView", Text: "11°", Break: true},
		{Ref: 14, Depth: 1, Role: "Link", Text: "내일", Flags: "c", Break: true},
		{Ref: 15, Depth: 1, Role: "TextView", Text: "비", Break: true},
		{Ref: 16, Depth: 1, Role: "TextView", Text: "A full sentence stays on a line of its own.", Break: true},
		{Ref: 17, Depth: 1, Role: "TextView", Text: "끝", Break: true},
	}
	wantBlocks := []string{
		"@e1 web",
		` @e2 heading "History"`,
		` @e3 text "Seoul was founded in {@e4 18 BC}."`,
		` @e6 text "The next paragraph {@e7 goes on}"`,
		` @e8 link "960px-Seoul_%28cropped%29.jpg?utm_source=x"`,
		` @e9 link "Menu"`,
		` @e10 heading "Forecast"`,
		` @e11 text "21시 | 흐림 | 11° | {@e14 내일} | 비"`,
		` @e16 text "A full sentence stays on a line of its own."`,
		` @e17 text "끝"`,
	}
	if gotBlocks := Lines(blocks, false); !reflect.DeepEqual(gotBlocks, wantBlocks) {
		t.Errorf("Lines()\n got:\n%s\nwant:\n%s", strings.Join(gotBlocks, "\n"), strings.Join(wantBlocks, "\n"))
	}

	// Long text starts a new line once the limit is passed, and a change shows as the changed line.
	long := []Node{{Ref: 1, Depth: 0, Role: "WebView"}}
	for i := 0; i < 6; i++ {
		long = append(long, text(10+i, strings.Repeat("가", 249)+"."))
	}
	lines := Lines(long, false)
	if len(lines) != 3 {
		t.Fatalf("long prose made %d lines, want the web root and 2 lines of text:\n%s", len(lines), strings.Join(lines, "\n"))
	}
	if !strings.HasPrefix(lines[2], " @e13 text ") {
		t.Errorf("second prose line starts with %.20q, want the ref of its first piece", lines[2])
	}
	prev, next := snap(), snap()
	next.Windows[0].Nodes[9].Text = "in"
	diff, full := Diff(prev, next, Options{AgentDisplay: 2})
	if full || !strings.Contains(diff, `~ @e5 text "Seoul, officially`) || !strings.Contains(diff, "{@e9 capital} in {@e11") {
		t.Errorf("Diff() = %q, full=%v", diff, full)
	}
}

// TestGolden checks the output against recorded cases, so the text agents see changes only on purpose. The cases
// come from the TypeScript implementation this package replaced. To take over a deliberate change, recompute each
// case's "want" with the new code and check the differences by hand.
func TestGolden(t *testing.T) {
	f, err := os.Open("testdata/golden.jsonl")
	if err != nil {
		t.Fatal(err)
	}
	defer f.Close()
	type options struct {
		AgentDisplay int  `json:"agentDisplay"`
		Coords       bool `json:"coords"`
	}
	type goldenCase struct {
		Kind   string    `json:"kind"`
		Name   string    `json:"name"`
		Opts   options   `json:"opts"`
		Prev   *Snapshot `json:"prev"`
		Next   *Snapshot `json:"next"`
		Node   Node      `json:"node"`
		Coords bool      `json:"coords"`
		Want   string    `json:"want"`
		Full   bool      `json:"full"`
	}
	sc := bufio.NewScanner(f)
	sc.Buffer(make([]byte, 1<<20), 1<<20)
	count := 0
	for sc.Scan() {
		var c goldenCase
		if err := json.Unmarshal(sc.Bytes(), &c); err != nil {
			t.Fatalf("case %d: %v", count+1, err)
		}
		count++
		o := Options{AgentDisplay: c.Opts.AgentDisplay, Coords: c.Opts.Coords}
		switch c.Kind {
		case "format":
			if got := Format(c.Next, o); got != c.Want {
				t.Errorf("format %s (%+v)\n got: %q\nwant: %q", c.Name, o, got, c.Want)
			}
		case "diff":
			got, full := Diff(c.Prev, c.Next, o)
			if got != c.Want || full != c.Full {
				t.Errorf("diff %s\n got: %q full=%v\nwant: %q full=%v", c.Name, got, full, c.Want, c.Full)
			}
		case "line":
			if got := NodeLine(c.Node, c.Coords); got != c.Want {
				t.Errorf("line %s\n got: %s\nwant: %s", c.Name, got, c.Want)
			}
		default:
			t.Errorf("unknown case kind %q", c.Kind)
		}
	}
	if err := sc.Err(); err != nil {
		t.Fatal(err)
	}
	if count < 50 {
		t.Errorf("only %d golden cases read", count)
	}
}

func TestALongTextIsListedWholeInSeveralLines(t *testing.T) {
	sentence := "Lorem ipsum dolor sit amet consectetur adipiscing elit sed do eiusmod tempor. "
	para := strings.TrimSpace(strings.Repeat(sentence, 5))  // about 390 characters
	long := strings.TrimSpace(strings.Repeat(sentence, 20)) // about 1,560 characters, no line break
	nodes := []Node{
		{Ref: 1, Role: "WebView", Flags: "s", Y: 1000, W: 1080, H: 2000},
		{Ref: 2, Depth: 1, Role: "TextView", Text: "\n" + para + "\n" + para + " Second.\n" + para + " Third.", Web: true, Y: 500, W: 900, H: 600},
		{Ref: 3, Depth: 1, Role: "TextView", Text: long, Web: true, Break: true, Y: 1500, W: 900, H: 600},
		{Ref: 4, Depth: 1, Role: "TextView", Text: "Short.", Web: true, Break: true, Y: 1900, W: 900, H: 40},
	}
	lines := render(nodes, false)
	var got []string
	for _, l := range lines {
		got = append(got, l.text)
	}
	text := strings.Join(got, "\n")
	if strings.Contains(text, `…"`) {
		t.Fatalf("a text within the limit was cut:\n%s", text)
	}
	// Three paragraphs are three lines of the same element, and each ends where the paragraph does.
	if n := strings.Count(text, `@e2 text "Lorem`); n != 3 {
		t.Fatalf("want 3 lines for the three paragraphs, got %d:\n%s", n, text)
	}
	mustHave := []string{`tempor. Second."`, `tempor. Third."`, `@e4 text "Short."`}
	for _, want := range mustHave {
		if !strings.Contains(text, want) {
			t.Errorf("missing %q in:\n%s", want, text)
		}
	}
	// One long paragraph is cut at the ends of sentences, and nothing of it is lost.
	var rejoined []string
	for _, l := range lines {
		if l.ref == 3 {
			if !strings.HasSuffix(l.text, `tempor."`) {
				t.Errorf("a piece does not end with a sentence: %s", l.text)
			}
			piece := strings.TrimSuffix(strings.TrimPrefix(l.text, `@e3 text "`), `"`)
			// Every piece after the first says that it goes on from the line before.
			if (len(rejoined) > 0) != strings.HasPrefix(piece, "…") {
				t.Errorf("piece %d starts wrong: %.20s", len(rejoined)+1, piece)
			}
			rejoined = append(rejoined, strings.TrimPrefix(piece, "…"))
		}
	}
	if len(rejoined) < 2 || strings.Join(rejoined, " ") != long {
		t.Errorf("the long paragraph came back as %d pieces that do not add up to it", len(rejoined))
	}

	// Outside a web page the same holds, up to LongTextLimit.
	huge := strings.TrimSpace(strings.Repeat(sentence, 100))
	native := render([]Node{{Ref: 9, Role: "TextView", Text: huge}}, false)
	total := 0
	for _, l := range native {
		total += len(l.text)
	}
	last := native[len(native)-1].text
	if total < LongTextLimit || total > LongTextLimit+40*len(native) || !strings.HasSuffix(last, `…"`) {
		t.Errorf("a text past the limit: %d characters in %d lines, ending %q", total, len(native), last[len(last)-12:])
	}

	// A change in such a text is one change, with all its lines.
	changed := append([]Node(nil), nodes...)
	changed[2].Text = long + " And more."
	prev := &Snapshot{Windows: []Window{{Display: 2, Type: "app", Pkg: "p", Nodes: nodes}}}
	next := &Snapshot{Windows: []Window{{Display: 2, Type: "app", Pkg: "p", Nodes: changed}}}
	diff, _ := Diff(prev, next, Options{AgentDisplay: 2})
	if strings.Count(diff, "~ @e3") != 1 || !strings.Contains(diff, "And more.") || strings.Contains(diff, "@e2") {
		t.Errorf("diff of a long text that grew:\n%s", diff)
	}
}
