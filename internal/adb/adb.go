// Package adb is a thin wrapper around the adb command line tool.
package adb

import (
	"bytes"
	"context"
	"errors"
	"fmt"
	"io/fs"
	"os"
	"os/exec"
	"path/filepath"
	"regexp"
	"runtime"
	"strings"
	"sync"
	"time"

	"github.com/jbaehova/pua-android/internal/store"
)

// Error is an adb failure with an optional hint the user can act on.
type Error struct {
	Msg  string
	Hint string
}

func (e *Error) Error() string { return e.Msg }

// Device is one line of "adb devices -l".
type Device struct {
	Serial string
	State  string
	Model  string
	// USB is true for a USB connection, false for Wi-Fi.
	USB bool
	// PhoneID is the phone's own serial, the same for its USB and Wi-Fi connections. Only set for ready devices.
	PhoneID string
}

// MdnsService is one line of "adb mdns services".
type MdnsService struct {
	Name    string
	Type    string
	Address string
}

const (
	defaultTimeout = 30 * time.Second
	connectTimeout = 8 * time.Second
	stateReady     = "device"
)

func exeName() string {
	if runtime.GOOS == "windows" {
		return "adb.exe"
	}
	return "adb"
}

func isFile(path string) bool {
	info, err := os.Stat(path)
	return err == nil && !info.IsDir()
}

// Path finds adb: $ADB, PATH, $ANDROID_HOME and $ANDROID_SDK_ROOT platform-tools, then the default SDK folders
// of macOS, Linux and Windows (adb.exe there).
func Path() string {
	name := exeName()
	if p := os.Getenv("ADB"); p != "" && isFile(p) {
		return p
	}
	if p, err := exec.LookPath("adb"); err == nil {
		return p
	}
	var candidates []string
	for _, env := range []string{"ANDROID_HOME", "ANDROID_SDK_ROOT"} {
		if sdk := os.Getenv(env); sdk != "" {
			candidates = append(candidates, filepath.Join(sdk, "platform-tools", name))
		}
	}
	home, _ := os.UserHomeDir()
	switch runtime.GOOS {
	case "windows":
		local := os.Getenv("LocalAppData")
		if local == "" && home != "" {
			local = filepath.Join(home, "AppData", "Local")
		}
		if local != "" {
			candidates = append(candidates,
				filepath.Join(local, "Android", "Sdk", "platform-tools", name),
				// Where "winget install Google.PlatformTools" links adb, before a new terminal picks up PATH.
				filepath.Join(local, "Microsoft", "WinGet", "Links", name),
			)
		}
	case "darwin":
		if home != "" {
			candidates = append(candidates, filepath.Join(home, "Library", "Android", "sdk", "platform-tools", name))
		}
		candidates = append(candidates, "/opt/homebrew/bin/adb", "/usr/local/bin/adb")
	default:
		if home != "" {
			candidates = append(candidates, filepath.Join(home, "Android", "Sdk", "platform-tools", name))
		}
		candidates = append(candidates, "/usr/local/bin/adb", "/usr/bin/adb")
	}
	for _, c := range candidates {
		if isFile(c) {
			return c
		}
	}
	return name
}

func installHint() string {
	switch runtime.GOOS {
	case "darwin":
		return "Install Android platform tools, for example: brew install --cask android-platform-tools"
	case "windows":
		return "Install Android platform tools, for example: winget install Google.PlatformTools (then open a new terminal)"
	default:
		return "Install Android platform tools with your package manager, for example: sudo apt install adb (Debian, Ubuntu), sudo dnf install android-tools (Fedora) or sudo pacman -S android-tools (Arch)"
	}
}

// findAdb is Path, replaceable in tests.
var findAdb = Path

// result is one finished adb process.
type result struct {
	stdout string
	stderr string
	// exited is true when adb ran and exited with a non-zero status, as opposed to not starting or timing out.
	exited bool
}

