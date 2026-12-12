// Package session is one agent session on one phone: the operations behind both the CLI and the MCP server.
// A display argument is "agent" (the default when empty) or "main".
package session

import (
	"encoding/base64"
	"encoding/json"
	"errors"
	"fmt"
	"math"
	"os"
	"sort"
	"strconv"
	"strings"
	"time"

	"github.com/jbaehova/pua-android/internal/phone"
	"github.com/jbaehova/pua-android/internal/screen"
)

// Result is what an operation tells the agent: text, and a JPEG when a screenshot was asked for.
type Result struct {
	Text  string
	Image []byte
}

// Target names an element by ref ("@e12") or by its visible text.
type Target struct {
	Ref   string
	Label string
	// Scroll makes a label search scroll down the screen when the element is not visible yet.
	Scroll bool
}

// GestureArgs are the coordinates of a gesture. Nil means not given.
type GestureArgs struct {
	X, Y, X2, Y2 *int
	// Ref names an element to use instead of X and Y, and Ref2 one instead of X2 and Y2.
	Ref, Ref2 string
	// Direction is "up" or "down", for scroll.
	Direction string
	Display   string
	// FromScreenshot says the coordinates are pixels of the last screenshot, not of the screen.
	FromScreenshot bool
}

// Session keeps the last screen the agent saw per display, so actions can answer with only what changed.
type Session struct {
	Phone  *phone.Phone
	Coords bool
	Last   map[int]*screen.Snapshot

	// shotScale is the scale from the last screenshot's pixels to screen pixels, per display argument.
	shotScale map[string]float64
}

// settled is what the server returns after an action: the new screen and details about the action.
type settled struct {
	screen.Snapshot
	Display             int          `json:"display"`
	SettledMs           *int         `json:"settledMs"`
	StillChanging       bool         `json:"stillChanging"`
	WokePhone           bool         `json:"wokePhone"`
	Via                 string       `json:"via"`
	TextVia             string       `json:"textVia"`
	Ref                 int          `json:"ref"`
	Moved               *bool        `json:"moved"`
	MovedFromMainScreen bool         `json:"movedFromMainScreen"`
	AudioNote           string       `json:"audioNote"`
	Package             string       `json:"package"`
	OpenedOnMain        bool         `json:"openedOnMain"`
	UnknownSettingsPage string       `json:"unknownSettingsPage"`
	TimedOut            bool         `json:"timedOut"`
	WaitedMs            int          `json:"waitedMs"`
	Steps               []stepResult `json:"steps"`
	StoppedAt           int          `json:"stoppedAt"`
	// scrolled is set by the caller when the action scrolled the screen.
	scrolled bool
}

type stepResult struct {
	Step    int    `json:"step"`
	Do      string `json:"do"`
	OK      bool   `json:"ok"`
	Via     string `json:"via"`
	TextVia string `json:"textVia"`
	Error   string `json:"error"`
	// Moved is set for a scroll step: whether anything moved.
	Moved *bool `json:"moved"`
}

// appTips are short notes about apps whose layout hides something agents are often asked for. They are added to
// what open returns for that app.
var appTips = map[string]string{
	"com.android.vending": "in the Korean Play Store, 인기 차트 opens Top charts. 인기 앱/게임 is the free chart. When it is selected, the numbered rows show the ranking.",
	"com.kakao.talk":      "the owner's chat with themself is called My Chatroom (나와의 채팅). Reach it from the Friends tab: the owner's own profile at the top, then My Chatroom.",
}

// screenshotWidth is the width screenshots are scaled to. PUA_ANDROID_SHOT_WIDTH overrides it for experiments.
func screenshotWidth() int {
	if v, err := strconv.Atoi(os.Getenv("PUA_ANDROID_SHOT_WIDTH")); err == nil && v >= 240 && v <= 1440 {
		return v
	}
	return 720
}

func New(p *phone.Phone, coords bool) *Session {
	return &Session{Phone: p, Coords: coords, Last: map[int]*screen.Snapshot{}, shotScale: map[string]float64{}}
}

func disp(display string) string {
	if display == "" {
		return "agent"
	}
	return display
}

func (s *Session) options() screen.Options {
	return screen.Options{AgentDisplay: s.Phone.Hello.AgentDisplay, Coords: s.Coords}
}

