// Package screen turns the phone-side server's snapshots into compact text for agents, and computes what
// changed between two reads.
package screen

import (
	"fmt"
	"regexp"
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
	// Range is the lowest, highest and current value of a slider or progress bar.
	Range []float64 `json:"range,omitempty"`
	// Break marks the first element of a block of a web page (a paragraph, a heading, a table cell): text is
	// not joined across it.
	Break bool `json:"brk,omitempty"`
	// Web says the element is part of a web page. The phone-side server sets it, and MarkWeb sets it for
	// everything under a web view.
	Web bool `json:"web,omitempty"`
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
	// WithOwner lists apps that left the agent screen for the owner's: handed over, or taken by the owner.
	WithOwner []string `json:"withOwner,omitempty"`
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
	// Set by the phone-side server for elements of web pages.
	"Heading":    "heading",
	"Link":       "link",
	"MenuButton": "menu-button",
}

// actionable roles are tappable by nature, so a "tap" flag on them would be noise.
var actionable = map[string]bool{
	"button": true, "checkbox": true, "switch": true, "toggle": true, "radio": true, "checkitem": true, "input": true,
	"link": true, "menu-button": true,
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

// clipLine cuts an already rendered line to max characters with "…".
func clipLine(s string, max int) string {
	n := 0
	for i := range s {
		if n == max {
			return s[:i] + "…"
		}
		n++
	}
	return s
}

// quote writes s as a JSON string the way JavaScript's JSON.stringify does: only quotes, backslashes and line
// breaks are escaped, so Korean text and characters such as < and & stay readable.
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
		case '\n':
			b.WriteString(`\n`)
		case '\r':
			b.WriteString(`\r`)
		case '\t':
			b.WriteString(`\t`)
		default:
			// Other control characters say nothing to a reader: an editor's own markers, as Google Docs
			// puts at the start of a document.
			if r >= 0x20 {
				b.WriteRune(r)
			}
		}
	}
	b.WriteByte('"')
	return b.String()
}

// labelLimit is how many characters of a label are shown. Plain text is what agents read (an article, a
// message, a review), so it gets room. Labels of controls stay short.
func labelLimit(role, flags string) int {
	if role == "text" && !strings.ContainsAny(flags, "cle") {
		return 500
	}
	return 100
}

// squeeze removes all whitespace, for comparing a label with the texts it was put together from.
func squeeze(s string) string {
	var b strings.Builder
	for _, r := range s {
		if !isSpace(r) {
			b.WriteRune(r)
		}
	}
	return b.String()
}

// labelOf is what an element is called: its text, or else its description.
func labelOf(n Node) string {
	if n.Text != "" {
		return n.Text
	}
	return n.Desc
}

// madeOf reports whether label is nothing but labels of the given descendants, in their order.
func madeOf(label string, descendants []Node) bool {
	rest := squeeze(label)
	for _, d := range descendants {
		if rest == "" {
			break
		}
		if l := squeeze(labelOf(d)); l != "" && strings.HasPrefix(rest, l) {
			rest = rest[len(l):]
		}
	}
	return rest == ""
}