func run(serial string, timeout time.Duration, args ...string) (result, error) {
	if timeout <= 0 {
		timeout = defaultTimeout
	}
	full := args
	if serial != "" {
		full = append([]string{"-s", serial}, args...)
	}
	ctx, cancel := context.WithTimeout(context.Background(), timeout)
	defer cancel()

	cmd := exec.CommandContext(ctx, findAdb(), full...)
	var stdout, stderr bytes.Buffer
	cmd.Stdout = &stdout
	cmd.Stderr = &stderr
	// The first adb call may start the adb server, which can keep the output pipes open after adb exits.
	cmd.WaitDelay = 3 * time.Second
	hideWindow(cmd)

	err := cmd.Run()
	res := result{stdout: stdout.String(), stderr: strings.TrimSpace(stderr.String())}
	if err == nil || errors.Is(err, exec.ErrWaitDelay) {
		return res, nil
	}
	if errors.Is(err, exec.ErrNotFound) || errors.Is(err, fs.ErrNotExist) {
		return res, &Error{Msg: "adb was not found", Hint: installHint()}
	}
	command := "adb " + strings.Join(full, " ")
	if ctx.Err() == context.DeadlineExceeded {
		return res, &Error{Msg: fmt.Sprintf("%s timed out after %s", command, timeout)}
	}
	var exit *exec.ExitError
	res.exited = errors.As(err, &exit)
	detail := res.stderr
	if detail == "" {
		detail = err.Error()
	}
	return res, &Error{Msg: fmt.Sprintf("%s failed: %s", command, detail)}
}

// Run runs adb with the arguments, for the given serial when it is not empty, and returns stdout.
// A zero timeout means 30 seconds. A missing adb gives an *Error with an install hint for the current OS.
func Run(serial string, timeout time.Duration, args ...string) (string, error) {
	res, err := run(serial, timeout, args...)
	return res.stdout, err
}

// adbOwnError matches what adb itself prints to stderr when it cannot reach the phone, as opposed to what a
// command on the phone printed.
var adbOwnError = regexp.MustCompile(`(?i)^(adb(\.exe)?: |error: |\* daemon |- waiting for device)`)

// Shell runs one shell command on the phone and returns its trimmed output.
//
// A command that exits non-zero on the phone is not an error: its output, possibly empty, is returned. Only a
// failure of adb itself (no device, device offline, adb missing, timeout) is.
func Shell(serial, command string) (string, error) {
	res, err := run(serial, 0, "shell", command)
	out := strings.TrimSpace(strings.ReplaceAll(res.stdout, "\r\n", "\n"))
	if err == nil {
		return out, nil
	}
	if res.exited && (out != "" || !adbOwnError.MatchString(res.stderr)) {
		return out, nil
	}
	return "", err
}

// networkSerial reports whether a serial names a Wi-Fi connection: host:port, or an mDNS service instance.
func networkSerial(serial string) bool {
	return strings.Contains(serial, "._adb") || hostPort.MatchString(serial)
}

var (
	hostPort = regexp.MustCompile(`^.+:\d+$`)
	// ipPort is an address the owner can pass to "adb connect".
	ipPort  = regexp.MustCompile(`^[\d.]+:\d+$`)
	tlsName = regexp.MustCompile(`^adb-([A-Za-z0-9]+)-[^.]+\._adb-tls-connect\._tcp`)
)

// parseDevices reads the output of "adb devices -l". PhoneID is left empty.
func parseDevices(out string) []Device {
	var devices []Device
	for _, line := range strings.Split(out, "\n") {
		line = strings.TrimSpace(line)
		// Skip the header and what adb prints while it starts or replaces its server.
		if line == "" || strings.HasPrefix(line, "List of devices") || strings.HasPrefix(line, "*") || strings.HasPrefix(line, "adb server") {
			continue
		}
		fields := strings.Fields(line)
		if len(fields) < 2 {
			continue
		}
		d := Device{Serial: fields[0], State: fields[1]}
		rest := fields[2:]
		if d.State == "no" && len(rest) > 0 && strings.HasPrefix(rest[0], "permissions") {
			d.State = "no permissions"
		}
		usbField := false
		for _, f := range rest {
			if model, ok := strings.CutPrefix(f, "model:"); ok {
				d.Model = model
			}
			if strings.HasPrefix(f, "usb:") {
				usbField = true
			}
		}
		// adb on Windows prints no usb: field, so anything that is not a network serial counts as USB.
		d.USB = usbField || !networkSerial(d.Serial)
		devices = append(devices, d)
	}
	return devices
}