func (s *Session) note(display int) {
	if display > 0 && s.Phone.Hello.AgentDisplay != display {
		s.Phone.Hello.AgentDisplay = display
	}
}

// wokeNote goes before an answer for which the phone's screen had to be turned on.
const wokeNote = "(The phone was asleep, so its screen was turned on for this. It stays locked, and goes back to sleep when you are done.)"

// noChange is how screen.Diff ends when nothing differs.
const noChange = "(no visible change)"

// changed records the new screen and renders it as a diff against the previous one.
func (s *Session) changed(r *settled, preface string, forceFull bool) Result {
	s.note(r.Display)
	prev := s.Last[r.Display]
	snap := r.Snapshot
	s.Last[r.Display] = &snap
	var body string
	if forceFull {
		body = screen.Format(&snap, s.options())
	} else {
		body, _ = screen.Diff(prev, &snap, s.options())
	}
	if r.scrolled && screen.Windowed(&snap) {
		// A long web page is listed from what is in view, so after a scroll the list starts somewhere else. A
		// list of what changed would say next to nothing: the elements are the same, only the view moved.
		body = screen.Format(&snap, s.options())
	} else if r.scrolled && strings.HasSuffix(body, noChange) {
		// A web page lists elements beyond the part in view, so scrolling it can change nothing in the list.
		body = strings.TrimSuffix(body, noChange) + "(scrolled, and the elements read the same as before: they were already listed, as on a web page, or this screen draws what only a screenshot shows)"
	}
	timing := ""
	if r.SettledMs != nil {
		timing = fmt.Sprintf(" (settled in %d ms)", *r.SettledMs)
		if r.StillChanging {
			// A stopwatch, a countdown or a video never goes quiet: say so instead of calling it settled.
			timing = fmt.Sprintf(" (read after %d ms; the screen keeps updating)", *r.SettledMs)
		}
	}
	if r.WokePhone {
		preface = wokeNote + " " + preface
	}
	return Result{Text: preface + timing + "\n" + body}
}

// emptyAgentScreen says that nothing is on the agent screen, and where its app went when the owner has it.
func emptyAgentScreen(withOwner []string) string {
	if len(withOwner) == 0 {
		return "The agent screen is empty. Use open to start an app on it."
	}
	return fmt.Sprintf("The agent screen is empty: %s is on the owner's screen now, where the owner has it. "+
		"Opening it again can take it away from them, so do that only when the task cannot go on without it, and say so in your answer.",
		strings.Join(withOwner, ", "))
}

func (s *Session) Observe(display string, screenshot bool) (Result, error) {
	display = disp(display)
	var snap screen.Snapshot
	if err := s.Phone.CallInto("observe", map[string]any{"display": display}, 0, &snap); err != nil {
		return Result{}, err
	}
	id := s.Phone.Hello.AgentDisplay
	if display == "main" {
		id = 0
	} else if len(snap.Windows) > 0 {
		id = snap.Windows[0].Display
	}
	s.note(id)
	prev := s.Last[id]
	s.Last[id] = &snap
	text := screen.Format(&snap, s.options())
	if screenshot && prev != nil {
		// A screenshot is mostly asked for right after a read, for what the elements do not say. The same list
		// again would only cost tokens.
		if diff, full := screen.Diff(prev, &snap, s.options()); !full && strings.Contains(diff, noChange) {
			text = strings.Replace(diff, noChange, "(The elements are as last shown. observe without screenshot lists them again.)", 1)
		}
	}
	if display == "agent" && len(snap.Windows) == 0 {
		text = emptyAgentScreen(snap.WithOwner)
	}
	result := Result{Text: text}
	if screenshot {
		return s.WithScreenshot(result, display)
	}
	return result, nil
}

// WithScreenshot attaches the current image of the requested display to an existing result.
func (s *Session) WithScreenshot(result Result, display string) (Result, error) {
	shot, err := s.shot(display)
	var pe *phone.Error
	if errors.As(err, &pe) && pe.Code == "blocked_app" {
		// The elements of a blocked app are left out of a read, and its picture is too.
		result.Text += "\n(No screenshot: " + pe.Message + ".)"
		return result, nil
	}
	if err != nil {
		return Result{}, err
	}
	result.Image = shot.jpeg
	result.Text += fmt.Sprintf("\n(Screenshot %dx%d; the screen is %dx%d. To act on something you see only in the screenshot, use gesture with its screenshot coordinates and fromScreenshot: true.)",
		shot.Width, shot.Height, shot.ScreenWidth, shot.ScreenHeight)
	return result, nil
}