// shown returns the elements that get a line. It leaves out what only repeats its surroundings:
//   - a container that does nothing itself and whose label is just its contents read out, as web pages give
//     every table cell, figure and paragraph;
//   - what is inside an element whose label is just that content joined, such as a link's own text.
//
// Each of these costs a line without telling the agent anything.
func shown(nodes []Node) []Node {
	var out []Node
	// Ends of the left-out containers we are inside of. Their contents move up a level, and stay a block of
	// their own.
	var open []int
	breakNext := false
	for i := 0; i < len(nodes); i++ {
		for len(open) > 0 && open[len(open)-1] <= i {
			open = open[:len(open)-1]
			breakNext = true
		}
		p := nodes[i]
		keep := func() {
			p.Depth -= len(open)
			p.Break = p.Break || breakNext
			breakNext = false
			out = append(out, p)
		}
		label := labelOf(p)
		end := i + 1
		for end < len(nodes) && nodes[end].Depth > p.Depth {
			end++
		}
		if label == "" && end > i+1 {
			// A row to tap that holds nothing but a few texts (a setting and its value, a menu entry) is one line.
			if words := rowWords(p, nodes[i+1:end]); words != "" {
				p.Text = words
				keep()
				i = end - 1
				continue
			}
		}
		if label == "" || end == i+1 {
			keep()
			continue
		}
		if p.Flags == "" && p.Hint == "" && madeOf(label, nodes[i+1:end]) {
			open = append(open, end)
			breakNext = true
			continue
		}
		keep()
		if len(label) > 300 {
			continue
		}
		// Everything inside only repeats the label, and there is at most one thing to tap in there (the same
		// target as the element itself): the element's own line says it all.
		var joined strings.Builder
		repeats, taps, same := true, 0, true
		for k := i + 1; k < end && repeats; k++ {
			c := nodes[k]
			switch role(c.Role) {
			case "text", "image", "group", "link", "heading":
			default:
				repeats = false
			}
			if c.Hint != "" || !subset(c.Flags, p.Flags) || (c.Text != "" && c.Desc != "" && c.Desc != c.Text) {
				repeats = false
			}
			if strings.Contains(c.Flags, "c") {
				taps++
			}
			if k+1 >= end || nodes[k+1].Depth <= c.Depth {
				joined.WriteString(labelOf(c))
				same = same && squeeze(labelOf(c)) == squeeze(label)
			}
		}
		// Either the contents joined make the label, or each of them is the label once more.
		if repeats && taps <= 1 && (same || squeeze(joined.String()) == squeeze(label)) {
			i = end - 1
		}
	}
	return out
}

// rowWords joins the texts inside a tappable element that has no label of its own, when texts are all it
// holds. It returns "" for anything else: a row with a switch or a button in it keeps its lines.
func rowWords(p Node, inside []Node) string {
	if !strings.Contains(p.Flags, "c") || p.Hint != "" || len(inside) > 4 {
		return ""
	}
	var words []string
	for k, c := range inside {
		leaf := k+1 >= len(inside) || inside[k+1].Depth <= c.Depth
		r := role(c.Role)
		label := labelOf(c)
		// Plain texts, and the unnamed wrappers and pictures that carry a label instead of one.
		if !leaf || (r != "text" && r != "group" && r != "image") || label == "" || c.Hint != "" || !subset(c.Flags, "S") ||
			(c.Text != "" && c.Desc != "" && c.Desc != c.Text) || len(label) > 200 {
			return ""
		}
		word := clip(label, 100)
		// An icon's description next to the same words as text says it once.
		if len(words) > 0 && words[len(words)-1] == word {
			continue
		}
		words = append(words, word)
	}
	return strings.Join(words, " | ")
}

// MarkWeb sets Web on the elements that are inside a web page. render works this out by itself for a whole
// window. Callers that pass on only some of a window's elements mark them first, while the page's root is still
// in the list.
func MarkWeb(nodes []Node) {
	webDepth := -1
	for i := range nodes {
		if webDepth >= 0 && nodes[i].Depth <= webDepth {
			webDepth = -1
		}
		if webDepth >= 0 {
			nodes[i].Web = true
		} else if role(nodes[i].Role) == "web" {
			webDepth = nodes[i].Depth
		}
	}
}

// line is one line of output: an element, or a run of web text put together.
type line struct {
	ref   int
	depth int
	text  string
	// more is set on the second and later lines of one long text.
	more bool
}

// proseLimit is how long a line of joined web text may get before it ends at the next end of a sentence. At
// twice that it ends wherever it is. Pages that mark their paragraphs rarely get there.
const proseLimit = 600

// Short blocks of a web page that follow each other (table cells, menu entries, the hours of a forecast) share
// a line, separated by " | ", up to packLimit characters. A block longer than packShort keeps its own line.
const (
	packShort = 80
	packLimit = 300
)

