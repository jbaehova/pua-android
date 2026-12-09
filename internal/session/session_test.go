package session

import (
	"bufio"
	"encoding/base64"
	"encoding/json"
	"fmt"
	"net"
	"strings"
	"sync"
	"testing"

	"github.com/jbaehova/pua-android/internal/phone"
)

// fake is a phone-side server that answers each method with a canned result and records what it was asked.
type fake struct {
	mu      sync.Mutex
	answers map[string]string
	calls   []call
}

type call struct {
	method string
	params map[string]any
}

func newSession(t *testing.T, answers map[string]string) (*Session, *fake) {
	t.Helper()
	f := &fake{answers: answers}
	client, server := net.Pipe()
	t.Cleanup(func() { client.Close(); server.Close() })
	go func() {
		r := bufio.NewReader(server)
		for {
			line, err := r.ReadBytes('\n')
			if err != nil {
				return
			}
			var req struct {
				ID     int64          `json:"id"`
				Method string         `json:"method"`
				Params map[string]any `json:"params"`
			}
			if json.Unmarshal(line, &req) != nil {
				continue
			}
			f.mu.Lock()
			f.calls = append(f.calls, call{req.Method, req.Params})
			answer, ok := f.answers[req.Method]
			f.mu.Unlock()
			if !ok {
				answer = `{}`
			}
			// An answer that starts with "error:" is sent as an error: "error:CODE:MESSAGE".
			if rest, isErr := strings.CutPrefix(answer, "error:"); isErr {
				code, msg, _ := strings.Cut(rest, ":")
				b, _ := json.Marshal(map[string]string{"code": code, "message": msg})
				server.Write([]byte(`{"id":` + jsonInt(req.ID) + `,"error":` + string(b) + "}\n"))
				continue
			}
			server.Write([]byte(`{"id":` + jsonInt(req.ID) + `,"result":` + answer + "}\n"))
		}
	}()
	return New(phone.FromConn(client, phone.Hello{AgentDisplay: 7, Width: 1080, Height: 2340}), false), f
}

func jsonInt(i int64) string {
	b, _ := json.Marshal(i)
	return string(b)
}

func (f *fake) last(method string) map[string]any {
	f.mu.Lock()
	defer f.mu.Unlock()
	for i := len(f.calls) - 1; i >= 0; i-- {
		if f.calls[i].method == method {
			return f.calls[i].params
		}
	}
	return nil
}

func window(nodes string) string {
	return `{"display":7,"type":"app","pkg":"com.example.app","title":"Example","focused":true,"active":true,"nodes":[` + nodes + `]}`
}

const (
	nodeSave  = `{"ref":1,"depth":0,"role":"Button","text":"Save","flags":"c","x":10,"y":10,"w":5,"h":5}`
	nodeEmpty = `{"ref":2,"depth":0,"role":"EditText","hint":"Title","flags":"ce","x":10,"y":30,"w":5,"h":5}`
	nodeTyped = `{"ref":2,"depth":0,"role":"EditText","text":"우유","hint":"Title","flags":"cef","x":10,"y":30,"w":5,"h":5}`
)

func mustContain(t *testing.T, text string, parts ...string) {
	t.Helper()
	for _, p := range parts {
		if !strings.Contains(text, p) {
			t.Errorf("missing %q in:\n%s", p, text)
		}
	}
}

func TestObserveFormatsTheAgentScreen(t *testing.T) {
	s, f := newSession(t, map[string]string{"observe": `{"windows":[` + window(nodeSave+","+nodeEmpty) + `]}`})
	r, err := s.Observe("", false)
	if err != nil {
		t.Fatal(err)
	}
	mustContain(t, r.Text, "# agent screen: Example (com.example.app)", `@e1 button "Save"`, `@e2 input hint="Title"`)
	if got := f.last("observe")["display"]; got != "agent" {
		t.Errorf("display sent = %v, want agent", got)
	}
}

func TestObserveSaysWhenTheAgentScreenIsEmpty(t *testing.T) {
	s, _ := newSession(t, map[string]string{"observe": `{"windows":[]}`})
	r, _ := s.Observe("agent", false)
	mustContain(t, r.Text, "The agent screen is empty")
}

func TestObserveSaysWhenTheOwnerHasTheApp(t *testing.T) {
	s, _ := newSession(t, map[string]string{"observe": `{"windows":[],"withOwner":["com.android.chrome"]}`})
	r, _ := s.Observe("agent", false)
	mustContain(t, r.Text, "The agent screen is empty: com.android.chrome is on the owner's screen now", "can take it away from them")
}