type shot struct {
	JPEG         string `json:"jpeg"`
	Width        int    `json:"width"`
	Height       int    `json:"height"`
	ScreenWidth  int    `json:"screenWidth"`
	ScreenHeight int    `json:"screenHeight"`
	jpeg         []byte
}

func (s *Session) shot(display string) (*shot, error) {
	var r shot
	err := s.Phone.CallInto("screenshot", map[string]any{"display": display, "maxWidth": screenshotWidth(), "quality": 70}, 0, &r)
	if err != nil {
		return nil, err
	}
	r.jpeg, err = base64.StdEncoding.DecodeString(r.JPEG)
	if err != nil {
		return nil, fmt.Errorf("the phone sent a broken screenshot: %w", err)
	}
	if r.Width > 0 {
		s.shotScale[display] = float64(r.ScreenWidth) / float64(r.Width)
	}
	return &r, nil
}

// ObservePages reads a screen and then scrolls down up to more screens, returning everything in one result:
// the first screen in full, then only the elements that came into view. The screen stays where reading ended.
func (s *Session) ObservePages(display string, more int) (Result, error) {
	display = disp(display)
	var r struct {
		screen.Snapshot
		Pages      []screen.Snapshot `json:"pages"`
		ReachedEnd bool              `json:"reachedEnd"`
		Final      *screen.Snapshot  `json:"final"`
		Back       *bool             `json:"back"`
	}
	if err := s.Phone.CallInto("observe", map[string]any{"display": display, "more": more}, 60*time.Second, &r); err != nil {
		return Result{}, err
	}
	id := s.Phone.Hello.AgentDisplay
	if display == "main" {
		id = 0
	} else if len(r.Windows) > 0 {
		id = r.Windows[0].Display
	}
	s.note(id)
	var b strings.Builder
	b.WriteString(screen.Format(&r.Snapshot, s.options()))
	// Lists recycle their row views, so after a scroll the same ref can carry another row's text. What was
	// already shown is therefore tracked by content, and by ref only for elements without any text.
	seen := map[string]bool{}
	// A web page does not recycle anything: its elements keep their refs, and its text repeats words ("and",
	// a comma) that must not be dropped the second time. So inside a web page, ref alone decides.
	key := func(n screen.Node) string {
		if n.Web || (n.Text == "" && n.Desc == "" && n.Hint == "") {
			return fmt.Sprintf("ref:%d", n.Ref)
		}
		return n.Role + "\x00" + n.Text + "\x00" + n.Desc + "\x00" + n.Hint
	}
	for _, w := range r.Windows {
		// Only what the first read listed counts as shown: a long web page is cut off, and goes on below.
		shown, _, _ := screen.PageWindow(w.Nodes, screen.WebBudget, false)
		for _, n := range shown {
			seen[key(n)] = true
		}
	}
	last := &r.Snapshot
	for i := range r.Pages {
		page := &r.Pages[i]
		last = page
		fmt.Fprintf(&b, "\n--- scrolled down (%d) ---", i+1)
		for _, w := range page.Windows {
			if w.Type != "app" {
				continue
			}
			screen.MarkWeb(w.Nodes)
			var fresh []screen.Node
			for _, n := range w.Nodes {
				if !seen[key(n)] {
					fresh = append(fresh, n)
				}
			}
			// Of a long web page, each screen adds what came into view, up to the same budget as a read.
			fresh, _, below := screen.PageWindowOf(w.Nodes, fresh, screen.WebBudget)
			for _, n := range fresh {
				seen[key(n)] = true
			}
			for _, l := range screen.Lines(fresh, s.Coords) {
				b.WriteString("\n" + l)
			}
			if below > 0 && i == len(r.Pages)-1 {
				fmt.Fprintf(&b, "\n(The page goes on: %d elements further down are left out.)", below)
			}
		}
	}
	// A view can hold more than one read lists: a wide table, or the end of a long page, where nothing scrolls
	// any more. What is left of it is read on from where the last read stopped, without a scroll.
	for chunk := 1; chunk <= more-len(r.Pages); chunk++ {
		wrote := false
		for _, w := range last.Windows {
			if w.Type != "app" {
				continue
			}
			screen.MarkWeb(w.Nodes)
			var fresh []screen.Node
			for _, n := range w.Nodes {
				if n.Web && !seen[key(n)] {
					fresh = append(fresh, n)
				}
			}
			fresh, _, below := screen.PageWindowOf(w.Nodes, fresh, screen.WebBudget)
			if len(fresh) == 0 {
				continue
			}
			if !wrote {
				fmt.Fprintf(&b, "\n--- the same view, read on (%d) ---", chunk)
				wrote = true
			}
			for _, n := range fresh {
				seen[key(n)] = true
			}
			for _, l := range screen.Lines(fresh, s.Coords) {
				b.WriteString("\n" + l)
			}
			if below > 0 && chunk == more-len(r.Pages) {
				fmt.Fprintf(&b, "\n(The page goes on: %d elements further down are left out. observe with more again reads on.)", below)
			}
		}
		if !wrote {
			break
		}
	}
	if r.ReachedEnd {
		b.WriteString("\n(end of the screen's content)")
	}
	if len(r.Pages) > 0 {
		where := "The screen is back where it started."
		if r.Back != nil && !*r.Back {
			where = "The screen is scrolled back up, and not quite where it started: read it again before you use coordinates."
		}
		b.WriteString("\n(" + where + " To act on something further down, use act with its label and scroll.)")
	}
	if r.Final != nil {
		last = r.Final
	}
	s.Last[id] = last
	return Result{Text: b.String()}, nil
}