// piece classifies an element of a web page for joining: 't' for plain text, 'l' for a short link or other
// tappable words, 0 for anything that keeps its own line.
func piece(n Node, leaf bool) byte {
	if !n.Web || !leaf || n.Hint != "" {
		return 0
	}
	r := role(n.Role)
	label := labelOf(n)
	if label == "" || (n.Text != "" && n.Desc != "" && n.Desc != n.Text) {
		return 0
	}
	if (r == "text" || r == "group") && n.Flags == "" {
		return 't'
	}
	if (r == "link" || r == "button" || r == "text" || r == "group") && (n.Flags == "c" || n.Flags == "cf") && len(label) <= 120 && !fileName.MatchString(label) {
		return 'l'
	}
	return 0
}

// fileName matches labels that are a picture's file name, as links around unnamed pictures have.
var fileName = regexp.MustCompile(`(?i)\.(jpe?g|png|gif|svg|webp)(\?|$)`)

// segment is an element with a line of its own, or the joined text of one block of a web page.
type segment struct {
	first  Node
	prose  string
	pieces int
	// own is set for a line of a long text that was split: it is written as it is and shares its line with nothing.
	own bool
}

// LongTextLimit is about how many characters of one long text outside a web page are listed. On a web page the
// page's own budget is the limit.
const LongTextLimit = 4000

// whole returns a plain text that is too long for one line as several: one for each paragraph of the text, and a
// long paragraph in pieces that end with a sentence, each piece after the first starting with "…" to say that it
// goes on from the line before. A text cut at its first 500 characters has no other way to be read. It returns
// nil for anything else, and stops with "…" at about max characters.
func whole(n Node, max int) []string {
	// Only a text that is nothing but text: a state (selected, disabled) is said on the element's own line.
	if role(n.Role) != "text" || n.Flags != "" || n.Hint != "" || (n.Text != "" && n.Desc != "" && n.Desc != n.Text) {
		return nil
	}
	label := labelOf(n)
	limit := labelLimit("text", n.Flags)
	if len(label) <= limit || len([]rune(clip(label, 1<<30))) <= limit {
		return nil
	}
	var out []string
	used := 0
	for _, para := range strings.FieldsFunc(label, func(r rune) bool { return r == '\n' || r == '\r' || r == 0x2028 || r == 0x2029 }) {
		rest := []rune(clip(para, 1<<30))
		for goesOn := ""; len(rest) > 0; goesOn = "…" {
			cut := len(rest)
			if cut > 2*proseLimit {
				cut = 0
				// The first end of a sentence past the limit, or else the last space before twice the limit.
				for i := proseLimit; i < 2*proseLimit; i++ {
					if (rest[i-1] == '.' || rest[i-1] == '?' || rest[i-1] == '!') && rest[i] == ' ' {
						cut = i
						break
					}
				}
				for i := 2 * proseLimit; cut == 0 && i > proseLimit; i-- {
					if rest[i] == ' ' {
						cut = i
					}
				}
				if cut == 0 {
					cut = 2 * proseLimit
				}
			}
			if used+cut > max {
				if max > used {
					out = append(out, goesOn+string(rest[:max-used])+"…")
				} else if len(out) > 0 {
					out[len(out)-1] += "…"
				}
				return out
			}
			out = append(out, goesOn+strings.TrimSpace(string(rest[:cut])))
			used += cut
			rest = []rune(strings.TrimSpace(string(rest[cut:])))
		}
	}
	return out
}

