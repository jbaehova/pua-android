package mcpserver

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"os"
	"os/exec"
	"reflect"
	"regexp"
	"strings"
	"testing"
	"time"

	"github.com/modelcontextprotocol/go-sdk/mcp"

	"github.com/jbaehova/pua-android/internal/adb"
	"github.com/jbaehova/pua-android/internal/phone"
	"github.com/jbaehova/pua-android/internal/session"
)

// fakeSession records calls and answers from a queue of errors, so tests need no phone.
type fakeSession struct {
	calls   []string
	errs    []error
	image   []byte
	stopped int
	gesture session.GestureArgs
	steps   []map[string]any
}

func (f *fakeSession) answer(call string) (session.Result, error) {
	f.calls = append(f.calls, call)
	if len(f.errs) > 0 {
		err := f.errs[0]
		f.errs = f.errs[1:]
		if err != nil {
			return session.Result{}, err
		}
	}
	return session.Result{Text: "ok " + call, Image: f.image}, nil
}

func (f *fakeSession) Observe(display string, screenshot bool) (session.Result, error) {
	if screenshot {
		return f.answer("observe " + display + " screenshot")
	}
	return f.answer("observe " + display)
}
func (f *fakeSession) WithScreenshot(r session.Result, display string) (session.Result, error) {
	_, err := f.answer("screenshot " + display)
	r.Image = []byte("test image")
	return r, err
}
func (f *fakeSession) ObservePages(display string, more int) (session.Result, error) {
	return f.answer("observe pages")
}
func (f *fakeSession) Open(app, display string) (session.Result, error) {
	return f.answer("open " + app + " " + display)
}
func (f *fakeSession) Act(t session.Target, action, text, display string) (session.Result, error) {
	return f.answer(strings.Join([]string{"act", t.Ref, t.Label, action, text, display}, "|"))
}
func (f *fakeSession) Batch(steps []map[string]any, display string) (session.Result, error) {
	f.steps = steps
	return f.answer("batch " + display)
}
func (f *fakeSession) Key(key, display string) (session.Result, error) {
	return f.answer("key " + key + " " + display)
}
func (f *fakeSession) Gesture(kind string, a session.GestureArgs) (session.Result, error) {
	f.gesture = a
	return f.answer("gesture " + kind)
}
func (f *fakeSession) Wait(text string, gone bool, timeoutMs int, display string) (session.Result, error) {
	return f.answer("wait " + text + " " + display)
}
func (f *fakeSession) Apps() (session.Result, error)    { return f.answer("apps") }
func (f *fakeSession) Handoff() (session.Result, error) { return f.answer("handoff") }
func (f *fakeSession) Leave()                           { f.stopped++ }

// harness connects a client to the server over the SDK's in-memory transport.
type harness struct {
	h        *handler
	cs       *mcp.ClientSession
	sessions []*fakeSession
	connects int
	closes   int
	// next configures the fake session of the next connect.
	next       func(*fakeSession)
	connectErr error
}

func newHarness(t *testing.T) *harness {
	t.Helper()
	hn := &harness{}
	hn.h = &handler{connect: func() (phoneSession, func(), error) {
		hn.connects++
		if hn.connectErr != nil {
			return nil, nil, hn.connectErr
		}
		f := &fakeSession{}
		if hn.next != nil {
			hn.next(f)
			hn.next = nil
		}
		hn.sessions = append(hn.sessions, f)
		return f, func() { hn.closes++ }, nil
	}}
	ctx := context.Background()
	serverSide, clientSide := mcp.NewInMemoryTransports()
	ss, err := newServer(hn.h).Connect(ctx, serverSide, nil)
	if err != nil {
		t.Fatal(err)
	}
	cs, err := mcp.NewClient(&mcp.Implementation{Name: "test", Version: "0"}, nil).Connect(ctx, clientSide, nil)
	if err != nil {
		t.Fatal(err)
	}
	hn.cs = cs
	t.Cleanup(func() {
		cs.Close()
		ss.Wait()
	})
	return hn
}

func (hn *harness) call(t *testing.T, name string, args any) *mcp.CallToolResult {
	t.Helper()
	res, err := hn.cs.CallTool(context.Background(), &mcp.CallToolParams{Name: name, Arguments: args})
	if err != nil {
		t.Fatalf("%s: protocol error: %v", name, err)
	}
	return res
}

