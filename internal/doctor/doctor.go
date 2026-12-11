// Package doctor checks the phone and the setup, and says how to fix what is wrong.
package doctor

import (
	"errors"
	"fmt"
	"regexp"
	"runtime"
	"strconv"
	"strings"
	"time"

	"github.com/jbaehova/pua-android/internal/adb"
	"github.com/jbaehova/pua-android/internal/phone"
	"github.com/jbaehova/pua-android/internal/policy"
	"github.com/jbaehova/pua-android/internal/store"
)

// Check is one line of the report. Level is "ok", "warn", "fail" or "info".
type Check struct {
	Level  string
	Name   string
	Detail string
	Fix    string
}

// holder is another tool that holds the phone's single UI automation slot while its phone-side part runs.
type holder struct {
	pattern *regexp.Regexp
	name    string
	stop    string
}

var automationHolders = []holder{
	{regexp.MustCompile(`com\.mobilenext\.mobilecli\.DeviceServer`), "mobile-mcp (mobilecli server)", "adb shell pkill -f com.mobilenext.mobilecli.DeviceServer"},
	{regexp.MustCompile(`agentdevice\.snapshothelper`), "agent-device (snapshot helper)", "adb shell am force-stop com.callstack.agentdevice.snapshothelper"},
	{regexp.MustCompile(`uiautomator`), "uiautomator", "adb shell pkill -f uiautomator"},
	// Appium's settings app stays in the background without holding anything: only its driver counts.
	{regexp.MustCompile(`io\.appium\.uiautomator2`), "Appium (UiAutomator2 driver)", "adb shell am force-stop io.appium.uiautomator2.server"},
	{regexp.MustCompile(`dev\.mobile\.maestro`), "Maestro (driver app)", "adb shell am force-stop dev.mobile.maestro"},
}

// refuseDebugging lists apps that refuse to start while USB or wireless debugging is on (seen on a Galaxy S25,
// 2026-12-05), in the order they are reported.
var refuseDebugging = []struct{ pkg, name string }{
	{"com.kbstar.kbbank", "KB Kookmin Bank"},
	{"com.naverfin.payapp", "Naver Pay"},
	{"com.starbucks.co", "Starbucks"},
}

var boundServiceID = regexp.MustCompile(`id=([^,\s]+)`)