// render turns a window's elements into lines. What only repeats its surroundings is left out (see shown).
// Inside a web page, text and the links in it are joined into lines of prose, with each link written as
// {@e12 its words}, and short blocks in a row share a line: a paragraph with ten links is one line instead of
// twenty, and so is a menu or a table row.
func render(nodes []Node, coords bool) []line {
	MarkWeb(nodes)
	list := shown(nodes)
	indent := func(n Node) int {
		if n.Depth > 10 {
			return 10
		}
		if n.Depth < 0 {
			return 0
		}
		return n.Depth
	}
	kinds := make([]byte, len(list))
	if !coords {
		for i, n := range list {
			leaf := i+1 >= len(list) || list[i+1].Depth <= n.Depth
			kinds[i] = piece(n, leaf)
		}
	}

	// First the blocks: runs of text and links at one depth, up to where the page starts a new block.
	var segments []segment
	for i := 0; i < len(list); {
		n := list[i]
		if kinds[i] == 0 {
			if parts := whole(n, LongTextLimit); parts != nil && !coords {
				for _, part := range parts {
					segments = append(segments, segment{first: n, prose: part, own: true})
				}
			} else {
				segments = append(segments, segment{first: n})
			}
			i++
			continue
		}
		j := i + 1
		for j < len(list) && kinds[j] != 0 && list[j].Depth == n.Depth && !list[j].Break {
			j++
		}
		var b strings.Builder
		first, count, length := i, 0, 0
		sentenceEnd := false
		flush := func() {
			if b.Len() > 0 {
				segments = append(segments, segment{first: list[first], prose: b.String(), pieces: count})
				b.Reset()
				count, length = 0, 0
			}
		}
		for k := i; k < j; k++ {
			c := list[k]
			if parts := whole(c, WebBudget); parts != nil && kinds[k] == 't' {
				flush()
				for _, part := range parts {
					segments = append(segments, segment{first: c, prose: part, own: true})
				}
				sentenceEnd = false
				continue
			}
			word := clip(labelOf(c), labelLimit(role(c.Role), c.Flags))
			if length >= 2*proseLimit || (length >= proseLimit && sentenceEnd) {
				flush()
			}
			sentenceEnd = strings.HasSuffix(word, ".") || strings.HasSuffix(word, "?") || strings.HasSuffix(word, "!")
			if b.Len() == 0 {
				first = k
			} else if !closesUp(word) {
				b.WriteByte(' ')
			}
			if kinds[k] == 'l' {
				word = "{@e" + strconv.Itoa(c.Ref) + " " + word + "}"
			}
			b.WriteString(word)
			count++
			length += len([]rune(word)) + 1
		}
		flush()
		i = j
	}

	// Then the lines: short blocks that follow each other share one.
	var out []line
	for i := 0; i < len(segments); {
		s := segments[i]
		if s.own {
			more := i > 0 && segments[i-1].own && segments[i-1].first.Ref == s.first.Ref
			out = append(out, line{s.first.Ref, indent(s.first), "@e" + strconv.Itoa(s.first.Ref) + " text " + quote(s.prose), more})
			i++
			continue
		}
		if s.prose == "" {
			out = append(out, line{ref: s.first.Ref, depth: indent(s.first), text: NodeLine(s.first, coords)})
			i++
			continue
		}
		text, pieces := s.prose, s.pieces
		j := i + 1
		for packable(s.prose) && j < len(segments) {
			next := segments[j]
			if next.own || !packable(next.prose) || next.first.Depth != s.first.Depth || len([]rune(text))+len([]rune(next.prose)) > packLimit {
				break
			}
			text += " | " + next.prose
			pieces += next.pieces
			j++
		}
		if pieces == 1 {
			// One piece alone is an ordinary element.
			out = append(out, line{ref: s.first.Ref, depth: indent(s.first), text: NodeLine(s.first, coords)})
		} else {
			out = append(out, line{ref: s.first.Ref, depth: indent(s.first), text: "@e" + strconv.Itoa(s.first.Ref) + " text " + quote(text)})
		}
		i = j
	}
	return out
}

// packable reports whether a block's text is an item that can share a line: short, and not a sentence.
func packable(prose string) bool {
	if prose == "" || len([]rune(prose)) > packShort {
		return false
	}
	return !strings.HasSuffix(prose, ".") && !strings.HasSuffix(prose, "?") && !strings.HasSuffix(prose, "!")
}

// closesUp reports whether a piece of text attaches to the one before it without a space.
func closesUp(word string) bool {
	return word != "" && strings.ContainsRune(",.;:!?)]%", rune(word[0]))
}

// Lines renders elements one per line, indented by depth.
func Lines(nodes []Node, coords bool) []string {
	rendered := render(nodes, coords)
	out := make([]string, len(rendered))
	for i, l := range rendered {
		out[i] = strings.Repeat(" ", l.depth) + l.text
	}
	return out
}