func text(t *testing.T, res *mcp.CallToolResult) string {
	t.Helper()
	if len(res.Content) == 0 {
		t.Fatal("no content")
	}
	tc, ok := res.Content[0].(*mcp.TextContent)
	if !ok {
		t.Fatalf("first content is %T, want text", res.Content[0])
	}
	return tc.Text
}

func TestAdvertisedSettingsPagesMatchPhoneCatalog(t *testing.T) {
	source, err := os.ReadFile("../../server/src/dev/pua/server/Targets.java")
	if err != nil {
		t.Fatal(err)
	}
	_, table, found := strings.Cut(string(source), "String[][] SETTINGS_PAGES = {")
	if !found {
		t.Fatal("settings page table not found in Targets.java")
	}
	table, _, _ = strings.Cut(table, "};")
	var names []string
	for _, row := range regexp.MustCompile(`\{\s*"([^"]+)"\s*,`).FindAllStringSubmatch(table, -1) {
		names = append(names, row[1])
	}
	if got := strings.Join(names, ", "); got != settingsPageNames {
		t.Fatalf("open advertises %q, phone catalog has %q", settingsPageNames, got)
	}
}

func TestListTools(t *testing.T) {
	hn := newHarness(t)
	res, err := hn.cs.ListTools(context.Background(), nil)
	if err != nil {
		t.Fatal(err)
	}
	want := []string{"observe", "open", "act", "batch", "press", "gesture", "wait", "handoff", "apps"}
	var got []string
	size := 0
	for _, tool := range res.Tools {
		got = append(got, tool.Name)
		if tool.Description == "" {
			t.Errorf("%s has no description", tool.Name)
		}
		schema, ok := tool.InputSchema.(map[string]any)
		if !ok {
			t.Errorf("%s: input schema is %T, want a JSON object", tool.Name, tool.InputSchema)
			continue
		}
		if schema["type"] != "object" {
			t.Errorf("%s: input schema type is %v, want object", tool.Name, schema["type"])
		}
		props, ok := schema["properties"].(map[string]any)
		if !ok {
			t.Errorf("%s: input schema has no properties object", tool.Name)
		}
		if tool.Name != "apps" && tool.Name != "handoff" {
			if _, ok := props["display"]; !ok {
				t.Errorf("%s: no display parameter", tool.Name)
			}
		}
		b, err := json.Marshal(tool)
		if err != nil {
			t.Fatal(err)
		}
		size += len(b)
	}
	// The SDK lists tools sorted by name.
	sortedWant := []string{"act", "apps", "batch", "gesture", "handoff", "observe", "open", "press", "wait"}
	if !reflect.DeepEqual(got, want) && !reflect.DeepEqual(got, sortedWant) {
		t.Errorf("tools = %v, want %v", got, want)
	}
	t.Logf("tool definitions: %d tools, %d characters of JSON", len(res.Tools), size)
	// Every model call carries these definitions. The project's limit is 12,000 characters.
	if size > 6500 {
		t.Errorf("tool definitions grew to %d characters", size)
	}
	if got := hn.cs.InitializeResult(); got.Instructions != instructions || got.ServerInfo.Name != "pua-android" {
		t.Errorf("initialize result: instructions or server name are wrong: %+v", got.ServerInfo)
	}
	if hn.connects != 0 {
		t.Errorf("listing tools connected to the phone %d times, want 0", hn.connects)
	}
}

func TestToolSchemasAreValidJSON(t *testing.T) {
	for _, tool := range tools() {
		var schema struct {
			Type       string                     `json:"type"`
			Properties map[string]json.RawMessage `json:"properties"`
			Required   []string                   `json:"required"`
		}
		if err := json.Unmarshal(tool.schema, &schema); err != nil {
			t.Errorf("%s: schema is not valid JSON: %v", tool.name, err)
			continue
		}
		if schema.Type != "object" || schema.Properties == nil {
			t.Errorf("%s: schema is not an object schema", tool.name)
		}
		for _, r := range schema.Required {
			if _, ok := schema.Properties[r]; !ok {
				t.Errorf("%s: required parameter %s is not a property", tool.name, r)
			}
		}
	}
}

