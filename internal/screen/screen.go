// Package screen turns the phone-side server's snapshots into compact text for agents, and computes what
// changed between two reads.
package screen

import (
	"fmt"
	"strconv"
	"strings"
)

// Node is one element of a snapshot, as the phone-side server sends it.
type Node struct {
	Ref   int    `json:"ref"`
	Depth int    `json:"depth"`
	Role  string `json:"role"`
	Text  string `json:"text,omitempty"`
	Desc  string `json:"desc,omitempty"`
	Hint  string `json:"hint,omitempty"`
	ID    string `json:"id,omitempty"`
	Flags string `json:"flags,omitempty"`
	X     int    `json:"x"`
	Y     int    `json:"y"`
	W     int    `json:"w"`
	H     int    `json:"h"`
}

// Window is one window of a snapshot.
type Window struct {
	Display int    `json:"display"`
	Type    string `json:"type"`
	Pkg     string `json:"pkg"`
	Title   string `json:"title"`
	Focused bool   `json:"focused"`
	Active  bool   `json:"active"`
	Blocked bool   `json:"blocked,omitempty"`
	Nodes   []Node `json:"nodes"`
}

// Snapshot is one read of one or all displays.
type Snapshot struct {
	Windows []Window `json:"windows"`
}

// Options control how snapshots are rendered.
type Options struct {
	// AgentDisplay is the id of the agent's background display, or -1.
	AgentDisplay int
	// Coords adds each element's center point.
	Coords bool
}

// roles maps Android widget class names (last segment) to the short role names agents see.
var roles = map[string]string{
	"Button":                    "button",
	"ImageButton":               "button",
	"MaterialButton":            "button",
	"TextView":                  "text",
	"EditText":                  "input",
	"AutoCompleteTextView":      "input",
	"MultiAutoCompleteTextView": "input",
	"ImageView":                 "image",
	"Image":                     "image",
	"CheckBox":                  "checkbox",
	"Switch":                    "switch",
	"SwitchCompat":              "switch",
	"ToggleButton":              "toggle",
	"RadioButton":               "radio",
	"CheckedTextView":           "checkitem",
	"SeekBar":                   "slider",
	"ProgressBar":               "progress",
	"ScrollView":                "scroll",
	"HorizontalScrollView":      "scroll",
	"NestedScrollView":          "scroll",
	"RecyclerView":              "list",
	"ListView":                  "list",
	"GridView":                  "grid",
	"ViewPager":                 "pager",
	"WebView":                   "web",
	"Spinner":                   "dropdown",
	"NumberPicker":              "picker",
	"TabWidget":                 "tabs",
}

// actionable roles are tappable by nature, so a "tap" flag on them would be noise.
var actionable = map[string]bool{
	"button": true, "checkbox": true, "switch": true, "toggle": true, "radio": true, "checkitem": true, "input": true,
}

func role(class string) string {
	if r, ok := roles[class]; ok {
		return r
	}
	return "group"
}

// isSpace reports whether r is whitespace in the sense of JavaScript's \s, which the first version of this
// format used. It differs from unicode.IsSpace for U+0085 and U+FEFF.
func isSpace(r rune) bool {
	switch r {
	case '\t', '\n', '\v', '\f', '\r', ' ', 0x00a0, 0x1680, 0x2028, 0x2029, 0x202f, 0x205f, 0x3000, 0xfeff:
		return true
	}
	return r >= 0x2000 && r <= 0x200a
}

// clip collapses runs of whitespace to one space, trims, and cuts the text to max characters with "…".
func clip(s string, max int) string {
	var b strings.Builder
	b.Grow(len(s))
	pendingSpace := false
	for _, r := range s {
		if isSpace(r) {
			pendingSpace = true
			continue
		}
		if pendingSpace && b.Len() > 0 {
			b.WriteByte(' ')
		}
		pendingSpace = false
		b.WriteRune(r)
	}
	t := b.String()
	// Count characters, not bytes: Korean text is three bytes per character.
	n := 0
	for i := range t {
		if n == max {
			return t[:i] + "…"
		}
		n++
	}
	return t
}

