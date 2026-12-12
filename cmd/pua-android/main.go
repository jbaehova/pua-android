// Command pua-android is the CLI and MCP server of pua-android. Each CLI command talks to the phone-side server,
// which stays up between commands and exits by itself after a minute without clients.
package main

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"os"
	"os/signal"
	"path/filepath"
	"regexp"
	"strconv"
	"strings"
	"syscall"
	"time"

	"github.com/jbaehova/pua-android/internal/adb"
	"github.com/jbaehova/pua-android/internal/doctor"
	"github.com/jbaehova/pua-android/internal/mcpserver"
	"github.com/jbaehova/pua-android/internal/phone"
	"github.com/jbaehova/pua-android/internal/screen"
	"github.com/jbaehova/pua-android/internal/session"
	"github.com/jbaehova/pua-android/internal/store"
	"github.com/jbaehova/pua-android/internal/wifi"
)

// version is set at release time with -ldflags "-X main.version=v0.1.0".
var version = "dev"

const usage = `pua-android %s: Phone Use Agent for Android

Usage: pua-android <command> [options]

Commands:
  setup [--print]              Check the phone and add pua-android to Claude Code and Codex
  mcp                          Run the MCP server over stdio (what the agents run)
  doctor                       Check the phone and the setup
  observe [--screenshot FILE] [--more N]
                               Print the screen as elements with refs; --more also scrolls down N screens
  open <app|package|url>       Start an app on the agent screen
  tap <ref|label>              Tap an element: pua-android tap @e12, or pua-android tap Save
  long-press <ref|label>
  type <ref|label> <text>      Append text to a field
  set-text <ref|label> <text>  Replace the text of a field
  scroll [down|up] [<ref>]     Scroll an element, or the screen
  key <name>                   back, enter, delete, tab, search, escape, page_end, page_top; home and recents on --main
  tap-xy <x> <y>               Tap at coordinates
  swipe <x1> <y1> <x2> <y2>    Swipe between two points
  drag <x1> <y1> <x2> <y2>     Hold, then move: reorders rows and moves things
  double-tap <x> <y>
  zoom-in <x> <y>              Two-finger pinch around a point; zoom-out is the reverse
  wait [text] [--gone] [--timeout MS]
  batch '<json steps>'         Run steps in order, e.g. '[{"do":"tap","ref":"@e8"},{"do":"tap","label":"="}]'
  apps                         List installed apps
  screenshot <file.jpg>        Save a screenshot
  pause / resume               Stop the agent from acting, and let it act again
  handoff                      Move the agent screen's app to your own screen
  stop                         Release the agent screen and stop the phone-side server
  wifi [--off]                 Set up wireless debugging over USB, so the phone works without the cable
  version                      Print the version

Options:
  --main        Use the owner's screen instead of the agent screen
  --serial ID   Pick a phone when several are connected (or set ANDROID_SERIAL)
  --coords      Show element coordinates
  --scroll      With a label: scroll down to find the element when it is not on screen
`

type args struct {
	positional []string
	flags      map[string]string
}

func parse(argv []string) args {
	a := args{flags: map[string]string{}}
	valued := map[string]bool{"serial": true, "timeout": true, "screenshot": true, "more": true}
	for i := 0; i < len(argv); i++ {
		if name, ok := strings.CutPrefix(argv[i], "--"); ok && name != "" {
			if valued[name] {
				i++
				if i < len(argv) {
					a.flags[name] = argv[i]
				} else {
					a.flags[name] = ""
				}
			} else {
				a.flags[name] = "true"
			}
			continue
		}
		a.positional = append(a.positional, argv[i])
	}
	return a
}

var refPattern = regexp.MustCompile(`^@?e\d+$`)

// target reads a ref like @e12, or otherwise the visible text of an element.
func target(arg string) session.Target {
	if refPattern.MatchString(arg) {
		return session.Target{Ref: arg}
	}
	return session.Target{Label: arg}
}

func main() {
	if err := run(os.Args[1:]); err != nil {
		msg := "error: " + err.Error()
		var pe *phone.Error
		var ae *adb.Error
		if errors.As(err, &pe) && pe.Hint != "" {
			msg += "\nfix: " + pe.Hint
		} else if errors.As(err, &ae) && ae.Hint != "" {
			msg += "\nfix: " + ae.Hint
		}
		fmt.Fprintln(os.Stderr, msg)
		os.Exit(1)
	}
}