func TestCalls(t *testing.T) {
	hn := newHarness(t)
	tests := []struct {
		tool string
		args any
		want string
	}{
		{"observe", nil, "ok observe agent"},
		{"observe", map[string]any{"display": "main", "screenshot": true}, "ok observe main screenshot"},
		{"open", map[string]any{"app": "카카오톡"}, "ok open 카카오톡 agent"},
		{"act", map[string]any{"ref": "@e12", "action": "tap"}, "ok act|@e12||tap||agent"},
		{"act", map[string]any{"label": "저장", "action": "type", "text": "장보기 목록", "display": "main"}, "ok act||저장|type|장보기 목록|main"},
		{"press", map[string]any{"key": "back"}, "ok key back agent"},
		{"wait", map[string]any{"text": "완료", "timeoutMs": 2000}, "ok wait 완료 agent"},
		{"apps", map[string]any{}, "ok apps"},
	}
	for _, tt := range tests {
		res := hn.call(t, tt.tool, tt.args)
		if got := text(t, res); got != tt.want || res.IsError {
			t.Errorf("%s(%v) = %q (error %v), want %q", tt.tool, tt.args, got, res.IsError, tt.want)
		}
	}
	if hn.connects != 1 {
		t.Errorf("connected %d times, want once for all calls", hn.connects)
	}
}

func TestGestureArguments(t *testing.T) {
	hn := newHarness(t)
	res := hn.call(t, "gesture", map[string]any{"type": "swipe", "x": 540, "y": 1800.4, "x2": 540.0, "y2": 600, "fromScreenshot": true})
	if res.IsError {
		t.Fatal(text(t, res))
	}
	g := hn.sessions[0].gesture
	if g.X == nil || *g.X != 540 || g.Y == nil || *g.Y != 1800 || g.X2 == nil || *g.X2 != 540 || g.Y2 == nil || *g.Y2 != 600 {
		t.Errorf("coordinates were not passed on as integers: %+v", g)
	}
	if !g.FromScreenshot || g.Display != "agent" {
		t.Errorf("fromScreenshot or display lost: %+v", g)
	}
	hn.call(t, "gesture", map[string]any{"type": "scroll", "direction": "up"})
	g = hn.sessions[0].gesture
	if g.X != nil || g.Y != nil || g.Direction != "up" {
		t.Errorf("scroll: missing coordinates must stay nil: %+v", g)
	}
}

func TestBatchPassesKnownStepFieldsOnly(t *testing.T) {
	hn := newHarness(t)
	res := hn.call(t, "batch", map[string]any{"steps": []map[string]any{
		{"do": "type", "label": "제목", "text": "장보기 목록", "method": "set", "display": "main"},
		{"do": "tap_xy", "x": 10, "y": 20},
	}})
	if res.IsError {
		t.Fatal(text(t, res))
	}
	steps := hn.sessions[0].steps
	if len(steps) != 2 {
		t.Fatalf("got %d steps, want 2", len(steps))
	}
	if _, ok := steps[0]["method"]; ok {
		t.Error("a step field that is not in the schema reached the phone")
	}
	if _, ok := steps[0]["display"]; ok {
		t.Error("a per-step display reached the phone")
	}
	if steps[0]["text"] != "장보기 목록" || steps[0]["label"] != "제목" || steps[1]["x"] != float64(10) {
		t.Errorf("step fields were lost: %v", steps)
	}
}

func TestInvalidArguments(t *testing.T) {
	hn := newHarness(t)
	tests := []struct {
		tool string
		args any
		want string
	}{
		{"open", map[string]any{}, "app is required"},
		{"act", map[string]any{"ref": "@e1"}, "action is required"},
		{"act", map[string]any{"ref": "@e1", "action": "smash"}, "action must be one of"},
		{"observe", map[string]any{"display": "tv"}, `display must be "agent" or "main"`},
		{"press", map[string]any{}, "key is required"},
		{"gesture", map[string]any{"type": "wave"}, "type must be one of"},
		{"gesture", map[string]any{"type": "tap", "x": "left"}, "invalid arguments"},
		{"wait", map[string]any{}, "give text to wait for"},
		{"batch", map[string]any{"steps": []any{}}, "steps is required"},
		{"batch", map[string]any{"steps": []map[string]any{{"ref": "@e1"}}}, "step 1: do is required"},
		{"batch", map[string]any{"steps": make([]map[string]any, 31)}, "at most 30 steps"},
	}
	for _, tt := range tests {
		res := hn.call(t, tt.tool, tt.args)
		if got := text(t, res); !res.IsError || !strings.Contains(got, tt.want) {
			t.Errorf("%s(%v) = %q (error %v), want an error containing %q", tt.tool, tt.args, got, res.IsError, tt.want)
		}
	}
	if hn.connects != 0 {
		t.Errorf("invalid calls connected to the phone %d times, want 0", hn.connects)
	}
}