// Screenshot returns a JPEG of the display.
func (s *Session) Screenshot(display string) ([]byte, error) {
	r, err := s.shot(disp(display))
	if err != nil {
		return nil, err
	}
	return r.jpeg, nil
}

func (s *Session) Open(app, display string) (Result, error) {
	display = disp(display)
	var r settled
	if err := s.Phone.CallInto("open", map[string]any{"target": app, "display": display}, 30*time.Second, &r); err != nil {
		return Result{}, err
	}
	where := "agent screen"
	if display == "main" {
		where = "main screen"
	}
	preface := fmt.Sprintf("Opened %s on the %s.", app, where)
	if r.UnknownSettingsPage != "" {
		preface = fmt.Sprintf("There is no direct page %s, so Settings was opened on the %s at its first page. Find the setting from here (act with a label and scroll). Direct pages: %s.", app, where, r.UnknownSettingsPage)
	}
	if r.MovedFromMainScreen {
		preface += " This app's existing task was moved from the owner's screen. It goes back, out of sight, when the session ends."
	}
	if r.AudioNote != "" {
		preface += " " + r.AudioNote + "."
	}
	if tip := appTips[r.Package]; tip != "" {
		preface += " Tip: " + tip
	}
	if r.OpenedOnMain {
		preface = fmt.Sprintf("%s did not open on the agent screen. It came up on the owner's screen instead, which some apps insist on. Tell the owner, and use display \"main\" to work with it there.", app)
	}
	return s.changed(&r, preface, true), nil
}

// Act performs tap, long_press, type, set_text, scroll_down or scroll_up on an element.
func (s *Session) Act(t Target, action, text, display string) (Result, error) {
	typing := action == "type" || action == "set_text"
	if t.Ref == "" && t.Label == "" && (action == "scroll_down" || action == "scroll_up") {
		// No element named: scroll the screen itself.
		return s.Gesture("scroll", GestureArgs{Direction: strings.TrimPrefix(action, "scroll_"), Display: display})
	}
	if t.Ref == "" && t.Label == "" && !typing {
		return Result{}, errors.New("act needs a ref or a label")
	}
	params := map[string]any{"action": action, "display": disp(display)}
	if action == "type" || action == "set_text" {
		params["text"] = text
	}
	if t.Ref != "" {
		ref, err := screen.ParseRef(t.Ref)
		if err != nil {
			return Result{}, err
		}
		params["ref"] = ref
	} else if t.Label != "" {
		params["label"] = t.Label
		if t.Scroll {
			params["scroll"] = true
		}
	}
	var r settled
	if err := s.Phone.CallInto("act", params, 60*time.Second, &r); err != nil {
		return Result{}, s.withScreen(err, display)
	}
	what := action
	if action == "type" || action == "set_text" {
		what = fmt.Sprintf("%s %s into", action, quote(text))
	}
	via := ""
	switch r.Via {
	case "tap":
		via = " (by tapping its center)"
	case "link":
		via = " (the phone is locked, so the link's address was opened instead of touching it)"
	}
	r.scrolled = (action == "scroll_down" || action == "scroll_up") && (r.Moved == nil || *r.Moved)
	preface := fmt.Sprintf("Did %s @e%d%s.", what, r.Ref, via)
	if (action == "scroll_down" || action == "scroll_up") && r.Moved != nil && !*r.Moved {
		preface = fmt.Sprintf("Tried %s on @e%d, but nothing moved: it is at its end, or it does not scroll that way.", action, r.Ref)
	}
	if r.Via == "web_action" {
		preface += " " + webActionWarning
	}
	if r.TextVia == "set" {
		preface += " " + setTextWarning
	}
	return s.changed(&r, preface, false), nil
}