// Run performs the checks. ok is false when any check failed.
func Run(serial string) (checks []Check, ok bool) {
	add := func(c Check) { checks = append(checks, c) }

	// adb
	version, err := adb.Run("", 0, "version")
	if err != nil {
		fix := hintOf(err)
		if fix == "" {
			fix = installHint(runtime.GOOS)
		}
		add(Check{Level: "fail", Name: "adb", Detail: err.Error(), Fix: fix})
		return checks, false
	}
	add(Check{Level: "ok", Name: "adb", Detail: fmt.Sprintf("%s at %s", firstLine(version), adb.Path())})

	// device
	picked, err := adb.PickDevice(serial)
	if err != nil {
		add(Check{Level: "fail", Name: "phone", Detail: err.Error(), Fix: hintOf(err)})
		return checks, false
	}
	serial = picked
	sh := func(cmd string) string {
		out, err := adb.Shell(serial, cmd)
		if err != nil {
			return ""
		}
		return strings.TrimSpace(out)
	}
	model := sh("getprop ro.product.model")
	release := sh("getprop ro.build.version.release")
	sdk, _ := strconv.Atoi(sh("getprop ro.build.version.sdk"))
	oneUI := oneUIVersion(sh("getprop ro.build.version.oneui"))

	var entry adb.Device
	if list, err := adb.Devices(); err == nil {
		for _, d := range list {
			if d.Serial == serial {
				entry = d
				break
			}
		}
	}
	over := "Wi-Fi"
	if entry.USB {
		over = "USB"
	}
	add(Check{Level: "ok", Name: "phone", Detail: fmt.Sprintf("%s, Android %s%s, over %s (%s)", model, release, oneUI, over, serial)})

	wifiOn := sh("settings get global adb_wifi_enabled") == "1"
	known := false
	for _, k := range store.KnownPhones() {
		if entry.PhoneID != "" && k.ID == entry.PhoneID {
			known = true
			break
		}
	}
	if !wifiOn || !known {
		add(Check{Level: "info", Name: "wi-fi", Detail: "not set up", Fix: "pua-android wifi (with the phone on USB and on the same Wi-Fi as this computer)"})
	} else {
		add(Check{Level: "ok", Name: "wi-fi", Detail: "wireless debugging is on and this computer knows the phone"})
	}
	if sdk < 30 {
		add(Check{Level: "fail", Name: "android version", Detail: fmt.Sprintf("Android %s is too old", release), Fix: "pua-android needs Android 11 or newer"})
		return checks, false
	}
	if sdk < 34 {
		add(Check{Level: "warn", Name: "agent screen", Detail: fmt.Sprintf("Android %s lacks the display focus flags", release), Fix: "The agent screen may take keyboard focus from the owner. Android 14 or newer avoids this"})
	}

	// Samsung Auto Blocker
	if sh("settings get secure rampart_blocked_adb_cmd") == "1" {
		add(Check{Level: "fail", Name: "auto blocker", Detail: "Samsung Auto Blocker blocks commands over USB", Fix: "Settings > Security and privacy > Auto Blocker: turn it off, or use wireless debugging"})
	}

	// Other automation tools
	processes := sh("ps -A -o PID,ARGS")
	for _, c := range holderChecks(processes) {
		add(c)
	}

	// Accessibility services the owner runs
	enabled := enabledServices(sh("settings get secure enabled_accessibility_services"))
	boundBefore := boundServices(sh("dumpsys accessibility | grep -m1 'Bound services'"))

	// A stopped server with saved audio modes will retry them when we connect.
	if !strings.Contains(processes, "app_process / dev.pua.server") && sh(`u=$(am get-current-user) && f=/data/local/tmp/pua-android-muted && { [ "$u" = 0 ] || f="$f-$u"; } && [ -s "$f" ] && echo pending`) == "pending" {
		add(Check{Level: "info", Name: "audio recovery", Detail: "PUA has saved audio settings to restore on connection"})
	}

	// Our server
	t0 := time.Now()
	p, err := phone.Connect(serial)
	if err != nil {
		add(Check{Level: "fail", Name: "pua-android server", Detail: err.Error(), Fix: hintOf(err)})
	} else {
		connectMs := time.Since(t0).Milliseconds()
		t1 := time.Now()
		_, err := p.Call("observe", map[string]any{"display": "main"}, 0)
		readMs := time.Since(t1).Milliseconds()
		if err != nil {
			add(Check{Level: "fail", Name: "pua-android server", Detail: err.Error(), Fix: hintOf(err)})
		} else {
			add(Check{Level: "ok", Name: "pua-android server", Detail: fmt.Sprintf("connected in %d ms, read the main screen in %d ms", connectMs, readMs)})
			boundNow := boundServices(sh("dumpsys accessibility | grep -m1 'Bound services'"))
			if dropped := missing(boundBefore, boundNow); len(dropped) > 0 {
				add(Check{Level: "fail", Name: "accessibility services", Detail: "switched off while connected: " + strings.Join(dropped, ", "), Fix: "Report this as a bug"})
			} else if len(enabled) > 0 {
				add(Check{Level: "ok", Name: "accessibility services", Detail: "still on: " + strings.Join(packagesOf(enabled), ", ")})
			}
		}
		p.Close()
	}

	// A locked phone still works for most things, and the owner should know which ones it does not.
	if strings.Contains(sh("dumpsys window | grep -m1 isKeyguardShowing="), "isKeyguardShowing=true") {
		add(Check{Level: "info", Name: "screen lock", Detail: "the phone is locked right now",
			Fix: "Agents can still read and act on apps. Taps by coordinates, drags, buttons in web pages and typing Korean need it unlocked"})
	}

	for _, mode := range []string{"ignore", "default"} {
		out := sh("cmd appops query-op --user current PLAY_AUDIO " + mode)
		if names := audioPackages(out); len(names) > 0 {
			add(Check{Level: "info", Name: "app audio", Detail: fmt.Sprintf("PLAY_AUDIO %s (%s). These may be the owner's own settings.", mode, strings.Join(names, ", "))})
		}
	}

	// Leftovers from earlier sessions
	displays := sh("dumpsys window displays | grep -c 'Display: mDisplayId'")
	if displays == "" {
		displays = "1"
	}
	layers, _ := strconv.Atoi(sh("dumpsys SurfaceFlinger --list | grep -c pua-android"))
	if n, _ := strconv.Atoi(displays); n > 2 || (layers > 0 && n == 1) {
		add(Check{Level: "warn", Name: "leftover display", Detail: fmt.Sprintf("%s displays and %d pua-android layers", displays, layers), Fix: "Run: pua-android stop. If the phone feels stuck, restart it"})
	}

	// The owner's limits
	limits, cfgErr := policy.Read()
	if cfgErr != nil {
		add(Check{Level: "fail", Name: "config", Detail: cfgErr.Error(), Fix: "Fix or remove the file. Until then pua-android refuses to connect, so your limits are not dropped silently"})
	}
	add(limitsCheck(limits, policy.ConfigPath()))

	// Apps that refuse to run while debugging is on
	if names := refusingApps(sh("pm list packages --user 0")); len(names) > 0 {
		add(Check{Level: "info", Name: "debugging", Detail: strings.Join(names, ", ") + " refuse to start while USB debugging is on", Fix: "Turn debugging off when you need them. Every adb-based tool has this limit"})
	}

	for _, c := range checks {
		if c.Level == "fail" {
			return checks, false
		}
	}
	return checks, true
}