func TestScreenshotIsAnImageBlock(t *testing.T) {
	hn := newHarness(t)
	jpeg := []byte{0xff, 0xd8, 0xff, 0xe0, 1, 2, 3}
	hn.next = func(f *fakeSession) { f.image = jpeg }
	res := hn.call(t, "observe", map[string]any{"screenshot": true})
	if len(res.Content) != 2 {
		t.Fatalf("got %d content blocks, want text and image", len(res.Content))
	}
	img, ok := res.Content[1].(*mcp.ImageContent)
	if !ok {
		t.Fatalf("second content is %T, want image", res.Content[1])
	}
	if img.MIMEType != "image/jpeg" || !reflect.DeepEqual(img.Data, jpeg) {
		t.Errorf("image = %s %v, want image/jpeg %v", img.MIMEType, img.Data, jpeg)
	}
}

func TestErrorsCarryHints(t *testing.T) {
	hn := newHarness(t)
	hn.next = func(f *fakeSession) {
		f.errs = []error{
			&phone.Error{Code: "needs_owner", Message: "this is a password field. Ask the owner to type it"},
			&phone.Error{Code: "ui_automation_busy", Message: "another tool is using UI automation on the phone", Hint: "Stop other phone tools first"},
			&adb.Error{Msg: "no phone is connected", Hint: "Plug the phone in"},
			errors.New("act needs a ref or a label"),
		}
	}
	want := []string{
		"this is a password field. Ask the owner to type it",
		"another tool is using UI automation on the phone\nFix: Stop other phone tools first",
		"no phone is connected\nFix: Plug the phone in",
		"act needs a ref or a label",
	}
	for _, w := range want {
		res := hn.call(t, "observe", nil)
		if got := text(t, res); !res.IsError || got != w {
			t.Errorf("got %q (error %v), want error %q", got, res.IsError, w)
		}
	}
	if hn.connects != 1 {
		t.Errorf("ordinary errors reconnected: %d connects, want 1", hn.connects)
	}
}

func TestConnectErrorIsAToolError(t *testing.T) {
	hn := newHarness(t)
	hn.connectErr = &adb.Error{Msg: "no phone is connected", Hint: "Plug the phone in with USB debugging on"}
	res := hn.call(t, "observe", nil)
	if got := text(t, res); !res.IsError || got != "no phone is connected\nFix: Plug the phone in with USB debugging on" {
		t.Errorf("got %q (error %v)", got, res.IsError)
	}
	hn.connectErr = nil
	if res := hn.call(t, "observe", nil); res.IsError {
		t.Errorf("the call after a failed connect did not connect again: %s", text(t, res))
	}
}