// quote writes s as a JSON string the way JavaScript's JSON.stringify does: only quotes, backslashes and control
// characters are escaped, so Korean text and characters such as < and & stay readable.
func quote(s string) string {
	var b strings.Builder
	b.Grow(len(s) + 2)
	b.WriteByte('"')
	for _, r := range s {
		switch r {
		case '"':
			b.WriteString(`\"`)
		case '\\':
			b.WriteString(`\\`)
		case '\b':
			b.WriteString(`\b`)
		case '\f':
			b.WriteString(`\f`)
		case '\n':
			b.WriteString(`\n`)
		case '\r':
			b.WriteString(`\r`)
		case '\t':
			b.WriteString(`\t`)
		default:
			if r < 0x20 {
				fmt.Fprintf(&b, `\u%04x`, r)
			} else {
				b.WriteRune(r)
			}
		}
	}
	b.WriteByte('"')
	return b.String()
}

// NodeLine renders one element without indentation: the unit Diff compares.
func NodeLine(n Node, coords bool) string {
	r := role(n.Role)
	parts := []string{"@e" + strconv.Itoa(n.Ref), r}
	label := n.Text
	if label == "" {
		label = n.Desc
	}
	if label != "" {
		parts = append(parts, quote(clip(label, 100)))
	}
	if n.Text != "" && n.Desc != "" && n.Desc != n.Text {
		parts = append(parts, "desc="+quote(clip(n.Desc, 60)))
	}
	if n.Hint != "" {
		parts = append(parts, "hint="+quote(clip(n.Hint, 60)))
	}
	if label == "" && n.Hint == "" && n.ID != "" {
		parts = append(parts, "#"+n.ID)
	}
	var flags []string
	f := n.Flags
	if strings.Contains(f, "c") && !actionable[r] {
		flags = append(flags, "tap")
	}
	if strings.Contains(f, "l") {
		flags = append(flags, "long")
	}
	if strings.Contains(f, "e") && r != "input" {
		flags = append(flags, "edit")
	}
	if strings.Contains(f, "s") {
		flags = append(flags, "scroll")
	}
	if strings.Contains(f, "X") {
		flags = append(flags, "on")
	}
	if strings.Contains(f, "x") {
		flags = append(flags, "off")
	}
	if strings.Contains(f, "f") {
		flags = append(flags, "focused")
	}
	if strings.Contains(f, "S") {
		flags = append(flags, "selected")
	}
	if strings.Contains(f, "D") {
		flags = append(flags, "disabled")
	}
	if strings.Contains(f, "p") {
		flags = append(flags, "password")
	}
	if len(flags) > 0 {
		parts = append(parts, "["+strings.Join(flags, " ")+"]")
	}
	if coords {
		parts = append(parts, fmt.Sprintf("(%d,%d)", n.X, n.Y))
	}
	return strings.Join(parts, " ")
}

func displayName(id, agentDisplay int) string {
	if id == 0 {
		return "main screen"
	}
	if id == agentDisplay {
		return "agent screen"
	}
	return "display " + strconv.Itoa(id)
}

// visibleWindows returns the windows worth showing: app windows, the keyboard, blocked windows, and system
// windows only when they hold focus (dialogs, the notification shade).
func visibleWindows(s *Snapshot) []*Window {
	var out []*Window
	for i := range s.Windows {
		w := &s.Windows[i]
		switch {
		case w.Type == "keyboard" || w.Blocked:
			out = append(out, w)
		case len(w.Nodes) == 0:
		case w.Type == "app", w.Focused, w.Active:
			out = append(out, w)
		}
	}
	return out
}

func header(w *Window, o Options) string {
	where := displayName(w.Display, o.AgentDisplay)
	if w.Type == "keyboard" {
		return "# " + where + ": keyboard is open (" + w.Pkg + ")"
	}
	if w.Blocked {
		return "# " + where + ": " + w.Pkg + " is blocked for agents, content hidden"
	}
	name := w.Pkg
	if w.Title != "" && w.Title != w.Pkg {
		name = w.Title + " (" + w.Pkg + ")"
	}
	var tags []string
	if w.Type != "app" && w.Type != "" {
		tags = append(tags, w.Type)
	}
	if w.Focused {
		tags = append(tags, "focused")
	}
	if len(tags) > 0 {
		return "# " + where + ": " + name + " [" + strings.Join(tags, ", ") + "]"
	}
	return "# " + where + ": " + name
}