// withScreen adds the screen as it is now to an error that means the agent's picture of it is out of date: a
// ref that is gone, or a label that is not there. The agent would read the screen next anyway, and this saves
// it the call.
func (s *Session) withScreen(err error, display string) error {
	var pe *phone.Error
	if !errors.As(err, &pe) || (pe.Code != "stale_ref" && pe.Code != "unknown_ref" && pe.Code != "label_not_found") {
		return err
	}
	now, readErr := s.Observe(display, false)
	if readErr != nil {
		return err
	}
	return &phone.Error{Code: pe.Code, Message: pe.Message + ". The screen now:\n" + now.Text, Hint: pe.Hint}
}

// setTextWarning tells the agent that text went in through the last-resort method. Pasting is the reliable way,
// and Android blocks the clipboard while the phone is locked.
// webActionWarning tells the agent that a web element was pressed without a touch, which is all a locked phone
// allows and which pages often ignore.
const webActionWarning = "Warning: the phone is locked, so this went in without a touch, and web pages often ignore that. If nothing changed, tell the owner that this step needs the phone unlocked."

const setTextWarning = "Warning: the text was set directly, because pasting and key events did not work (pasting is unavailable while the phone is locked, for example). Some apps show such text without saving it, so check that it was kept. If it was not, tell the owner that this step needs the phone unlocked."

// Batch runs steps in order on the phone in one round trip. Steps are passed to the server as they are.
func (s *Session) Batch(steps []map[string]any, display string) (Result, error) {
	var r settled
	err := s.Phone.CallInto("batch", map[string]any{"steps": steps, "display": disp(display)}, 180*time.Second, &r)
	if err != nil {
		return Result{}, err
	}
	var preface string
	if r.StoppedAt > 0 {
		var failed stepResult
		for _, st := range r.Steps {
			if !st.OK {
				failed = st
				break
			}
		}
		preface = fmt.Sprintf("Stopped at step %d of %d (%s): %s. Steps before it ran.", r.StoppedAt, len(steps), failed.Do, failed.Error)
	} else {
		preface = fmt.Sprintf("Ran %d steps.", len(steps))
	}
	for _, st := range r.Steps {
		if st.OK && (strings.HasPrefix(st.Do, "scroll") || st.Do == "swipe") {
			r.scrolled = true
		}
	}
	var notes []string
	for _, st := range r.Steps {
		if st.OK && st.Via == "tap" {
			notes = append(notes, fmt.Sprintf("step %d tapped the element's center", st.Step))
		}
		if st.OK && st.Via == "link" {
			notes = append(notes, fmt.Sprintf("step %d opened the link's address, as the phone is locked", st.Step))
		}
		if st.OK && st.Via == "web_action" {
			notes = append(notes, fmt.Sprintf("step %d went in without a touch, as the phone is locked, and web pages often ignore that", st.Step))
		}
	}
	// Several scrolls in a row are how an agent goes to the end of a page, and on a web page the elements read the
	// same wherever the view is: say where the scrolling stopped moving anything.
	for _, st := range r.Steps {
		if st.OK && strings.HasPrefix(st.Do, "scroll") && st.Moved != nil && !*st.Moved {
			notes = append(notes, fmt.Sprintf("the scroll of step %d moved nothing: the end was reached before it", st.Step))
			break
		}
	}
	if len(notes) > 0 {
		preface += " (" + strings.Join(notes, "; ") + ")"
	}
	for _, st := range r.Steps {
		if st.OK && st.TextVia == "set" {
			preface += fmt.Sprintf(" Step %d: %s", st.Step, setTextWarning)
			break
		}
	}
	return s.changed(&r, preface, false), nil
}

