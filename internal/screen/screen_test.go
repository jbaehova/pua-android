package screen

import (
	"bufio"
	"encoding/json"
	"os"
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
		{"coordinates", Node{Ref: 6, Role: "Button", Text: "7", Flags: "c", X: 161, Y: 1434}, true, `@e6 button "7" (161,1434)`},
		{"quotes and whitespace", Node{Ref: 10, Role: "TextView", Text: "  say \"hi\"\n\tnow <b>&</b> \\ "}, false, `@e10 text "say \"hi\" now <b>&</b> \\"`},
		{"long korean text is clipped by characters", Node{Ref: 11, Role: "TextView", Text: strings.Repeat("가", 101)}, false, `@e11 text "` + strings.Repeat("가", 100) + `…"`},
		{"exactly one hundred characters is not clipped", Node{Ref: 11, Role: "TextView", Text: strings.Repeat("가", 100)}, false, `@e11 text "` + strings.Repeat("가", 100) + `"`},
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

// TestGolden checks the output against cases recorded from the TypeScript implementation this package replaces,
// so the text agents see did not change with the port.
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