// Print renders the checks for a terminal.
func Print(checks []Check) string {
	mark := map[string]string{"ok": "ok  ", "warn": "warn", "fail": "FAIL", "info": "info"}
	lines := make([]string, 0, len(checks))
	for _, c := range checks {
		line := fmt.Sprintf("%s  %s: %s", mark[c.Level], c.Name, c.Detail)
		if c.Fix != "" {
			line += "\n      fix: " + c.Fix
		}
		lines = append(lines, line)
	}
	return strings.Join(lines, "\n")
}

// hintOf returns the hint of an adb or phone error, or "".
func hintOf(err error) string {
	var ae *adb.Error
	if errors.As(err, &ae) {
		return ae.Hint
	}
	var pe *phone.Error
	if errors.As(err, &pe) {
		return pe.Hint
	}
	return ""
}

// installHint says how to get adb on the given OS (a runtime.GOOS value), for errors that carry no hint.
func installHint(goos string) string {
	switch goos {
	case "darwin":
		return "Install Android platform tools, for example: brew install --cask android-platform-tools"
	case "windows":
		return "Install Android platform tools, for example: winget install Google.PlatformTools"
	default:
		return "Install Android platform tools with your package manager, for example: sudo apt install adb"
	}
}

// query-op prints one package per line, or a message such as "No operations.".
var audioPackageName = regexp.MustCompile(`^[A-Za-z][A-Za-z0-9_]*(\.[A-Za-z0-9_]+)*$`)

func audioPackages(out string) []string {
	var names []string
	for _, line := range strings.Split(out, "\n") {
		if name := strings.TrimSpace(line); audioPackageName.MatchString(name) {
			names = append(names, name)
		}
	}
	return names
}

func firstLine(s string) string {
	s = strings.TrimSpace(s)
	if i := strings.IndexAny(s, "\r\n"); i >= 0 {
		return s[:i]
	}
	return s
}

// oneUIVersion turns ro.build.version.oneui (90000 for One UI 9.0, 80500 for 8.5) into " (One UI 9.0)".
// Phones without the property, or with something that is not a number, give "".
func oneUIVersion(raw string) string {
	n, err := strconv.Atoi(strings.TrimSpace(raw))
	if err != nil || n <= 0 {
		return ""
	}
	return fmt.Sprintf(" (One UI %d.%d)", n/10000, (n%10000)/100)
}

// boundServices reads the service ids from the "Bound services" line of dumpsys accessibility.
func boundServices(line string) []string {
	var ids []string
	for _, m := range boundServiceID.FindAllStringSubmatch(line, -1) {
		ids = append(ids, m[1])
	}
	return ids
}

// enabledServices splits the enabled_accessibility_services setting, which is "null" or empty when none is on.
func enabledServices(setting string) []string {
	var out []string
	for _, s := range strings.Split(setting, ":") {
		s = strings.TrimSpace(s)
		if s != "" && s != "null" {
			out = append(out, s)
		}
	}
	return out
}

func packagesOf(components []string) []string {
	out := make([]string, len(components))
	for i, c := range components {
		out[i], _, _ = strings.Cut(c, "/")
	}
	return out
}

// missing returns the entries of before that are not in now.
func missing(before, now []string) []string {
	have := make(map[string]bool, len(now))
	for _, s := range now {
		have[s] = true
	}
	var out []string
	for _, s := range before {
		if !have[s] {
			out = append(out, s)
		}
	}
	return out
}

// holderChecks finds other automation tools in the output of "ps -A -o PID,ARGS".
func holderChecks(ps string) []Check {
	var out []Check
	lines := strings.Split(ps, "\n")
	for _, h := range automationHolders {
		for _, l := range lines {
			if !h.pattern.MatchString(l) {
				continue
			}
			pid := ""
			if f := strings.Fields(l); len(f) > 0 {
				pid = f[0]
			}
			out = append(out, Check{Level: "warn", Name: "other tool", Detail: fmt.Sprintf("%s is running (pid %s) and blocks UI automation", h.name, pid), Fix: h.stop})
			break
		}
	}
	return out
}

func limitsCheck(p policy.Policy, configPath string) Check {
	risky := "blocked"
	if p.AllowRisky {
		risky = "ALLOWED"
	}
	chats := "no chats"
	if len(p.AllowSendIn) > 0 {
		chats = strings.Join(p.AllowSendIn, ", ")
	}
	return Check{
		Level:  "info",
		Name:   "limits",
		Detail: fmt.Sprintf("%d apps blocked, payment buttons %s, sending allowed in %s", len(p.BlockedPackages), risky, chats),
		Fix:    fmt.Sprintf("edit %s to change them", configPath),
	}
}

// refusingApps names the installed apps that refuse to start while debugging is on, from "pm list packages".
func refusingApps(packages string) []string {
	installed := make(map[string]bool)
	for _, l := range strings.Split(packages, "\n") {
		installed[strings.TrimSpace(l)] = true
	}
	var names []string
	for _, a := range refuseDebugging {
		if installed["package:"+a.pkg] {
			names = append(names, a.name)
		}
	}
	return names
}
