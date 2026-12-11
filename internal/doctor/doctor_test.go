package doctor

import (
	"reflect"
	"strings"
	"testing"

	"github.com/jbaehova/pua-android/internal/policy"
)

func TestOneUIVersion(t *testing.T) {
	cases := map[string]string{
		"90000": " (One UI 9.0)",
		"80500": " (One UI 8.5)",
		"60101": " (One UI 6.1)",
		"":      "",
		"null":  "",
		"0":     "",
	}
	for in, want := range cases {
		if got := oneUIVersion(in); got != want {
			t.Errorf("oneUIVersion(%q) = %q, want %q", in, got, want)
		}
	}
}

func TestAudioPackages(t *testing.T) {
	out := "  com.example.player\r\nandroid\nNo operations.\n"
	if got := audioPackages(out); !reflect.DeepEqual(got, []string{"com.example.player", "android"}) {
		t.Errorf("audioPackages = %v", got)
	}
	if got := audioPackages("No operations."); len(got) != 0 {
		t.Errorf("empty query returned %v", got)
	}
}

func TestBoundServices(t *testing.T) {
	line := "     Bound services:{Service[label=Dictation, id=com.example.dictation/.service.DictationAccessibilityService, isDefault=false], Service[label=Other, id=com.example/.A11y, isDefault=false]}"
	want := []string{"com.example.dictation/.service.DictationAccessibilityService", "com.example/.A11y"}
	if got := boundServices(line); !reflect.DeepEqual(got, want) {
		t.Errorf("boundServices = %v, want %v", got, want)
	}
	if got := boundServices("     Bound services:{}"); len(got) != 0 {
		t.Errorf("boundServices of an empty line = %v", got)
	}
}

func TestEnabledServicesAndPackages(t *testing.T) {
	if got := enabledServices("null"); len(got) != 0 {
		t.Errorf("enabledServices(null) = %v", got)
	}
	if got := enabledServices(""); len(got) != 0 {
		t.Errorf("enabledServices(\"\") = %v", got)
	}
	got := enabledServices("com.example.dictation/com.example.dictation.service.DictationAccessibilityService:com.example/.A11y")
	if len(got) != 2 {
		t.Fatalf("enabledServices = %v", got)
	}
	if pk := packagesOf(got); !reflect.DeepEqual(pk, []string{"com.example.dictation", "com.example"}) {
		t.Errorf("packagesOf = %v", pk)
	}
}

func TestMissing(t *testing.T) {
	got := missing([]string{"a", "b", "c"}, []string{"c", "a"})
	if !reflect.DeepEqual(got, []string{"b"}) {
		t.Errorf("missing = %v", got)
	}
	if got := missing([]string{"a"}, []string{"a"}); len(got) != 0 {
		t.Errorf("missing with nothing dropped = %v", got)
	}
}

func TestHolderChecks(t *testing.T) {
	ps := strings.Join([]string{
		"  PID ARGS",
		" 3136 system_server",
		"27988 app_process / com.mobilenext.mobilecli.DeviceServer --idle-timeout-ms=1800000",
		" 9427 com.callstack.agentdevice.snapshothelper",
		" 5063 com.android.systemui",
	}, "\n")
	got := holderChecks(ps)
	if len(got) != 2 {
		t.Fatalf("holderChecks found %d tools, want 2: %+v", len(got), got)
	}
	if got[0].Detail != "mobile-mcp (mobilecli server) is running (pid 27988) and blocks UI automation" {
		t.Errorf("detail = %q", got[0].Detail)
	}
	if got[0].Fix != "adb shell pkill -f com.mobilenext.mobilecli.DeviceServer" || got[0].Level != "warn" || got[0].Name != "other tool" {
		t.Errorf("check = %+v", got[0])
	}
	if !strings.Contains(got[1].Detail, "agent-device (snapshot helper) is running (pid 9427)") {
		t.Errorf("detail = %q", got[1].Detail)
	}
	if got := holderChecks("  PID ARGS\n 1 init"); len(got) != 0 {
		t.Errorf("holderChecks on a clean phone = %+v", got)
	}
}

func TestLimitsCheck(t *testing.T) {
	c := limitsCheck(policy.Policy{BlockedPackages: make([]string, 36)}, "/home/u/.config/pua-android/config.json")
	if c.Detail != "36 apps blocked, payment buttons blocked, sending allowed in no chats" {
		t.Errorf("detail = %q", c.Detail)
	}
	if c.Fix != "edit /home/u/.config/pua-android/config.json to change them" || c.Level != "info" || c.Name != "limits" {
		t.Errorf("check = %+v", c)
	}
	c = limitsCheck(policy.Policy{AllowRisky: true, AllowSendIn: []string{"Me", "Notes"}}, "x")
	if c.Detail != "0 apps blocked, payment buttons ALLOWED, sending allowed in Me, Notes" {
		t.Errorf("detail = %q", c.Detail)
	}
}

func TestRefusingApps(t *testing.T) {
	packages := "package:com.android.settings\r\npackage:com.naverfin.payapp\npackage:com.kbstar.kbbank.extra\n"
	if got := refusingApps(packages); !reflect.DeepEqual(got, []string{"Naver Pay"}) {
		t.Errorf("refusingApps = %v", got)
	}
	if got := refusingApps("package:com.kbstar.kbbank\npackage:com.naverfin.payapp"); !reflect.DeepEqual(got, []string{"KB Kookmin Bank", "Naver Pay"}) {
		t.Errorf("refusingApps = %v", got)
	}
}

func TestInstallHint(t *testing.T) {
	if h := installHint("windows"); !strings.Contains(h, "winget install Google.PlatformTools") {
		t.Errorf("windows hint = %q", h)
	}
	if h := installHint("darwin"); !strings.Contains(h, "brew install --cask android-platform-tools") {
		t.Errorf("darwin hint = %q", h)
	}
	if h := installHint("linux"); !strings.Contains(h, "apt install adb") {
		t.Errorf("linux hint = %q", h)
	}
}

func TestFirstLine(t *testing.T) {
	if got := firstLine("Android Debug Bridge version 1.0.41\r\nVersion 37.0.3\r\n"); got != "Android Debug Bridge version 1.0.41" {
		t.Errorf("firstLine = %q", got)
	}
}

func TestPrint(t *testing.T) {
	got := Print([]Check{
		{Level: "ok", Name: "adb", Detail: "version at /usr/bin/adb"},
		{Level: "info", Name: "wi-fi", Detail: "not set up", Fix: "pua-android wifi"},
		{Level: "fail", Name: "phone", Detail: "no phone is connected"},
		{Level: "warn", Name: "other tool", Detail: "x", Fix: "y"},
	})
	want := "ok    adb: version at /usr/bin/adb\n" +
		"info  wi-fi: not set up\n      fix: pua-android wifi\n" +
		"FAIL  phone: no phone is connected\n" +
		"warn  other tool: x\n      fix: y"
	if got != want {
		t.Errorf("Print =\n%s\nwant\n%s", got, want)
	}
}
