package wifi

import (
	"testing"

	"github.com/jbaehova/pua-android/internal/adb"
	"github.com/jbaehova/pua-android/internal/screen"
)

func TestParsePairing(t *testing.T) {
	// The dialog as One UI 9 shows it: title, code, a label, then the address.
	code, address := parsePairing([]string{
		"Pair with device ",
		"Wi‑Fi pairing code ",
		"482913 ",
		"IP address & Port ",
		"192.0.2.9:41237 ",
		"Cancel ",
	})
	if code != "482913" || address != "192.0.2.9:41237" {
		t.Errorf("parsePairing = %q, %q", code, address)
	}
}

func TestParsePairingKoreanAndSameNode(t *testing.T) {
	code, address := parsePairing([]string{"Wi-Fi 페어링 코드 073526 ", "IP 주소 및 포트 10.0.0.12:38073 "})
	if code != "073526" || address != "10.0.0.12:38073" {
		t.Errorf("parsePairing = %q, %q", code, address)
	}
}

func TestParsePairingIgnoresAddressDigitsAndOtherNumbers(t *testing.T) {
	// A six-digit port must not be read as the code, and neither must shorter or longer numbers.
	code, address := parsePairing([]string{"192.0.2.9:123456 ", "12345 ", "1234567 "})
	if code != "" || address != "192.0.2.9:123456" {
		t.Errorf("parsePairing = %q, %q", code, address)
	}
}

func TestParsePairingNotThereYet(t *testing.T) {
	// The Wireless debugging page before the dialog opens shows the connect address but no code.
	code, address := parsePairing([]string{"Wireless debugging ", "On ", "IP address & Port ", "192.0.2.9:38073 ", "Pair device with pairing code "})
	if code != "" || address != "192.0.2.9:38073" {
		t.Errorf("parsePairing = %q, %q", code, address)
	}
	// A code hidden by the phone-side mask is not a code.
	if code, _ := parsePairing([]string{"pairing code [code hidden] "}); code != "" {
		t.Errorf("masked code parsed as %q", code)
	}
}

func TestRowRefNeverPicksTheSwitch(t *testing.T) {
	nodes := []screen.Node{
		{Ref: 49, Role: "LinearLayout", Flags: "c"},
		{Ref: 52, Role: "Switch", Desc: "Wireless debugging", Flags: "cx"},
		{Ref: 53, Role: "Switch", Text: "Wireless debugging", Flags: "cX"},
		{Ref: 54, Role: "CheckBox", Text: "Wireless debugging", Flags: "x"},
		{Ref: 50, Role: "TextView", Text: " Wireless debugging "},
		{Ref: 51, Role: "TextView", Text: "Debug mode when Wi‑Fi is connected"},
	}
	ref, ok := rowRef(nodes, wirelessLabels)
	if !ok || ref != 50 {
		t.Errorf("rowRef = %d, %v, want the text node 50", ref, ok)
	}
}

func TestRowRefKoreanAndMissing(t *testing.T) {
	nodes := []screen.Node{{Ref: 7, Role: "TextView", Text: "무선 디버깅"}, {Ref: 8, Role: "TextView", Text: "USB 디버깅"}}
	if ref, ok := rowRef(nodes, wirelessLabels); !ok || ref != 7 {
		t.Errorf("rowRef = %d, %v", ref, ok)
	}
	if _, ok := rowRef(nodes, pairLabels); ok {
		t.Error("rowRef found a pairing row that is not on screen")
	}
	// Only a switch carries the label: do not tap it.
	if _, ok := rowRef([]screen.Node{{Ref: 1, Role: "Switch", Text: "Wireless debugging", Flags: "cx"}}, wirelessLabels); ok {
		t.Error("rowRef picked a switch")
	}
}

func TestTextsOf(t *testing.T) {
	got := textsOf([]screen.Node{{Text: "482913"}, {Desc: "Cancel"}, {Text: "a", Desc: "b"}})
	want := []string{"482913 ", " Cancel", "a b"}
	if len(got) != len(want) {
		t.Fatalf("textsOf = %q", got)
	}
	for i := range want {
		if got[i] != want[i] {
			t.Errorf("textsOf[%d] = %q, want %q", i, got[i], want[i])
		}
	}
}