func TestActAnswersWithOnlyWhatChanged(t *testing.T) {
	s, f := newSession(t, map[string]string{
		"observe": `{"windows":[` + window(nodeSave+","+nodeEmpty) + `]}`,
		"act":     `{"windows":[` + window(nodeSave+","+nodeTyped) + `],"display":7,"settledMs":120,"ref":2,"via":"accessibility","textVia":"paste"}`,
	})
	if _, err := s.Observe("", false); err != nil {
		t.Fatal(err)
	}
	r, err := s.Act(Target{Ref: "@e2"}, "type", "우유", "")
	if err != nil {
		t.Fatal(err)
	}
	mustContain(t, r.Text, `Did type "우유" into @e2. (settled in 120 ms)`, `~ @e2 input "우유"`)
	if strings.Contains(r.Text, `@e1 button "Save"`) {
		t.Errorf("an unchanged element was repeated:\n%s", r.Text)
	}
	if strings.Contains(r.Text, "Warning") {
		t.Errorf("pasted text must not carry the direct-set warning:\n%s", r.Text)
	}
	p := f.last("act")
	if p["ref"] != float64(2) || p["action"] != "type" || p["text"] != "우유" {
		t.Errorf("act params = %v", p)
	}
}

func TestActWarnsWhenTextWasOnlySetDirectly(t *testing.T) {
	s, _ := newSession(t, map[string]string{
		"act": `{"windows":[` + window(nodeTyped) + `],"display":7,"settledMs":90,"ref":2,"textVia":"set"}`,
	})
	r, err := s.Act(Target{Label: "Title"}, "set_text", "우유", "")
	if err != nil {
		t.Fatal(err)
	}
	mustContain(t, r.Text, "Warning: the text was set directly", "check that it was kept")
}

func TestActTypesIntoTheFocusedFieldWithoutATarget(t *testing.T) {
	s, f := newSession(t, map[string]string{"act": `{"windows":[],"display":7,"ref":2}`})
	if _, err := s.Act(Target{}, "type", "x", ""); err != nil {
		t.Fatal(err)
	}
	p := f.last("act")
	if _, has := p["ref"]; has {
		t.Errorf("no ref should be sent: %v", p)
	}
	if _, err := s.Act(Target{}, "tap", "", ""); err == nil {
		t.Error("tap without a target must fail")
	}
}

func TestBatchReportsWhereItStopped(t *testing.T) {
	s, _ := newSession(t, map[string]string{
		"batch": `{"windows":[` + window(nodeSave) + `],"display":7,"settledMs":300,"stoppedAt":2,"steps":[` +
			`{"step":1,"do":"tap","ok":true},{"step":2,"do":"tap","ok":false,"error":"nothing labeled \"Go\" is on screen"}]}`,
	})
	steps := []map[string]any{{"do": "tap", "ref": "@e1"}, {"do": "tap", "label": "Go"}, {"do": "press", "key": "back"}}
	r, err := s.Batch(steps, "")
	if err != nil {
		t.Fatal(err)
	}
	mustContain(t, r.Text, `Stopped at step 2 of 3 (tap): nothing labeled "Go" is on screen. Steps before it ran.`)
}

func TestBatchSaysWhereScrollingReachedTheEnd(t *testing.T) {
	s, _ := newSession(t, map[string]string{
		"batch": `{"windows":[` + window(nodeSave) + `],"display":7,"settledMs":300,"steps":[` +
			`{"step":1,"do":"scroll","ok":true,"moved":true},{"step":2,"do":"scroll","ok":true,"moved":false},{"step":3,"do":"scroll","ok":true,"moved":false}]}`,
	})
	down := map[string]any{"do": "scroll", "direction": "down"}
	r, err := s.Batch([]map[string]any{down, down, down}, "")
	if err != nil {
		t.Fatal(err)
	}
	mustContain(t, r.Text, "Ran 3 steps. (the scroll of step 2 moved nothing: the end was reached before it)")
}

