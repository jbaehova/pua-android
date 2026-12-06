package adb

import (
	"errors"
	"os"
	"path/filepath"
	"reflect"
	"strings"
	"testing"

	"github.com/jbaehova/pua-android/internal/store"
)

func TestParseDevices(t *testing.T) {
	cases := []struct {
		name string
		out  string
		want []Device
	}{
		{
			name: "USB and Wi-Fi on macOS",
			out: "List of devices attached\n" +
				"R5EXAMPLE01X            device usb:1-1 product:pa1qksx model:SM_S931N device:pa1q transport_id:1\n" +
				"192.0.2.9:38073      device product:pa1qksx model:SM_S931N device:pa1q transport_id:2\n" +
				"adb-R5EXAMPLE01X-aBcDeF._adb-tls-connect._tcp device product:pa1qksx model:SM_S931N device:pa1q transport_id:3\n\n",
			want: []Device{
				{Serial: "R5EXAMPLE01X", State: "device", Model: "SM_S931N", USB: true},
				{Serial: "192.0.2.9:38073", State: "device", Model: "SM_S931N"},
				{Serial: "adb-R5EXAMPLE01X-aBcDeF._adb-tls-connect._tcp", State: "device", Model: "SM_S931N"},
			},
		},
		{
			name: "Windows line endings and no usb field",
			out: "List of devices attached\r\n" +
				"R5EXAMPLE01X            device product:pa1qksx model:SM_S931N device:pa1q transport_id:1\r\n" +
				"192.0.2.9:5555         device product:pa1qksx model:SM_S931N device:pa1q transport_id:2\r\n\r\n",
			want: []Device{
				{Serial: "R5EXAMPLE01X", State: "device", Model: "SM_S931N", USB: true},
				{Serial: "192.0.2.9:5555", State: "device", Model: "SM_S931N"},
			},
		},
		{
			name: "states that are not ready",
			out: "List of devices attached\n" +
				"AAAA1111               unauthorized usb:1-1 transport_id:4\n" +
				"BBBB2222               offline usb:1-2 transport_id:5\n" +
				"CCCC3333               no permissions (user in plugdev group; are your udev rules wrong?); see [http://developer.android.com/tools/device.html] usb:1-3 transport_id:6\n",
			want: []Device{
				{Serial: "AAAA1111", State: "unauthorized", USB: true},
				{Serial: "BBBB2222", State: "offline", USB: true},
				{Serial: "CCCC3333", State: "no permissions", USB: true},
			},
		},
		{
			name: "server start messages before the list",
			out: "* daemon not running; starting now at tcp:5037\n" +
				"* daemon started successfully\n" +
				"List of devices attached\n" +
				"emulator-5554          device product:sdk_gphone64_arm64 model:sdk_gphone64_arm64 device:emu64a transport_id:1\n",
			want: []Device{{Serial: "emulator-5554", State: "device", Model: "sdk_gphone64_arm64", USB: true}},
		},
		{
			name: "nothing attached",
			out:  "List of devices attached\n\n",
			want: nil,
		},
		{
			name: "short form without -l",
			out:  "List of devices attached\nR5EXAMPLE01X\tdevice\n192.0.2.9:38073\tdevice\n",
			want: []Device{
				{Serial: "R5EXAMPLE01X", State: "device", USB: true},
				{Serial: "192.0.2.9:38073", State: "device"},
			},
		},
	}
	for _, c := range cases {
		t.Run(c.name, func(t *testing.T) {
			if got := parseDevices(c.out); !reflect.DeepEqual(got, c.want) {
				t.Errorf("parseDevices() =\n%+v\nwant\n%+v", got, c.want)
			}
		})
	}
}

func TestParseMdns(t *testing.T) {
	cases := []struct {
		name string
		out  string
		want []MdnsService
	}{
		{
			name: "one connect service",
			out:  "List of discovered mdns services\nadb-R5EXAMPLE01X-aBcDeF\t_adb-tls-connect._tcp\t192.0.2.9:38073\n\n",
			want: []MdnsService{{Name: "adb-R5EXAMPLE01X-aBcDeF", Type: "_adb-tls-connect._tcp", Address: "192.0.2.9:38073"}},
		},
		{
			name: "pairing and connect services with Windows line endings",
			out: "List of discovered mdns services\r\n" +
				"adb-R5EXAMPLE01X-aBcDeF\t_adb-tls-pairing._tcp.\t192.0.2.9:41233\r\n" +
				"adb-R5EXAMPLE01X-aBcDeF\t_adb-tls-connect._tcp.\t192.0.2.9:38073\r\n",
			want: []MdnsService{
				{Name: "adb-R5EXAMPLE01X-aBcDeF", Type: "_adb-tls-pairing._tcp.", Address: "192.0.2.9:41233"},
				{Name: "adb-R5EXAMPLE01X-aBcDeF", Type: "_adb-tls-connect._tcp.", Address: "192.0.2.9:38073"},
			},
		},
		{name: "nothing found", out: "List of discovered mdns services\n", want: []MdnsService{}},
		{name: "mdns unavailable", out: "ERROR: mdns discovery is not available\n", want: []MdnsService{}},
	}
	for _, c := range cases {
		t.Run(c.name, func(t *testing.T) {
			if got := parseMdns(c.out); !reflect.DeepEqual(got, c.want) {
				t.Errorf("parseMdns() = %+v, want %+v", got, c.want)
			}
		})
	}
}