func TestReconnectsOnceWhenDisconnected(t *testing.T) {
	disconnected := &phone.Error{Code: "disconnected", Message: "the phone connection closed"}

	hn := newHarness(t)
	hn.next = func(f *fakeSession) { f.errs = []error{nil, disconnected} }
	hn.call(t, "observe", nil)
	res := hn.call(t, "open", map[string]any{"app": "Clock"})
	if got := text(t, res); res.IsError || got != reconnected+"ok open Clock agent" {
		t.Errorf("after a dropped connection got %q (error %v)", got, res.IsError)
	}
	if hn.connects != 2 || hn.closes != 1 || len(hn.sessions) != 2 {
		t.Errorf("connects=%d closes=%d sessions=%d, want 2, 1, 2", hn.connects, hn.closes, len(hn.sessions))
	}
	if got := hn.sessions[1].calls; !reflect.DeepEqual(got, []string{"open Clock agent"}) {
		t.Errorf("the retry ran %v on the new session", got)
	}

	// Another phone-side server answers after the drop: its refs are not the ones the agent holds, so the call
	// is not run again on it.
	hn = newHarness(t)
	hn.next = func(f *fakeSession) { f.errs = []error{nil, disconnected} }
	hn.h.started = func() int64 { return int64(hn.connects) }
	hn.call(t, "observe", nil)
	res = hn.call(t, "act", map[string]any{"action": "tap", "ref": "@e5"})
	if got := text(t, res); !res.IsError || got != restarted {
		t.Errorf("after the phone side started anew got %q (error %v)", got, res.IsError)
	}
	if got := hn.sessions[1].calls; len(got) != 0 {
		t.Errorf("the call was run again on the new server: %v", got)
	}

	// A second drop right after reconnecting is reported, not retried forever.
	hn = newHarness(t)
	hn.next = func(f *fakeSession) { f.errs = []error{disconnected} }
	first := true
	hn.h.connect = func(inner func() (phoneSession, func(), error)) func() (phoneSession, func(), error) {
		return func() (phoneSession, func(), error) {
			if !first {
				hn.next = func(f *fakeSession) { f.errs = []error{disconnected} }
			}
			first = false
			return inner()
		}
	}(hn.h.connect)
	res = hn.call(t, "observe", nil)
	if got := text(t, res); !res.IsError || got != "the phone connection closed" {
		t.Errorf("two drops in a row gave %q (error %v)", got, res.IsError)
	}
	if hn.connects != 2 {
		t.Errorf("connects=%d, want 2", hn.connects)
	}
}

func TestStopReleasesTheSession(t *testing.T) {
	hn := newHarness(t)
	hn.h.stop() // No session yet: nothing to stop and no connect.
	if hn.connects != 0 {
		t.Errorf("stop connected to the phone")
	}
	hn.call(t, "observe", nil)
	hn.h.stop()
	hn.h.stop()
	if got := hn.sessions[0].stopped; got != 1 {
		t.Errorf("session stopped %d times, want 1", got)
	}
}

func TestRunStopsWhenContextIsCancelled(t *testing.T) {
	ctx, cancel := context.WithCancel(context.Background())
	hn := &harness{}
	h := &handler{connect: func() (phoneSession, func(), error) {
		f := &fakeSession{}
		hn.sessions = append(hn.sessions, f)
		return f, func() {}, nil
	}}
	serverSide, clientSide := mcp.NewInMemoryTransports()
	done := make(chan error, 1)
	go func() {
		err := newServer(h).Run(ctx, serverSide)
		h.stop()
		done <- err
	}()
	cs, err := mcp.NewClient(&mcp.Implementation{Name: "test", Version: "0"}, nil).Connect(context.Background(), clientSide, nil)
	if err != nil {
		t.Fatal(err)
	}
	if _, err := cs.CallTool(context.Background(), &mcp.CallToolParams{Name: "apps"}); err != nil {
		t.Fatal(err)
	}
	cancel()
	if err := <-done; err != nil && !errors.Is(err, context.Canceled) {
		t.Errorf("Run returned %v", err)
	}
	if len(hn.sessions) != 1 || hn.sessions[0].stopped != 1 {
		t.Errorf("the session was not stopped after the server ended")
	}
}

// TestMain lets the test binary act as the MCP server process for TestStdio.
func TestMain(m *testing.M) {
	if os.Getenv("PUA_MCPSERVER_HELPER") == "1" {
		if err := Run(context.Background(), "", "test"); err != nil {
			fmt.Fprintln(os.Stderr, "Run:", err)
			os.Exit(1)
		}
		os.Exit(0)
	}
	os.Exit(m.Run())
}