// parseMdns reads the output of "adb mdns services".
func parseMdns(out string) []MdnsService {
	services := []MdnsService{}
	for _, line := range strings.Split(out, "\n") {
		line = strings.TrimSpace(line)
		if line == "" || strings.HasPrefix(line, "List of discovered") || strings.HasPrefix(line, "*") {
			continue
		}
		fields := strings.Fields(line)
		if len(fields) < 3 || !strings.Contains(fields[1], "_adb") {
			continue
		}
		services = append(services, MdnsService{Name: fields[0], Type: fields[1], Address: fields[2]})
	}
	return services
}

var (
	phoneIDsMu sync.Mutex
	phoneIDs   = map[string]string{}
)

// phoneIDOf gives the phone's own serial for a ready device, asking the phone only for Wi-Fi addresses.
func phoneIDOf(d Device) string {
	if d.USB {
		return d.Serial
	}
	if m := tlsName.FindStringSubmatch(d.Serial); m != nil {
		return m[1]
	}
	phoneIDsMu.Lock()
	id, ok := phoneIDs[d.Serial]
	phoneIDsMu.Unlock()
	if ok {
		return id
	}
	out, err := Run(d.Serial, 5*time.Second, "shell", "getprop ro.serialno")
	id = strings.TrimSpace(out)
	if err != nil || id == "" {
		// Not cached, so a phone that was still connecting gets asked again.
		return d.Serial
	}
	phoneIDsMu.Lock()
	phoneIDs[d.Serial] = id
	phoneIDsMu.Unlock()
	return id
}

// Devices lists connected devices, with PhoneID filled in for ready ones.
func Devices() ([]Device, error) {
	out, err := Run("", 0, "devices", "-l")
	if err != nil {
		return nil, err
	}
	devices := parseDevices(out)
	for i := range devices {
		if devices[i].State == stateReady {
			devices[i].PhoneID = phoneIDOf(devices[i])
		}
	}
	return devices, nil
}

// MdnsServices lists what "adb mdns services" sees. Errors give an empty list.
func MdnsServices() []MdnsService {
	out, err := Run("", 0, "mdns", "services")
	if err != nil {
		return []MdnsService{}
	}
	return parseMdns(out)
}

func anyReady(devices []Device) bool {
	for _, d := range devices {
		if d.State == stateReady {
			return true
		}
	}
	return false
}

// connectAddress picks where to reach a remembered phone: its mDNS connect service when the network shows it,
// else its last address.
func connectAddress(k store.KnownPhone, services []MdnsService) string {
	for _, s := range services {
		if strings.HasPrefix(s.Type, "_adb-tls-connect") && strings.HasPrefix(s.Name, "adb-"+k.ID+"-") {
			return s.Address
		}
	}
	return k.Address
}

// ReconnectKnown tries to bring back phones set up for Wi-Fi: through mDNS first, then at their last address.
// It reports whether a ready device is connected afterwards.
func ReconnectKnown() bool {
	known := store.KnownPhones()
	if len(known) == 0 {
		return false
	}
	services := MdnsServices()
	tried := false
	for _, k := range known {
		address := connectAddress(k, services)
		if address == "" {
			continue
		}
		tried = true
		_, _ = Run("", connectTimeout, "connect", address)
	}
	if !tried {
		return false
	}
	for i := 0; i < 15; i++ {
		if devices, err := Devices(); err == nil && anyReady(devices) {
			return true
		}
		time.Sleep(200 * time.Millisecond)
	}
	return false
}