func run(argv []string) error {
	a := parse(argv)
	if _, ok := a.flags["version"]; ok {
		fmt.Println("pua-android " + version)
		return nil
	}
	_, help := a.flags["help"]
	if len(a.positional) == 0 || a.positional[0] == "help" || help {
		fmt.Printf(usage, version)
		return nil
	}
	cmd, rest := a.positional[0], a.positional[1:]
	serial := a.flags["serial"]
	display := "agent"
	if _, ok := a.flags["main"]; ok {
		display = "main"
	}

	switch cmd {
	case "version":
		fmt.Println("pua-android " + version)
		return nil
	case "mcp":
		ctx, cancel := signal.NotifyContext(context.Background(), os.Interrupt, syscall.SIGTERM)
		defer cancel()
		return mcpserver.Run(ctx, serial, version)
	case "setup":
		_, printOnly := a.flags["print"]
		return setup(serial, printOnly)
	case "doctor":
		checks, ok := doctor.Run(serial)
		fmt.Println(doctor.Print(checks))
		if !ok {
			os.Exit(1)
		}
		return nil
	}

	p, err := phone.Connect(serial)
	if err != nil {
		return err
	}
	defer p.Close()
	_, coords := a.flags["coords"]
	s := session.New(p, coords)
	loadLast(s)

	need := func(i int, what string) (string, error) {
		if i >= len(rest) {
			return "", fmt.Errorf("%s needs %s. See: pua-android help", cmd, what)
		}
		return rest[i], nil
	}
	num := func(i int, what string) (*int, error) {
		v, err := need(i, what)
		if err != nil {
			return nil, err
		}
		f, err := strconv.ParseFloat(v, 64)
		if err != nil {
			return nil, fmt.Errorf("%s must be a number", what)
		}
		n := int(f + 0.5)
		return &n, nil
	}
	xy := func() (session.GestureArgs, error) {
		x, err := num(0, "x")
		if err != nil {
			return session.GestureArgs{}, err
		}
		y, err := num(1, "y")
		return session.GestureArgs{X: x, Y: y, Display: display}, err
	}

	var result session.Result
	switch cmd {
	case "observe":
		file, shot := a.flags["screenshot"]
		if more, _ := strconv.Atoi(a.flags["more"]); more > 0 && !shot {
			result, err = s.ObservePages(display, more)
			break
		}
		result, err = s.Observe(display, shot)
		if err == nil && shot && result.Image != nil {
			if err = os.WriteFile(file, result.Image, 0o644); err == nil {
				result.Text += "\n(screenshot saved to " + file + ")"
			}
		}
	case "open":
		var app string
		if app, err = need(0, "an app name, package or URL"); err == nil {
			result, err = s.Open(app, display)
		}
	case "tap", "click", "long-press", "type", "set-text":
		action := map[string]string{"tap": "tap", "click": "tap", "long-press": "long_press", "type": "type", "set-text": "set_text"}[cmd]
		var t string
		if t, err = need(0, "a ref or label"); err == nil {
			tg := target(t)
			_, tg.Scroll = a.flags["scroll"]
			result, err = s.Act(tg, action, strings.Join(rest[1:], " "), display)
		}
	case "scroll":
		dir, ref := "down", ""
		for _, r := range rest {
			if r == "up" || r == "down" {
				dir = r
			} else {
				ref = r
			}
		}
		if ref != "" {
			result, err = s.Act(target(ref), "scroll_"+dir, "", display)
		} else {
			result, err = s.Gesture("scroll", session.GestureArgs{Direction: dir, Display: display})
		}
	case "key", "press":
		var k string
		if k, err = need(0, "a key name"); err == nil {
			result, err = s.Key(k, display)
		}
	case "tap-xy", "double-tap", "zoom-in", "zoom-out":
		kind := map[string]string{"tap-xy": "tap", "double-tap": "double_tap", "zoom-in": "pinch_open", "zoom-out": "pinch_close"}[cmd]
		var g session.GestureArgs
		if g, err = xy(); err == nil {
			result, err = s.Gesture(kind, g)
		}
	case "swipe", "drag":
		var g session.GestureArgs
		if g, err = xy(); err == nil {
			if g.X2, err = num(2, "x2"); err == nil {
				if g.Y2, err = num(3, "y2"); err == nil {
					result, err = s.Gesture(cmd, g)
				}
			}
		}
	case "wait":
		// Without text it is a plain pause of --timeout ms.
		text := ""
		if len(rest) > 0 {
			text = rest[0]
		}
		_, gone := a.flags["gone"]
		timeout, _ := strconv.Atoi(a.flags["timeout"])
		if text == "" && timeout <= 0 {
			err = errors.New("wait needs the text to wait for, or --timeout MS alone to pause")
		} else {
			result, err = s.Wait(text, gone, timeout, display)
		}
	case "batch":
		var raw string
		if raw, err = need(0, "a JSON array of steps"); err == nil {
			var steps []map[string]any
			if json.Unmarshal([]byte(raw), &steps) != nil {
				return errors.New(`batch takes a JSON array, for example: '[{"do":"tap","ref":"@e8"},{"do":"tap","label":"="}]'`)
			}
			result, err = s.Batch(steps, display)
		}
	case "apps":
		result, err = s.Apps()
	case "handoff":
		result, err = s.Handoff()
	case "pause", "resume":
		if _, err := p.Call(cmd, nil, 0); err != nil {
			return err
		}
		if cmd == "pause" {
			fmt.Println("Paused. The agent can still read screens but cannot act until you run: pua-android resume")
		} else {
			fmt.Println("Resumed. The agent can act again.")
		}
		return nil
	case "screenshot":
		var file string
		if file, err = need(0, "a file name"); err == nil {
			var jpeg []byte
			if jpeg, err = s.Screenshot(display); err == nil {
				if err = os.WriteFile(file, jpeg, 0o644); err == nil {
					result.Text = "Saved " + file
				}
			}
		}
	case "rpc":
		// Debug: call a method of the phone-side server and print its raw JSON result.
		var method string
		if method, err = need(0, "a method name"); err != nil {
			return err
		}
		if method == "policy" || strings.HasPrefix(method, "debug_") {
			return fmt.Errorf("%s cannot be called through rpc. The owner's limits come from the config file only", method)
		}
		params := map[string]any{}
		if len(rest) > 1 {
			if err := json.Unmarshal([]byte(rest[1]), &params); err != nil {
				return fmt.Errorf("the params must be a JSON object: %w", err)
			}
		}
		started := time.Now()
		raw, err := p.Call(method, params, 180*time.Second)
		if err != nil {
			return err
		}
		fmt.Fprintf(os.Stderr, "(%d ms)\n", time.Since(started).Milliseconds())
		fmt.Println(string(raw))
		return nil
	case "wifi":
		if _, off := a.flags["off"]; off {
			steps, err := wifi.Disable(p)
			if err != nil {
				return err
			}
			fmt.Printf("Wi-Fi turned off for this phone: %s.\n", strings.Join(steps, ", "))
			return nil
		}
		r, err := wifi.Setup(p)
		if err != nil {
			return err
		}
		fmt.Printf("Wi-Fi is set up: %s.\nYou can unplug the phone. pua-android reconnects to %s by itself while both are on this network.\n",
			strings.Join(r.Steps, ", "), r.Address)
		return nil
	case "stop":
		if !s.Stop() {
			return errors.New("asked the phone-side server to stop, but something of it is still on the phone. Run: pua-android doctor")
		}
		fmt.Println("Released the agent screen and stopped the phone-side server.")
		return nil
	default:
		return fmt.Errorf("unknown command %s. See: pua-android help", cmd)
	}
	if err != nil {
		return err
	}
	saveLast(s)
	fmt.Println(result.Text)
	return nil
}