// Lists recycle their row views, so a ref seen on the first screen can carry another row after a scroll.
// Reading several screens must still show the new rows.
func TestObservePagesKeepsRecycledRows(t *testing.T) {
	row := func(ref int, text string) string {
		b, _ := json.Marshal(map[string]any{"ref": ref, "depth": 1, "role": "TextView", "text": text, "x": 1, "y": 1, "w": 1, "h": 1})
		return string(b)
	}
	first := `"windows":[` + window(row(10, "Connections")+","+row(11, "Display")) + `]`
	page := `{"windows":[` + window(row(11, "Display")+","+row(10, "About phone")) + `]}`
	s, f := newSession(t, map[string]string{
		"observe": `{` + first + `,"pages":[` + page + `],"reachedEnd":true,"final":{` + first + `}}`,
	})
	r, err := s.ObservePages("", 3)
	if err != nil {
		t.Fatal(err)
	}
	mustContain(t, r.Text, `"Connections"`, "--- scrolled down (1) ---", `"About phone"`, "(end of the screen's content)", "back where it started")
	if strings.Count(r.Text, `"Display"`) != 1 {
		t.Errorf("a row that was already shown was repeated:\n%s", r.Text)
	}
	if f.last("observe")["more"] != float64(3) {
		t.Errorf("observe params = %v", f.last("observe"))
	}
}

func TestGestureScalesScreenshotCoordinates(t *testing.T) {
	jpeg := base64.StdEncoding.EncodeToString([]byte("not really a jpeg"))
	s, f := newSession(t, map[string]string{
		"screenshot": `{"jpeg":"` + jpeg + `","width":720,"height":1560,"screenWidth":1080,"screenHeight":2340}`,
		"tap":        `{"windows":[],"display":7}`,
	})
	x, y := 100, 200
	if _, err := s.Gesture("tap", GestureArgs{X: &x, Y: &y, FromScreenshot: true}); err == nil {
		t.Error("fromScreenshot without a screenshot must fail")
	}
	if _, err := s.Screenshot(""); err != nil {
		t.Fatal(err)
	}
	if _, err := s.Gesture("tap", GestureArgs{X: &x, Y: &y, FromScreenshot: true}); err != nil {
		t.Fatal(err)
	}
	p := f.last("tap")
	if p["x"] != float64(150) || p["y"] != float64(300) {
		t.Errorf("tap went to %v,%v, want 150,300", p["x"], p["y"])
	}
	if _, err := s.Gesture("swipe", GestureArgs{X: &x, Y: &y}); err == nil || !strings.Contains(err.Error(), "x2") {
		t.Errorf("swipe without x2: err = %v", err)
	}
}

func TestActSaysHowAWebElementWasPressedOnALockedPhone(t *testing.T) {
	s, _ := newSession(t, map[string]string{"act": `{"windows":[` + window(nodeSave) + `],"display":7,"settledMs":500,"ref":1,"via":"link"}`})
	r, _ := s.Act(Target{Ref: "@e1"}, "tap", "", "")
	mustContain(t, r.Text, "the link's address was opened instead of touching it")

	s2, _ := newSession(t, map[string]string{"act": `{"windows":[` + window(nodeSave) + `],"display":7,"settledMs":300,"ref":1,"via":"web_action"}`})
	r2, _ := s2.Act(Target{Ref: "@e1"}, "tap", "", "")
	mustContain(t, r2.Text, "Warning: the phone is locked", "needs the phone unlocked")
}

func TestGestureTakesElementsInsteadOfCoordinates(t *testing.T) {
	s, f := newSession(t, map[string]string{"swipe": `{"windows":[` + window(nodeSave) + `],"display":7,"settledMs":300}`})
	r, err := s.Gesture("drag", GestureArgs{Ref: "@e117", Ref2: "@e114"})
	if err != nil {
		t.Fatal(err)
	}
	mustContain(t, r.Text, "Did drag on @e117 to @e114.")
	p := f.last("swipe")
	if p["ref"] != float64(117) || p["ref2"] != float64(114) || p["drag"] != true {
		t.Errorf("swipe params = %v", p)
	}
	for _, k := range []string{"x", "y", "x1", "y1", "x2", "y2"} {
		if _, has := p[k]; has {
			t.Errorf("swipe params carry %s although elements were named: %v", k, p)
		}
	}
	if _, err := s.Gesture("drag", GestureArgs{Ref: "@e117"}); err == nil || !strings.Contains(err.Error(), "x2") {
		t.Errorf("drag without an end: err = %v", err)
	}
}