func (s *Session) Key(key, display string) (Result, error) {
	var r settled
	if err := s.Phone.CallInto("key", map[string]any{"key": key, "display": disp(display)}, 0, &r); err != nil {
		return Result{}, err
	}
	// These keys move a page, and a web page reads the same wherever its view is.
	switch strings.ToLower(key) {
	case "page_down", "page_up", "page_end", "page_top", "move_end", "move_home":
		r.scrolled = true
	}
	return s.changed(&r, fmt.Sprintf("Pressed %s.", key), false), nil
}

// Gesture performs tap, long_press, double_tap, swipe, drag, scroll, pinch_open or pinch_close.
func (s *Session) Gesture(kind string, a GestureArgs) (Result, error) {
	display := disp(a.Display)
	if a.FromScreenshot {
		k, ok := s.shotScale[display]
		if !ok {
			return Result{}, errors.New("fromScreenshot needs a screenshot first: call observe with screenshot: true")
		}
		scale := func(v *int) *int {
			if v == nil {
				return nil
			}
			n := int(math.Round(float64(*v) * k))
			return &n
		}
		a.X, a.Y, a.X2, a.Y2 = scale(a.X), scale(a.Y), scale(a.X2), scale(a.Y2)
	}
	var missing string
	need := func(v *int, name string) int {
		if v == nil {
			// An element stands in for the point.
			if (a.Ref != "" && (name == "x" || name == "y")) || (a.Ref2 != "" && (name == "x2" || name == "y2")) {
				return 0
			}
			if missing == "" {
				missing = name
			}
			return 0
		}
		return *v
	}
	var method string
	params := map[string]any{"display": display}
	switch kind {
	case "tap", "long_press":
		method = "tap"
		params["x"], params["y"] = need(a.X, "x"), need(a.Y, "y")
		params["holdMs"] = 40
		if kind == "long_press" {
			params["holdMs"] = 700
		}
	case "double_tap":
		method = "double_tap"
		params["x"], params["y"] = need(a.X, "x"), need(a.Y, "y")
	case "pinch_open", "pinch_close":
		method = "pinch"
		params["x"], params["y"] = need(a.X, "x"), need(a.Y, "y")
		params["direction"] = "in"
		if kind == "pinch_close" {
			params["direction"] = "out"
		}
	case "swipe", "drag":
		method = "swipe"
		if kind == "drag" {
			params["drag"] = true
		}
		params["x1"], params["y1"] = need(a.X, "x"), need(a.Y, "y")
		params["x2"], params["y2"] = need(a.X2, "x2"), need(a.Y2, "y2")
	case "scroll":
		method = "scroll"
		params["direction"] = "down"
		if a.Direction == "up" {
			params["direction"] = "up"
		}
	default:
		return Result{}, fmt.Errorf("unknown gesture %q", kind)
	}
	if missing != "" {
		return Result{}, fmt.Errorf("%s needs %s, or an element", kind, missing)
	}
	at := ""
	if a.X != nil && a.Y != nil {
		at = fmt.Sprintf(" at %d,%d", *a.X, *a.Y)
		if (kind == "swipe" || kind == "drag") && a.X2 != nil && a.Y2 != nil {
			at = fmt.Sprintf(" from %d,%d to %d,%d", *a.X, *a.Y, *a.X2, *a.Y2)
		}
	}
	for _, e := range []struct{ ref, key, word string }{{a.Ref, "ref", " from "}, {a.Ref2, "ref2", " to "}} {
		if e.ref == "" || kind == "scroll" {
			continue
		}
		n, err := screen.ParseRef(e.ref)
		if err != nil {
			return Result{}, err
		}
		if e.key == "ref" && a.X == nil {
			delete(params, "x")
			delete(params, "y")
			delete(params, "x1")
			delete(params, "y1")
			params["ref"] = n
			at = fmt.Sprintf(" on @e%d", n)
		}
		if e.key == "ref2" && a.X2 == nil {
			delete(params, "x2")
			delete(params, "y2")
			params["ref2"] = n
			at += fmt.Sprintf(" to @e%d", n)
		}
	}
	var r settled
	if err := s.Phone.CallInto(method, params, 0, &r); err != nil {
		return Result{}, err
	}
	if kind == "scroll" && r.Moved != nil && !*r.Moved {
		return s.changed(&r, fmt.Sprintf("Scrolled %s, but nothing moved (end of the list).", params["direction"]), false), nil
	}
	r.scrolled = kind == "scroll" || kind == "swipe"
	return s.changed(&r, fmt.Sprintf("Did %s%s.", kind, at), false), nil
}