func TestPhoneIDOfWithoutAsking(t *testing.T) {
	cases := []struct {
		device Device
		want   string
	}{
		{Device{Serial: "R5EXAMPLE01X", USB: true}, "R5EXAMPLE01X"},
		{Device{Serial: "adb-R5EXAMPLE01X-aBcDeF._adb-tls-connect._tcp"}, "R5EXAMPLE01X"},
	}
	for _, c := range cases {
		if got := phoneIDOf(c.device); got != c.want {
			t.Errorf("phoneIDOf(%q) = %q, want %q", c.device.Serial, got, c.want)
		}
	}
}

func TestPick(t *testing.T) {
	usb := Device{Serial: "R5EXAMPLE01X", State: "device", USB: true, PhoneID: "R5EXAMPLE01X"}
	wifi := Device{Serial: "192.0.2.9:38073", State: "device", PhoneID: "R5EXAMPLE01X"}
	tls := Device{Serial: "adb-R5EXAMPLE01X-aBcDeF._adb-tls-connect._tcp", State: "device", PhoneID: "R5EXAMPLE01X"}
	other := Device{Serial: "ZZZZ9999", State: "device", USB: true, PhoneID: "ZZZZ9999"}
	locked := Device{Serial: "AAAA1111", State: "unauthorized", USB: true}

	cases := []struct {
		name     string
		devices  []Device
		wanted   string
		want     string
		wantErr  string
		wantHint string
	}{
		{name: "the only phone", devices: []Device{usb}, want: "R5EXAMPLE01X"},
		{name: "one phone on USB and Wi-Fi counts once, USB wins", devices: []Device{wifi, tls, usb}, want: "R5EXAMPLE01X"},
		{name: "Wi-Fi only", devices: []Device{wifi}, want: "192.0.2.9:38073"},
		{name: "wanted by Wi-Fi address still prefers nothing else", devices: []Device{usb, wifi}, wanted: "192.0.2.9:38073", want: "192.0.2.9:38073"},
		{name: "wanted by phone id picks USB", devices: []Device{wifi, usb}, wanted: "R5EXAMPLE01X", want: "R5EXAMPLE01X"},
		{name: "wanted by phone id over Wi-Fi only", devices: []Device{wifi, other}, wanted: "R5EXAMPLE01X", want: "192.0.2.9:38073"},
		{name: "wanted among two phones", devices: []Device{usb, other}, wanted: "ZZZZ9999", want: "ZZZZ9999"},
		{name: "two phones and none wanted", devices: []Device{usb, wifi, other}, wantErr: "2 phones are connected: R5EXAMPLE01X, ZZZZ9999", wantHint: "--serial"},
		{name: "wanted is not ready", devices: []Device{locked, usb}, wanted: "AAAA1111", wantErr: "device AAAA1111 is unauthorized", wantHint: "Allow"},
		{name: "wanted is not connected", devices: []Device{usb}, wanted: "192.0.2.50:5555", wantErr: "device 192.0.2.50:5555 is not connected"},
		{name: "only an unauthorized phone", devices: []Device{locked}, wantErr: "the phone is unauthorized", wantHint: "Allow"},
		{name: "a ready phone next to an unauthorized one", devices: []Device{locked, usb}, want: "R5EXAMPLE01X"},
		{name: "nothing connected", wantErr: "no phone is connected", wantHint: "USB debugging"},
	}
	for _, c := range cases {
		t.Run(c.name, func(t *testing.T) {
			got, err := pick(c.devices, c.wanted)
			if c.wantErr == "" {
				if err != nil || got != c.want {
					t.Fatalf("pick() = %q, %v; want %q", got, err, c.want)
				}
				return
			}
			var adbErr *Error
			if !errors.As(err, &adbErr) {
				t.Fatalf("pick() = %q, %v; want an *Error", got, err)
			}
			if adbErr.Msg != c.wantErr {
				t.Errorf("error = %q, want %q", adbErr.Msg, c.wantErr)
			}
			if !strings.Contains(adbErr.Hint, c.wantHint) {
				t.Errorf("hint = %q, want it to mention %q", adbErr.Hint, c.wantHint)
			}
		})
	}
}