func TestPairingFromSnapshotUsesTheDialogWindow(t *testing.T) {
	page := screen.Window{Type: "app", Nodes: []screen.Node{
		{Text: "Wireless debugging"}, {Text: "IP address & Port"}, {Text: "192.0.2.9:38073"},
	}}
	dialog := screen.Window{Type: "app", Nodes: []screen.Node{
		{Text: "Pair with device"}, {Text: "482913"}, {Text: "192.0.2.9:41237"},
	}}
	// Whatever order the windows come in, the address must be the dialog's, not the page's connect address.
	for _, s := range []*screen.Snapshot{
		{Windows: []screen.Window{dialog, page}},
		{Windows: []screen.Window{page, dialog}},
	} {
		code, address := pairingFromSnapshot(s)
		if code != "482913" || address != "192.0.2.9:41237" {
			t.Errorf("pairingFromSnapshot = %q, %q", code, address)
		}
	}
	// Before the dialog is up there is no code.
	if code, _ := pairingFromSnapshot(&screen.Snapshot{Windows: []screen.Window{page}}); code != "" {
		t.Errorf("code %q read from the page without a dialog", code)
	}
}

func TestWlanIP(t *testing.T) {
	out := "38: wlan0    inet 192.0.2.9/24 brd 192.0.2.255 scope global wlan0\\       valid_lft forever preferred_lft forever"
	if got := wlanIP(out); got != "192.0.2.9" {
		t.Errorf("wlanIP = %q", got)
	}
	if got := wlanIP(""); got != "" {
		t.Errorf("wlanIP of no output = %q", got)
	}
}

func TestFindConnectService(t *testing.T) {
	services := []adb.MdnsService{
		{Name: "adb-OTHERPHONE-abc123", Type: "_adb-tls-connect._tcp", Address: "192.0.2.20:40001"},
		{Name: "adb-R5EXAMPLE01X-aBcDeF", Type: "_adb-tls-pairing._tcp", Address: "192.0.2.9:41237"},
		{Name: "adb-R5EXAMPLE01X-aBcDeF", Type: "_adb-tls-connect._tcp", Address: "192.0.2.9:38073"},
	}
	if got := findConnectService(services, "R5EXAMPLE01X"); got != "192.0.2.9:38073" {
		t.Errorf("findConnectService = %q", got)
	}
	if got := findConnectService(services, "R3CY"); got != "" {
		t.Errorf("findConnectService matched a serial prefix: %q", got)
	}
	if got := findConnectService(nil, "R5EXAMPLE01X"); got != "" {
		t.Errorf("findConnectService on nothing = %q", got)
	}
}

func TestConnectSucceeded(t *testing.T) {
	cases := map[string]bool{
		"connected to 192.0.2.9:38073":                               true,
		"already connected to 192.0.2.9:38073":                       true,
		"failed to connect to 192.0.2.9:38073":                       false,
		"failed to connect to '192.0.2.9:38073': Connection refused": false,
		"unable to connect to 192.0.2.9:38073":                       false,
		"":                                                           false,
	}
	for out, want := range cases {
		if got := connectSucceeded(out); got != want {
			t.Errorf("connectSucceeded(%q) = %v, want %v", out, got, want)
		}
	}
}

func TestWifiDeviceReady(t *testing.T) {
	list := []adb.Device{
		{Serial: "R5EXAMPLE01X", State: "device", USB: true},
		{Serial: "192.0.2.9:38073", State: "offline"},
	}
	if wifiDeviceReady(list, "192.0.2.9:38073") {
		t.Error("an offline Wi-Fi device counted as ready")
	}
	list[1].State = "device"
	if !wifiDeviceReady(list, "192.0.2.9:38073") {
		t.Error("the connected address did not count as ready")
	}
	mdns := []adb.Device{{Serial: "adb-R5EXAMPLE01X-aBcDeF._adb-tls-connect._tcp", State: "device"}}
	if !wifiDeviceReady(mdns, "192.0.2.9:38073") {
		t.Error("an mDNS-named transport did not count as ready")
	}
	if wifiDeviceReady(list[:1], "192.0.2.9:38073") {
		t.Error("a USB device counted as a Wi-Fi device")
	}
}