func headers(windows []*Window, o Options) string {
	lines := make([]string, len(windows))
	for i, w := range windows {
		lines[i] = header(w, o)
	}
	return strings.Join(lines, "\n")
}

// Format renders a snapshot as one header line per window and one line per element.
func Format(s *Snapshot, o Options) string {
	var out []string
	for _, w := range visibleWindows(s) {
		out = append(out, header(w, o))
		if w.Type == "keyboard" {
			continue
		}
		for _, n := range w.Nodes {
			indent := n.Depth
			if indent > 10 {
				indent = 10
			}
			if indent < 0 {
				indent = 0
			}
			out = append(out, strings.Repeat(" ", indent)+NodeLine(n, o.Coords))
		}
	}
	if len(out) == 0 {
		return "(nothing on this screen)"
	}
	return strings.Join(out, "\n")
}

// lineSet is the element lines of a snapshot by ref, in the order the refs first appear.
type lineSet struct {
	order []int
	line  map[int]string
}

func linesOf(windows []*Window, coords bool) lineSet {
	ls := lineSet{line: map[int]string{}}
	for _, w := range windows {
		for _, n := range w.Nodes {
			if _, seen := ls.line[n.Ref]; !seen {
				ls.order = append(ls.order, n.Ref)
			}
			ls.line[n.Ref] = NodeLine(n, coords)
		}
	}
	return ls
}

// Diff describes what changed from prev to next. It falls back to the full screen, with full true, when prev is
// nil, when the windows changed or when most elements changed.
func Diff(prev, next *Snapshot, o Options) (text string, full bool) {
	if prev == nil {
		return Format(next, o), true
	}
	prevWindows := visibleWindows(prev)
	nextWindows := visibleWindows(next)
	nextHeaders := headers(nextWindows, o)
	if headers(prevWindows, o) != nextHeaders {
		return Format(next, o), true
	}

	a := linesOf(prevWindows, o.Coords)
	b := linesOf(nextWindows, o.Coords)
	var added, removed, changed []string
	for _, ref := range b.order {
		line := b.line[ref]
		old, was := a.line[ref]
		if !was {
			added = append(added, "+ "+line)
		} else if old != line {
			// Drop the "@e12 " prefix of the old line: the ref is already at the start of the new one.
			changed = append(changed, "~ "+line+"  (was "+old[strings.Index(old, " ")+1:]+")")
		}
	}
	for _, ref := range a.order {
		if _, still := b.line[ref]; !still {
			removed = append(removed, "- "+a.line[ref])
		}
	}
	total := len(added) + len(removed) + len(changed)
	if total == 0 {
		return nextHeaders + "\n(no visible change)", false
	}
	most := len(a.order)
	if len(b.order) > most {
		most = len(b.order)
	}
	if float64(total) > float64(most)*0.5 {
		return Format(next, o), true
	}
	out := make([]string, 0, 1+total)
	out = append(out, nextHeaders)
	out = append(out, changed...)
	out = append(out, added...)
	out = append(out, removed...)
	return strings.Join(out, "\n"), false
}

// ParseRef accepts "@e12", "e12" or "12".
func ParseRef(ref string) (int, error) {
	bad := fmt.Errorf("\"%s\" is not a ref. Refs look like @e12", ref)
	s := strings.TrimFunc(ref, isSpace)
	s = strings.TrimPrefix(s, "@")
	s = strings.TrimPrefix(s, "e")
	if s == "" {
		return 0, bad
	}
	for _, r := range s {
		if r < '0' || r > '9' {
			return 0, bad
		}
	}
	n, err := strconv.Atoi(s)
	if err != nil {
		return 0, bad
	}
	return n, nil
}