func TestConnectAddress(t *testing.T) {
	services := []MdnsService{
		{Name: "adb-R5EXAMPLE01X-aBcDeF", Type: "_adb-tls-pairing._tcp", Address: "192.0.2.9:41233"},
		{Name: "adb-R5EXAMPLE01X-aBcDeF", Type: "_adb-tls-connect._tcp", Address: "192.0.2.9:40000"},
	}
	cases := []struct {
		name  string
		phone store.KnownPhone
		want  string
	}{
		{"mDNS wins over the last address", store.KnownPhone{ID: "R5EXAMPLE01X", Address: "192.0.2.9:38073"}, "192.0.2.9:40000"},
		{"last address when the network does not show the phone", store.KnownPhone{ID: "ZZZZ9999", Address: "192.0.2.7:5555"}, "192.0.2.7:5555"},
		{"nothing to try", store.KnownPhone{ID: "ZZZZ9999"}, ""},
	}
	for _, c := range cases {
		if got := connectAddress(c.phone, services); got != c.want {
			t.Errorf("%s: connectAddress() = %q, want %q", c.name, got, c.want)
		}
	}
}

func TestAdbOwnError(t *testing.T) {
	cases := []struct {
		stderr string
		want   bool
	}{
		{"adb: no devices/emulators found", true},
		{"adb.exe: device 'R5EXAMPLE01X' not found", true},
		{"error: device offline", true},
		{"error: closed", true},
		{"* daemon not running; starting now at tcp:5037", true},
		{"ls: /data/local/tmp/missing: No such file or directory", false},
		{"/system/bin/sh: nope: inaccessible or not found", false},
		{"", false},
	}
	for _, c := range cases {
		if got := adbOwnError.MatchString(c.stderr); got != c.want {
			t.Errorf("adbOwnError(%q) = %v, want %v", c.stderr, got, c.want)
		}
	}
}

func TestNetworkSerial(t *testing.T) {
	cases := map[string]bool{
		"R5EXAMPLE01X":     false,
		"emulator-5554":    false,
		"192.0.2.9:38073":  true,
		"phone.local:5555": true,
		"adb-R5EXAMPLE01X-aBcDeF._adb-tls-connect._tcp": true,
	}
	for serial, want := range cases {
		if got := networkSerial(serial); got != want {
			t.Errorf("networkSerial(%q) = %v, want %v", serial, got, want)
		}
	}
}

func TestPathUsesADBEnv(t *testing.T) {
	fake := filepath.Join(t.TempDir(), exeName())
	if err := os.WriteFile(fake, []byte("#!/bin/sh\n"), 0o755); err != nil {
		t.Fatal(err)
	}
	t.Setenv("ADB", fake)
	if got := Path(); got != fake {
		t.Errorf("Path() = %q, want $ADB %q", got, fake)
	}
	t.Setenv("ADB", filepath.Join(t.TempDir(), "missing"))
	if got := Path(); got == "" || got == filepath.Join(t.TempDir(), "missing") {
		t.Errorf("Path() = %q, want a fallback when $ADB does not exist", got)
	}
}

func TestRunWithoutAdb(t *testing.T) {
	missing := filepath.Join(t.TempDir(), exeName())
	old := findAdb
	findAdb = func() string { return missing }
	t.Cleanup(func() { findAdb = old })

	_, err := Run("", 0, "version")
	var adbErr *Error
	if !errors.As(err, &adbErr) {
		t.Fatalf("Run() error = %v, want an *Error", err)
	}
	if adbErr.Msg != "adb was not found" || adbErr.Hint == "" {
		t.Errorf("error = %q with hint %q, want \"adb was not found\" and an install hint", adbErr.Msg, adbErr.Hint)
	}
	if out, err := Shell("", "true"); err == nil || out != "" {
		t.Errorf("Shell() without adb = %q, %v; want an error", out, err)
	}
}

// TestLive reads from a real phone. It only runs with PUA_ANDROID_LIVE=1 and changes nothing on the phone.
func TestLive(t *testing.T) {
	if os.Getenv("PUA_ANDROID_LIVE") != "1" {
		t.Skip("set PUA_ANDROID_LIVE=1 to read from a connected phone")
	}
	devices, err := Devices()
	if err != nil {
		t.Fatal(err)
	}
	for _, d := range devices {
		t.Logf("usb=%v state=%s model=%s phone id set=%v", d.USB, d.State, d.Model, d.PhoneID != "")
	}
	serial, err := PickDevice("")
	if err != nil {
		t.Fatal(err)
	}
	model, err := Shell(serial, "getprop ro.product.model")
	if err != nil || model == "" {
		t.Fatalf("Shell(getprop) = %q, %v", model, err)
	}
	if out, err := Shell(serial, "[ -f /data/local/tmp/pua-android-missing ] && echo yes || echo no"); err != nil || out != "no" {
		t.Errorf("Shell(test) = %q, %v; want \"no\"", out, err)
	}
	if out, err := Shell(serial, "ls /data/local/tmp/pua-android-missing"); err != nil || out != "" {
		t.Errorf("Shell of a failing command = %q, %v; want empty output and no error", out, err)
	}
	if _, err := Shell("no-such-device-serial", "true"); err == nil {
		t.Error("Shell on an unknown serial should fail")
	}
	t.Logf("mdns services: %d", len(MdnsServices()))
}