// TestStdio runs the real Run over stdin and stdout in a child process. It only lists tools, so the child never
// looks for a phone, and it checks that the child exits cleanly when its stdin closes.
func TestStdio(t *testing.T) {
	cmd := exec.Command(os.Args[0])
	cmd.Env = append(os.Environ(), "PUA_MCPSERVER_HELPER=1")
	var stderr strings.Builder
	cmd.Stderr = &stderr
	ctx, cancel := context.WithTimeout(context.Background(), 20*time.Second)
	defer cancel()
	cs, err := mcp.NewClient(&mcp.Implementation{Name: "test", Version: "0"}, nil).
		Connect(ctx, &mcp.CommandTransport{Command: cmd, TerminateDuration: 5 * time.Second}, nil)
	if err != nil {
		t.Fatalf("connect: %v\n%s", err, stderr.String())
	}
	res, err := cs.ListTools(ctx, nil)
	if err != nil {
		t.Fatalf("list tools: %v\n%s", err, stderr.String())
	}
	if len(res.Tools) != 9 {
		t.Errorf("got %d tools over stdio, want 9", len(res.Tools))
	}
	if err := cs.Close(); err != nil {
		t.Errorf("close: %v\n%s", err, stderr.String())
	}
	if cmd.ProcessState == nil || !cmd.ProcessState.Success() {
		t.Errorf("the server did not exit cleanly after stdin closed: %v\n%s", cmd.ProcessState, stderr.String())
	}
}

func TestActionScreenshot(t *testing.T) {
	for _, tc := range []struct {
		tool, args, call, display string
	}{
		{"open", `{"app":"Maps","screenshot":true}`, "open Maps agent", "agent"},
		{"gesture", `{"type":"tap","x":12,"y":10,"display":"main","screenshot":true}`, "gesture tap", "main"},
		{"batch", `{"steps":[{"do":"press","key":"back"}],"screenshot":true}`, "batch agent", "agent"},
		{"act", `{"action":"tap","ref":"@e1","screenshot":true}`, "act|@e1||tap||agent", "agent"},
		{"press", `{"key":"back","screenshot":true}`, "key back agent", "agent"},
	} {
		t.Run(tc.tool, func(t *testing.T) {
			hn := newHarness(t)
			r := hn.call(t, tc.tool, json.RawMessage(tc.args))
			if r.IsError || text(t, r) != "ok "+tc.call || len(r.Content) != 2 {
				t.Fatalf("unexpected action result: %v", r)
			}
			im, ok := r.Content[1].(*mcp.ImageContent)
			if !ok || im.MIMEType != "image/jpeg" || string(im.Data) != "test image" {
				t.Fatalf("unexpected image: %v", im)
			}
			if got := hn.sessions[0].calls; !reflect.DeepEqual(got, []string{tc.call, "screenshot " + tc.display}) {
				t.Fatalf("calls = %v", got)
			}
		})
	}
}

func TestActionScreenshotIsOptIn(t *testing.T) {
	hn := newHarness(t)
	r := hn.call(t, "press", map[string]any{"key": "back"})
	if r.IsError || len(r.Content) != 1 {
		t.Fatalf("unexpected result: %v", r)
	}
	if calls := hn.sessions[0].calls; !reflect.DeepEqual(calls, []string{"key back agent"}) {
		t.Fatalf("calls = %v", calls)
	}
}

func TestScreenshotFailureDoesNotRepeatAction(t *testing.T) {
	hn := newHarness(t)
	hn.next = func(f *fakeSession) { f.errs = []error{nil, &phone.Error{Code: "disconnected", Message: "lost"}} }
	r := hn.call(t, "press", map[string]any{"key": "back", "screenshot": true})
	if r.IsError || !strings.Contains(text(t, r), "ok key back agent") || !strings.Contains(text(t, r), "No screenshot") || len(r.Content) != 1 {
		t.Fatalf("unexpected result: %v", r)
	}
	if hn.connects != 1 || !reflect.DeepEqual(hn.sessions[0].calls, []string{"key back agent", "screenshot agent"}) {
		t.Fatalf("connects %d, calls %v", hn.connects, hn.sessions[0].calls)
	}
}

func TestFailedActionDoesNotCaptureScreenshot(t *testing.T) {
	hn := newHarness(t)
	hn.next = func(f *fakeSession) { f.errs = []error{errors.New("blocked")} }
	r := hn.call(t, "press", map[string]any{"key": "back", "screenshot": true})
	if !r.IsError || len(r.Content) != 1 || len(hn.sessions[0].calls) != 1 {
		t.Fatalf("unexpected result %v, calls %v", r, hn.sessions[0].calls)
	}
}