func stateHint(state string) string {
	switch state {
	case "unauthorized", "authorizing":
		return `Unlock the phone and tap "Allow" on the USB debugging prompt`
	case "offline":
		return "Unplug and plug the phone back in, or run: adb kill-server"
	case "no permissions":
		return "This user may not open the phone's USB device. Install the Android udev rules (for example: sudo apt install android-sdk-platform-tools-common), then plug the phone in again"
	}
	return ""
}

// matching returns the ready devices that the wanted serial, Wi-Fi address or phone id names.
func matching(devices []Device, wanted string) []Device {
	var out []Device
	for _, d := range devices {
		if d.State == stateReady && (d.Serial == wanted || d.PhoneID == wanted) {
			out = append(out, d)
		}
	}
	return out
}

// best prefers the USB connection of a phone that is connected more than once.
func best(devices []Device) Device {
	for _, d := range devices {
		if d.USB {
			return d
		}
	}
	return devices[0]
}

// pick chooses the adb serial to use from a device list, without touching adb.
func pick(devices []Device, wanted string) (string, error) {
	if wanted != "" {
		if m := matching(devices, wanted); len(m) > 0 {
			return best(m).Serial, nil
		}
		for _, d := range devices {
			if d.Serial == wanted {
				return "", &Error{Msg: fmt.Sprintf("device %s is %s", wanted, d.State), Hint: stateHint(d.State)}
			}
		}
		return "", &Error{Msg: fmt.Sprintf("device %s is not connected", wanted)}
	}

	var ids []string
	byPhone := map[string][]Device{}
	for _, d := range devices {
		if d.State != stateReady {
			continue
		}
		id := d.PhoneID
		if id == "" {
			id = d.Serial
		}
		if _, seen := byPhone[id]; !seen {
			ids = append(ids, id)
		}
		byPhone[id] = append(byPhone[id], d)
	}
	switch len(ids) {
	case 1:
		return best(byPhone[ids[0]]).Serial, nil
	case 0:
		if len(devices) > 0 {
			other := devices[0]
			return "", &Error{Msg: fmt.Sprintf("the phone is %s", other.State), Hint: stateHint(other.State)}
		}
		return "", &Error{
			Msg:  "no phone is connected",
			Hint: "Plug the phone in with USB debugging on (Settings > Developer options > USB debugging). After that, pua-android wifi sets up Wi-Fi",
		}
	}
	return "", &Error{
		Msg:  fmt.Sprintf("%d phones are connected: %s", len(ids), strings.Join(ids, ", ")),
		Hint: "Pass --serial or set ANDROID_SERIAL",
	}
}

func knownPhone(id string) bool {
	for _, k := range store.KnownPhones() {
		if k.ID == id {
			return true
		}
	}
	return false
}

// PickDevice picks the phone to use: the given serial (USB serial, Wi-Fi address or phone id), $ANDROID_SERIAL,
// or the only connected phone. A phone on both USB and Wi-Fi counts once and USB wins. When nothing is connected,
// or the wanted Wi-Fi phone dropped, remembered phones are reconnected first.
func PickDevice(serial string) (string, error) {
	wanted := serial
	if wanted == "" {
		wanted = os.Getenv("ANDROID_SERIAL")
	}
	devices, err := Devices()
	if err != nil {
		return "", err
	}
	refresh := func() {
		if again, err := Devices(); err == nil {
			devices = again
		}
	}
	if !anyReady(devices) && ReconnectKnown() {
		refresh()
	}
	if wanted != "" && len(matching(devices, wanted)) == 0 && (ipPort.MatchString(wanted) || knownPhone(wanted)) {
		// A Wi-Fi phone that dropped: reconnect it by address or through mDNS, then look again.
		if ipPort.MatchString(wanted) {
			_, _ = Run("", connectTimeout, "connect", wanted)
		}
		ReconnectKnown()
		refresh()
	}
	return pick(devices, wanted)
}