func TestScreenshotDoesNotRepeatAnUnchangedList(t *testing.T) {
	same := `{"windows":[` + window(nodeSave) + `]}`
	s, _ := newSession(t, map[string]string{"observe": same, "screenshot": `{"display":7,"jpeg":"/9j/","width":720,"height":1560,"screenWidth":1080,"screenHeight":2340}`})
	first, err := s.Observe("", true)
	if err != nil {
		t.Fatal(err)
	}
	mustContain(t, first.Text, `@e1 button "Save"`, "Screenshot 720x1560")
	second, err := s.Observe("", true)
	if err != nil {
		t.Fatal(err)
	}
	mustContain(t, second.Text, "The elements are as last shown", "Screenshot 720x1560")
	if strings.Contains(second.Text, `button "Save"`) {
		t.Errorf("the unchanged list was repeated: %s", second.Text)
	}
	// Without a screenshot the list always comes in full.
	third, _ := s.Observe("", false)
	mustContain(t, third.Text, `@e1 button "Save"`)
}

func TestScrollOfAnElementSaysWhenNothingMoved(t *testing.T) {
	s, _ := newSession(t, map[string]string{"act": `{"windows":[` + window(nodeSave) + `],"display":7,"settledMs":300,"ref":1,"moved":false}`})
	r, err := s.Act(Target{Ref: "@e1"}, "scroll_down", "", "")
	if err != nil {
		t.Fatal(err)
	}
	mustContain(t, r.Text, "Tried scroll_down on @e1, but nothing moved")
}

func TestScrollWithoutATargetScrollsTheScreen(t *testing.T) {
	s, f := newSession(t, map[string]string{"scroll": `{"windows":[` + window(nodeSave) + `],"display":7,"settledMs":300,"moved":true}`})
	if _, err := s.Act(Target{}, "scroll_up", "", ""); err != nil {
		t.Fatal(err)
	}
	if p := f.last("scroll"); p["direction"] != "up" {
		t.Errorf("scroll params = %v", p)
	}
	if _, err := s.Act(Target{}, "tap", "", ""); err == nil {
		t.Error("a tap without a target was accepted")
	}
}

func TestAStaleRefComesWithTheScreenAsItIsNow(t *testing.T) {
	s, _ := newSession(t, map[string]string{
		"act":     "error:stale_ref:@e9 is no longer on screen",
		"observe": `{"windows":[` + window(nodeSave) + `]}`,
	})
	_, err := s.Act(Target{Ref: "@e9"}, "tap", "", "")
	if err == nil {
		t.Fatal("a stale ref was accepted")
	}
	mustContain(t, err.Error(), "@e9 is no longer on screen. The screen now:", `@e1 button "Save"`)

	// Other errors stay as they are: the screen would not help with them.
	s2, f2 := newSession(t, map[string]string{"act": "error:needs_owner:this looks like a payment"})
	_, err = s2.Act(Target{Ref: "@e9"}, "tap", "", "")
	if err == nil || strings.Contains(err.Error(), "The screen now") {
		t.Errorf("err = %v", err)
	}
	if f2.last("observe") != nil {
		t.Error("the screen was read for an error it does not help with")
	}
}

func TestAnswerSaysWhenThePhoneHadToBeWoken(t *testing.T) {
	s, _ := newSession(t, map[string]string{"open": `{"windows":[` + window(nodeSave) + `],"display":7,"settledMs":400,"wokePhone":true}`})
	r, _ := s.Open("Example", "")
	mustContain(t, r.Text, "The phone was asleep, so its screen was turned on", "It stays locked", "Opened Example")
}

func TestWaitSaysWhetherTheTextCame(t *testing.T) {
	s, _ := newSession(t, map[string]string{"wait": `{"windows":[],"display":7,"timedOut":true,"waitedMs":3050}`})
	r, err := s.Wait("Saved", false, 3000, "")
	if err != nil {
		t.Fatal(err)
	}
	mustContain(t, r.Text, `"Saved" has not appeared after 3050 ms.`)
}

func TestScrollSaysItMovedWhenTheListDidNotChange(t *testing.T) {
	same := `{"windows":[` + window(nodeSave) + `],"display":7,"settledMs":300,"moved":true}`
	s, _ := newSession(t, map[string]string{"observe": `{"windows":[` + window(nodeSave) + `]}`, "scroll": same})
	if _, err := s.Observe("", false); err != nil {
		t.Fatal(err)
	}
	r, err := s.Gesture("scroll", GestureArgs{Direction: "down"})
	if err != nil {
		t.Fatal(err)
	}
	mustContain(t, r.Text, "(scrolled, and the elements read the same as before")
	if strings.Contains(r.Text, "(no visible change)") {
		t.Errorf("a scroll that moved was reported as no change: %s", r.Text)
	}
}