// saved is what the CLI keeps between commands, so each command can answer with only what changed. It is only
// valid for the server process that produced it, since refs restart with the server.
type saved struct {
	StartedAt    int64                    `json:"startedAt"`
	AgentDisplay int                      `json:"agentDisplay"`
	Last         map[int]*screen.Snapshot `json:"last"`
}

var unsafeFileChars = regexp.MustCompile(`[^A-Za-z0-9._-]`)

func cacheFile(serial string) string {
	return filepath.Join(store.CacheDir(), unsafeFileChars.ReplaceAllString(serial, "_")+".json")
}

func loadLast(s *session.Session) {
	data, err := os.ReadFile(cacheFile(s.Phone.Serial))
	if err != nil {
		return
	}
	var v saved
	if json.Unmarshal(data, &v) != nil || v.StartedAt != s.Phone.Hello.StartedAt {
		return
	}
	for d, snap := range v.Last {
		s.Last[d] = snap
	}
	if s.Phone.Hello.AgentDisplay < 0 && v.AgentDisplay > 0 {
		s.Phone.Hello.AgentDisplay = v.AgentDisplay
	}
}

func saveLast(s *session.Session) {
	file := cacheFile(s.Phone.Serial)
	// The file holds what was on the phone's screen: for this user only.
	if os.MkdirAll(filepath.Dir(file), 0o700) != nil {
		return
	}
	data, err := json.Marshal(saved{StartedAt: s.Phone.Hello.StartedAt, AgentDisplay: s.Phone.Hello.AgentDisplay, Last: s.Last})
	if err == nil {
		os.WriteFile(file, data, 0o600)
		os.Chmod(file, 0o600)
	}
}