// subset reports whether every flag in a is also in b.
func subset(a, b string) bool {
	for _, f := range a {
		if !strings.ContainsRune(b, f) {
			return false
		}
	}
	return true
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
		parts = append(parts, quote(clip(label, labelLimit(r, n.Flags))))
	}
	if n.Text != "" && n.Desc != "" && n.Desc != n.Text {
		parts = append(parts, "desc="+quote(clip(n.Desc, 60)))
	}
	if n.Hint != "" {
		parts = append(parts, "hint="+quote(clip(n.Hint, 60)))
	}
	if label == "" && n.Hint == "" && n.ID != "" && !strings.Contains(n.ID, "resource_name_obfuscated") {
		parts = append(parts, "#"+n.ID)
	}
	if len(n.Range) == 3 {
		num := func(f float64) string { return strconv.FormatFloat(f, 'f', -1, 64) }
		parts = append(parts, "value="+num(n.Range[2])+" ("+num(n.Range[0])+" to "+num(n.Range[1])+")")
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

// Chrome labels the Custom Tab window "Chrome" even when its toolbar shows a page title.
func windowTitle(w *Window, o Options) string {
	if w.Display == 0 || w.Display != o.AgentDisplay || w.Type != "app" || w.Pkg != "com.android.chrome" || w.Title != "Chrome" {
		return w.Title
	}
	MarkWeb(w.Nodes)
	for i, n := range w.Nodes {
		if n.Web || n.ID != "title_url_container" {
			continue
		}
		for _, child := range w.Nodes[i+1:] {
			if child.Depth <= n.Depth {
				break
			}
			if !child.Web && child.ID == "title_bar" && child.Role == "TextView" {
				if title := strings.Join(strings.Fields(child.Text), " "); title != "" {
					return "Chrome: " + title
				}
			}
		}
	}
	return w.Title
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
	if title := windowTitle(w, o); title != "" && title != w.Pkg {
		name = title + " (" + w.Pkg + ")"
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
		nodes, above, below := PageWindow(w.Nodes, WebBudget, false)
		out = append(out, Lines(nodes, o.Coords)...)
		if note := windowNote(above, below); note != "" {
			out = append(out, note)
		}
	}
	if len(out) == 0 {
		return "(nothing on this screen)"
	}
	if statelessWebControls(s) {
		out = append(out, webControlsNote)
	}
	return strings.Join(out, "\n")
}

// WebBudget is about how many characters of a web page one read lists. A search result page of a portal runs to
// 30,000 characters, most of it far below what is on screen.
const WebBudget = 12000

// PageWindow cuts a long web page down to what one read should list: from what is in view onwards, up to budget
// characters. Elements of the page above the view and beyond the budget are left out and counted. A page within
// the budget is returned whole, unless always is set (for reading on after a scroll, when what is above has
// been read already). Elements that are not part of a web page are always kept.
//
// A web page lists elements outside the view with their bounds squeezed flat against the edge they left by,
// which is how above and below are told apart.
func PageWindow(nodes []Node, budget int, always bool) (kept []Node, above, below int) {
	MarkWeb(nodes)
	size := 0
	for _, n := range nodes {
		if n.Web {
			size += len(labelOf(n)) + 6
		}
	}
	if size <= budget && !always {
		return nodes, 0, 0
	}
	return windowAt(nodes, viewTop(nodes), budget)
}

// PageWindowOf is PageWindow for some of a screen's elements (those not listed yet after a scroll): where the view
// starts is taken from the whole screen, and what is above it is always left out.
func PageWindowOf(whole, part []Node, budget int) (kept []Node, above, below int) {
	MarkWeb(whole)
	return windowAt(part, viewTop(whole), budget)
}

// viewTop is the top edge of a web page's view: the web view's own top, or else the highest element of the page.
func viewTop(nodes []Node) int {
	top := 1 << 30
	for _, n := range nodes {
		if !n.Web && role(n.Role) == "web" {
			return n.Y - n.H/2
		}
		if n.Web && n.Y-n.H/2 < top {
			top = n.Y - n.H/2
		}
	}
	return top
}

func windowAt(nodes []Node, top, budget int) (kept []Node, above, below int) {
	used := 0
	for _, n := range nodes {
		switch {
		case !n.Web:
			kept = append(kept, n)
		case n.H <= 0 && n.W > 0 && n.Y <= top+1:
			// Flat but as wide as it was: scrolled out through the top. Hidden helpers of a page have no width.
			above++
		case used > budget && !n.Break:
			// Past the budget, go on to the end of the block that is being listed.
			if below > 0 {
				below++
			} else {
				kept = append(kept, n)
			}
		case used > budget:
			below++
		default:
			used += len(labelOf(n)) + 6
			kept = append(kept, n)
		}
	}
	return kept, above, below
}

// windowNote says what PageWindow left out, so the agent knows the page goes on and how to read it.
func windowNote(above, below int) string {
	switch {
	case above > 0 && below > 0:
		return fmt.Sprintf("(This page is listed from what is in view: %d elements above it and %d further down are left out. Scroll, or observe with more, to read on.)", above, below)
	case below > 0:
		return fmt.Sprintf("(The page goes on: %d elements further down are left out. Scroll down, or observe with more, to read on.)", below)
	case above > 0:
		return fmt.Sprintf("(This page is listed from what is in view: %d elements above it are left out. Scroll up to read them.)", above)
	}
	return ""
}

// Windowed reports whether a read of the snapshot leaves part of a web page out.
func Windowed(s *Snapshot) bool {
	for _, w := range visibleWindows(s) {
		if _, above, below := PageWindow(w.Nodes, WebBudget, false); above+below > 0 {
			return true
		}
	}
	return false
}

// webControlsNote is added when a web page has checkboxes or radio buttons. Chrome reports neither their state
// nor, often, their labels unless a screen reader is running, so the list alone would mislead.
const webControlsNote = "(This web page does not report whether its checkboxes and radio buttons are on, and may leave out their labels. A screenshot shows them.)"

func statelessWebControls(s *Snapshot) bool {
	for _, w := range visibleWindows(s) {
		for _, n := range w.Nodes {
			if !n.Web || strings.ContainsAny(n.Flags, "Xx") {
				continue
			}
			switch role(n.Role) {
			case "checkbox", "radio", "switch":
				return true
			}
		}
	}
	return false
}

// lineSet is the element lines of a snapshot by ref, in the order the refs first appear.
type lineSet struct {
	order []int
	line  map[int]string
}

func linesOf(windows []*Window, coords bool) lineSet {
	ls := lineSet{line: map[int]string{}}
	for _, w := range windows {
		for _, l := range render(w.Nodes, coords) {
			old, seen := ls.line[l.ref]
			if !seen {
				ls.order = append(ls.order, l.ref)
			}
			if seen && l.more {
				// A long text is several lines under one ref.
				ls.line[l.ref] = old + "\n" + l.text
			} else {
				ls.line[l.ref] = l.text
			}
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
			changed = append(changed, "~ "+line+"  (was "+clipLine(old[strings.Index(old, " ")+1:], 160)+")")
		}
	}
	for _, ref := range a.order {
		if _, still := b.line[ref]; !still {
			removed = append(removed, "- "+a.line[ref])
		}
	}
	// The same elements in another order (a row dragged to a new place) is a change no line shows.
	if reordered(a.order, b) || reordered(b.order, a) {
		return Format(next, o), true
	}
	total := len(added) + len(removed) + len(changed)
	if total == 0 {
		if statelessWebControls(next) {
			return nextHeaders + "\n(no visible change)\n" + webControlsNote, false
		}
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

// reordered reports whether the refs of order that other also has come in a different order there.
func reordered(order []int, other lineSet) bool {
	var common []int
	for _, ref := range order {
		if _, ok := other.line[ref]; ok {
			common = append(common, ref)
		}
	}
	i := 0
	for _, ref := range other.order {
		if i < len(common) && common[i] == ref {
			i++
		}
	}
	return i != len(common)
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