func TestWaitWithoutTextIsAPause(t *testing.T) {
	s, f := newSession(t, map[string]string{"wait": `{"windows":[],"display":7,"paused":true,"waitedMs":2000}`})
	r, err := s.Wait("", false, 2000, "")
	if err != nil {
		t.Fatal(err)
	}
	mustContain(t, r.Text, "Paused for 2000 ms.")
	if p := f.last("wait"); p["text"] != "" || p["timeoutMs"] != float64(2000) {
		t.Errorf("wait params = %v", p)
	}
}

func TestActSaysWhenTheScreenKeepsUpdating(t *testing.T) {
	s, _ := newSession(t, map[string]string{"act": `{"windows":[` + window(nodeSave) + `],"display":7,"settledMs":710,"stillChanging":true,"ref":1}`})
	r, err := s.Act(Target{Ref: "@e1"}, "tap", "", "")
	if err != nil {
		t.Fatal(err)
	}
	mustContain(t, r.Text, "(read after 710 ms; the screen keeps updating)")
	if strings.Contains(r.Text, "settled in") {
		t.Errorf("a screen that keeps updating was called settled: %s", r.Text)
	}
}

func TestOpenFallsBackToSettingsForAnUnknownPage(t *testing.T) {
	s, _ := newSession(t, map[string]string{"open": `{"windows":[` + window(nodeSave) + `],"display":7,"settledMs":400,"unknownSettingsPage":"settings:display, settings:wifi"}`})
	r, _ := s.Open("settings:fonts", "")
	mustContain(t, r.Text, "There is no direct page settings:fonts", "Settings was opened on the agent screen", "Direct pages: settings:display, settings:wifi.")
}

func TestOpenTellsAboutBorrowedTasksAndRefusals(t *testing.T) {
	s, _ := newSession(t, map[string]string{"open": `{"windows":[` + window(nodeSave) + `],"display":7,"settledMs":400,"movedFromMainScreen":true}`})
	r, _ := s.Open("Example", "")
	mustContain(t, r.Text, "Opened Example on the agent screen.", "moved from the owner's screen", `@e1 button "Save"`)

	s2, _ := newSession(t, map[string]string{"open": `{"windows":[],"display":7,"openedOnMain":true}`})
	r2, _ := s2.Open("Stubborn", "")
	mustContain(t, r2.Text, "Stubborn did not open on the agent screen", `display "main"`)
}

func TestObserveLeavesOutTheScreenshotOfABlockedApp(t *testing.T) {
	s, _ := newSession(t, map[string]string{
		"observe":    `{"windows":[` + window(nodeSave) + `]}`,
		"screenshot": `error:blocked_app:com.example.bank is on that screen and is blocked for agents, so no screenshot is taken`,
	})
	r, err := s.Observe("main", true)
	if err != nil {
		t.Fatalf("a read with a screenshot that is refused must still be a read: %v", err)
	}
	if r.Image != nil {
		t.Error("an image came back")
	}
	mustContain(t, r.Text, `"Save"`, "(No screenshot: com.example.bank is on that screen and is blocked for agents, so no screenshot is taken.)")
}

func TestObservePagesReadsOnWhenTheViewHoldsMoreThanOneRead(t *testing.T) {
	// A page at its end, with a table in view that is longer than one read lists: nothing scrolls any more.
	var nodes []string
	nodes = append(nodes, `{"ref":1,"depth":0,"role":"WebView","flags":"s","x":540,"y":1000,"w":1080,"h":2000}`)
	for i := 0; i < 30; i++ {
		text := fmt.Sprintf("cell %02d ", i) + strings.Repeat("x", 990)
		b, _ := json.Marshal(map[string]any{"ref": 10 + i, "depth": 1, "role": "TextView", "text": text, "web": true, "brk": true, "x": 500, "y": 100 + i*50, "w": 900, "h": 40})
		nodes = append(nodes, string(b))
	}
	screenJSON := `"windows":[` + window(strings.Join(nodes, ",")) + `]`
	s, _ := newSession(t, map[string]string{
		"observe": `{` + screenJSON + `,"pages":[],"reachedEnd":true}`,
	})
	r, err := s.ObservePages("", 2)
	if err != nil {
		t.Fatal(err)
	}
	mustContain(t, r.Text, "cell 00 ", "--- the same view, read on (1) ---", "--- the same view, read on (2) ---", "cell 29 ", "(end of the screen's content)")
	if strings.Count(r.Text, "cell 05 ") != 1 {
		t.Errorf("a cell that was already listed was listed again")
	}
}