// Wait waits until text appears, or disappears with gone. A timeoutMs of 0 means 10000.
func (s *Session) Wait(text string, gone bool, timeoutMs int, display string) (Result, error) {
	display = disp(display)
	if timeoutMs <= 0 {
		timeoutMs = 10_000
		if text == "" {
			timeoutMs = 1000
		}
	}
	var r settled
	r.Display = -1
	params := map[string]any{"text": text, "gone": gone, "timeoutMs": timeoutMs, "display": display}
	if err := s.Phone.CallInto("wait", params, time.Duration(timeoutMs+15_000)*time.Millisecond, &r); err != nil {
		return Result{}, err
	}
	if r.Display < 0 {
		r.Display = s.Phone.Hello.AgentDisplay
		if display == "main" {
			r.Display = 0
		} else if len(r.Windows) > 0 {
			r.Display = r.Windows[0].Display
		}
	}
	verb := "appeared"
	if gone {
		verb = "disappeared"
	}
	preface := fmt.Sprintf("%s %s after %d ms.", quote(text), verb, r.WaitedMs)
	if r.TimedOut {
		preface = fmt.Sprintf("%s has not %s after %d ms.", quote(text), verb, r.WaitedMs)
	}
	if text == "" {
		preface = fmt.Sprintf("Paused for %d ms.", r.WaitedMs)
	}
	// The wait itself is the settling, so the settle time of 0 is not worth showing.
	r.SettledMs = nil
	return s.changed(&r, preface, false), nil
}

func (s *Session) Apps() (Result, error) {
	var r struct {
		Apps []struct {
			Pkg   string `json:"pkg"`
			Label string `json:"label"`
		} `json:"apps"`
	}
	if err := s.Phone.CallInto("apps", nil, 0, &r); err != nil {
		return Result{}, err
	}
	sort.Slice(r.Apps, func(i, j int) bool {
		return strings.ToLower(r.Apps[i].Label) < strings.ToLower(r.Apps[j].Label)
	})
	lines := make([]string, len(r.Apps))
	for i, a := range r.Apps {
		lines[i] = fmt.Sprintf("%s (%s)", a.Label, a.Pkg)
	}
	return Result{Text: strings.Join(lines, "\n")}, nil
}

// Handoff moves the agent screen's current app to the owner's screen, for a step only the owner can do.
func (s *Session) Handoff() (Result, error) {
	var r struct {
		Package string `json:"package"`
	}
	if err := s.Phone.CallInto("handoff", nil, 0, &r); err != nil {
		return Result{}, err
	}
	delete(s.Last, s.Phone.Hello.AgentDisplay)
	return Result{Text: fmt.Sprintf("Moved %s to the owner's screen. Tell the owner what to do there and wait for them. To continue afterwards, open the app again: it comes back to the agent screen.", r.Package)}, nil
}

// Stop releases the agent screen, stops the phone-side server and reports whether nothing was left behind.
func (s *Session) Stop() bool {
	s.Phone.Call("shutdown", nil, 5*time.Second)
	s.Phone.Close()
	return s.Phone.WaitForCleanup(5 * time.Second)
}

// Leave ends this session's use of the phone. The phone-side server stops only when no other session is
// connected to it: an agent that finishes does not take the agent screen away from another that is still working.
func (s *Session) Leave() {
	var r struct {
		OK bool `json:"ok"`
	}
	err := s.Phone.CallInto("shutdown", map[string]any{"ifAlone": true}, 5*time.Second, &r)
	s.Phone.Close()
	if err == nil && r.OK {
		s.Phone.WaitForCleanup(5 * time.Second)
	}
}

// quote renders text the way JSON does, without escaping HTML characters.
func quote(text string) string {
	var b strings.Builder
	enc := json.NewEncoder(&b)
	enc.SetEscapeHTML(false)
	enc.Encode(text)
	return strings.TrimSuffix(b.String(), "\n")
}
