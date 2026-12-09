// Package wifi sets up wireless debugging while the phone is on USB, so later sessions can run over Wi-Fi.
//
// Pairing needs a code that the phone shows in Settings. pua-android opens that dialog on the agent screen and
// reads the code itself, so the owner does not have to type it.
package wifi

import (
	"fmt"
	"regexp"
	"strings"
	"time"

	"github.com/jbaehova/pua-android/internal/adb"
	"github.com/jbaehova/pua-android/internal/phone"
	"github.com/jbaehova/pua-android/internal/screen"
	"github.com/jbaehova/pua-android/internal/store"
)

// Result says what Setup did.
type Result struct {
	Address string
	Paired  bool
	Steps   []string
}

var (
	wirelessLabels = []string{"Wireless debugging", "무선 디버깅"}
	pairLabels     = []string{"Pair device with pairing code", "페어링 코드로 기기 페어링"}

	wlanAddress  = regexp.MustCompile(`inet (\d+\.\d+\.\d+\.\d+)`)
	pairingCode  = regexp.MustCompile(`\b(\d{6})\b`)
	pairingPort  = regexp.MustCompile(`\b(\d+\.\d+\.\d+\.\d+:\d+)\b`)
	pairedOK     = regexp.MustCompile(`(?i)Successfully paired`)
	connectedTo  = regexp.MustCompile(`(?i)connected to`)
	connectError = regexp.MustCompile(`(?i)failed|unable`)
)

// Setup turns on wireless debugging, pairs when needed by reading the code from the phone's own dialog on the
// agent screen, connects and remembers the phone.
func Setup(p *phone.Phone) (Result, error) {
	var res Result
	usb := false
	list, err := adb.Devices()
	if err != nil {
		return res, err
	}
	for _, d := range list {
		if d.Serial == p.Serial {
			usb = d.USB
			break
		}
	}
	if !usb {
		return res, &phone.Error{Code: "needs_usb", Message: "set up Wi-Fi while the phone is connected over USB"}
	}
	if p.Hello.SDK < 30 {
		return res, &phone.Error{Code: "too_old", Message: "wireless debugging needs Android 11 or newer"}
	}

	addr, err := adb.Shell(p.Serial, "ip -o -f inet addr show wlan0 2>/dev/null; true")
	if err != nil {
		return res, err
	}
	if wlanIP(addr) == "" {
		return res, &phone.Error{
			Code:    "no_wifi",
			Message: "the phone is not on Wi-Fi",
			Hint:    "Connect the phone to the same Wi-Fi network as this computer, then run this again",
		}
	}
	id, err := adb.Shell(p.Serial, "getprop ro.serialno")
	if err != nil {
		return res, err
	}
	if id = strings.TrimSpace(id); id == "" {
		id = p.Serial
	}

	enabled, err := adb.Shell(p.Serial, "settings get global adb_wifi_enabled")
	if err != nil {
		return res, err
	}
	if strings.TrimSpace(enabled) != "1" {
		if _, err := adb.Shell(p.Serial, "settings put global adb_wifi_enabled 1"); err != nil {
			return res, err
		}
		res.Steps = append(res.Steps, "turned on wireless debugging")
	}

	// Already paired with this computer: the phone advertises its connect service and adb connect just works.
	if address := connectService(id, 6*time.Second); address != "" && connect(address) {
		res.Address = address
		res.Steps = append(res.Steps, "connected to "+address)
		remember(&res, p, id, address)
		return res, nil
	}

	// Not paired yet: open the pairing dialog on the agent screen and read the code and port from it.
	code, pairAddr, err := readPairingCode(p)
	if err != nil {
		return res, err
	}
	res.Steps = append(res.Steps, "read the pairing code from the phone")
	out, err := adb.Run("", 20*time.Second, "pair", pairAddr, code)
	if err != nil {
		out = err.Error()
	}
	// Close the pairing dialog whether or not pairing worked.
	_, _ = p.Call("key", map[string]any{"key": "back", "display": "agent"}, 0)
	if !pairedOK.MatchString(out) {
		return res, &phone.Error{Code: "pair_failed", Message: "adb pair failed: " + strings.TrimSpace(out)}
	}
	res.Paired = true
	res.Steps = append(res.Steps, "paired this computer with the phone")

	address := connectService(id, 10*time.Second)
	if address == "" {
		return res, &phone.Error{
			Code:    "no_service",
			Message: "paired, but the phone does not announce its wireless debugging port",
			Hint:    "Check that this computer and the phone are on the same Wi-Fi network",
		}
	}
	if !connect(address) {
		return res, &phone.Error{Code: "connect_failed", Message: "could not connect to " + address}
	}
	res.Address = address
	res.Steps = append(res.Steps, "connected to "+address)
	remember(&res, p, id, address)
	return res, nil
}

// Disable disconnects the phone's Wi-Fi transports, turns wireless debugging off and forgets the phone.
func Disable(p *phone.Phone) ([]string, error) {
	var steps []string
	id, err := adb.Shell(p.Serial, "getprop ro.serialno")
	if id = strings.TrimSpace(id); err != nil || id == "" {
		id = p.Serial
	}
	// Collect the Wi-Fi transports first. The setting is changed before they are disconnected, so this also works
	// when the session itself runs over Wi-Fi.
	var transports []string
	if list, err := adb.Devices(); err == nil {
		for _, d := range list {
			if !d.USB && d.PhoneID == id {
				transports = append(transports, d.Serial)
			}
		}
	}
	_, putErr := adb.Shell(p.Serial, "settings put global adb_wifi_enabled 0")
	// Ask the phone whether it took. Over Wi-Fi the question may not get through any more, which is what turning
	// it off does to the connection that carried the command.
	got, getErr := adb.Shell(p.Serial, "settings get global adb_wifi_enabled")
	for _, t := range transports {
		_, _ = adb.Run("", 0, "disconnect", t)
		steps = append(steps, "disconnected "+t)
	}
	switch {
	case getErr == nil && strings.TrimSpace(got) == "0":
		steps = append(steps, "turned off wireless debugging")
	case getErr == nil:
		return steps, fmt.Errorf("wireless debugging is still on (the phone says %q). Turn it off in Settings > Developer options > Wireless debugging", strings.TrimSpace(got))
	case putErr != nil:
		return steps, fmt.Errorf("could not reach the phone to turn off wireless debugging (%v). Turn it off in Settings > Developer options > Wireless debugging", putErr)
	default:
		steps = append(steps, "asked the phone to turn off wireless debugging (it could not be asked whether it did: check Settings > Developer options)")
	}
	if err := store.Forget(id); err != nil {
		return steps, fmt.Errorf("could not forget the phone's Wi-Fi address: %w", err)
	}
	steps = append(steps, "forgot the phone's Wi-Fi address")
	return steps, nil
}

// remember saves the phone for reconnecting. A failure to save does not undo a working connection, so it only
// adds a step that says so.
func remember(res *Result, p *phone.Phone, id, address string) {
	if err := store.Remember(store.KnownPhone{ID: id, Model: p.Hello.Model, Address: address}); err != nil {
		res.Steps = append(res.Steps, "could not save the phone for reconnecting: "+err.Error())
	}
}

// connectService waits for the phone's _adb-tls-connect service on the network and returns its address, or "".
func connectService(id string, timeout time.Duration) string {
	deadline := time.Now().Add(timeout)
	for time.Now().Before(deadline) {
		if address := findConnectService(adb.MdnsServices(), id); address != "" {
			return address
		}
		time.Sleep(500 * time.Millisecond)
	}
	return ""
}

func findConnectService(services []adb.MdnsService, id string) string {
	for _, s := range services {
		if strings.HasPrefix(s.Type, "_adb-tls-connect") && strings.HasPrefix(s.Name, "adb-"+id+"-") {
			return s.Address
		}
	}
	return ""
}

// connect runs adb connect and waits until the phone shows up as a ready Wi-Fi device.
func connect(address string) bool {
	out, err := adb.Run("", 10*time.Second, "connect", address)
	if err != nil {
		out = err.Error()
	}
	if !connectSucceeded(out) {
		return false
	}
	for i := 0; i < 20; i++ {
		if list, err := adb.Devices(); err == nil && wifiDeviceReady(list, address) {
			return true
		}
		time.Sleep(200 * time.Millisecond)
	}
	return false
}

// connectSucceeded reads adb connect's output, which says "connected to" or "already connected to" on success and
// "failed to connect" or "unable to connect" otherwise, with exit code 0 either way.
func connectSucceeded(out string) bool {
	return connectedTo.MatchString(out) && !connectError.MatchString(out)
}

func wifiDeviceReady(list []adb.Device, address string) bool {
	for _, d := range list {
		if d.State == "device" && !d.USB && (d.Serial == address || strings.Contains(d.Serial, "_adb-tls-connect")) {
			return true
		}
	}
	return false
}

// wlanIP finds the phone's Wi-Fi address in the output of "ip -o -f inet addr show wlan0", or "".
func wlanIP(out string) string {
	if m := wlanAddress.FindStringSubmatch(out); m != nil {
		return m[1]
	}
	return ""
}

// readPairingCode opens Settings > Developer options > Wireless debugging > Pair device with pairing code on the
// agent screen, and reads the dialog.
func readPairingCode(p *phone.Phone) (code, address string, err error) {
	if _, err := p.Call("open", map[string]any{"target": "settings:developer", "display": "agent"}, 30*time.Second); err != nil {
		return "", "", err
	}
	if err := tapFirst(p, wirelessLabels, true); err != nil {
		return "", "", err
	}
	if err := tapFirst(p, pairLabels, false); err != nil {
		return "", "", err
	}
	for i := 0; i < 10; i++ {
		var snap screen.Snapshot
		if err := p.CallInto("observe", map[string]any{"display": "agent"}, 0, &snap); err != nil {
			return "", "", err
		}
		if code, address := pairingFromSnapshot(&snap); code != "" && address != "" {
			return code, address, nil
		}
		time.Sleep(300 * time.Millisecond)
	}
	return "", "", &phone.Error{
		Code:    "no_pairing_code",
		Message: "could not read the pairing code from the phone",
		Hint:    "Open Settings > Developer options > Wireless debugging, tap Pair device with pairing code, then run: adb pair <ip:port> <code>",
	}
}

// tapFirst taps the row whose text is one of the labels, scrolling down to find it when allowed.
func tapFirst(p *phone.Phone, labels []string, scroll bool) error {
	for i := 0; i < 12; i++ {
		var snap screen.Snapshot
		if err := p.CallInto("observe", map[string]any{"display": "agent"}, 0, &snap); err != nil {
			return err
		}
		if ref, ok := rowRef(allNodes(&snap), labels); ok {
			_, err := p.Call("act", map[string]any{"ref": ref, "action": "tap"}, 15*time.Second)
			return err
		}
		if !scroll {
			time.Sleep(400 * time.Millisecond)
			continue
		}
		if _, err := p.Call("scroll", map[string]any{"direction": "down", "display": "agent"}, 0); err != nil {
			return err
		}
	}
	return &phone.Error{Code: "not_found", Message: fmt.Sprintf("could not find %s in Settings", labels[0])}
}

// rowRef picks the node to tap for a settings row: the text node with one of the labels, which clicks its row. It
// never picks a switch or anything checkable with the same label: on the Wireless debugging row that would turn
// wireless debugging off instead of opening its page.
func rowRef(nodes []screen.Node, labels []string) (ref int, ok bool) {
	for _, n := range nodes {
		if n.Role == "Switch" || strings.ContainsAny(n.Flags, "xX") {
			continue
		}
		text := strings.TrimSpace(n.Text)
		for _, l := range labels {
			if text == l {
				return n.Ref, true
			}
		}
	}
	return 0, false
}

// pairingFromSnapshot reads the code and address from the window that shows both. The Wireless debugging page
// behind the dialog shows the connect address, which has another port than the pairing service, so the two must
// come from the same window. Only when no single window has both does it search all windows together.
func pairingFromSnapshot(s *screen.Snapshot) (code, address string) {
	for _, w := range s.Windows {
		if code, address := parsePairing(textsOf(w.Nodes)); code != "" && address != "" {
			return code, address
		}
	}
	return parsePairing(textsOf(allNodes(s)))
}

func allNodes(s *screen.Snapshot) []screen.Node {
	var out []screen.Node
	for _, w := range s.Windows {
		out = append(out, w.Nodes...)
	}
	return out
}

// textsOf gives each node's text and description as one string, the way the pairing dialog is searched.
func textsOf(nodes []screen.Node) []string {
	out := make([]string, 0, len(nodes))
	for _, n := range nodes {
		out = append(out, n.Text+" "+n.Desc)
	}
	return out
}

// parsePairing finds the six-digit pairing code and the ip:port of the pairing service in the dialog's texts.
// Either is "" when it is not there yet.
func parsePairing(texts []string) (code, address string) {
	for _, t := range texts {
		// The address is matched first and cut out, so its digits can never be taken for the code.
		if m := pairingPort.FindStringSubmatch(t); m != nil {
			if address == "" {
				address = m[1]
			}
			t = strings.Replace(t, m[1], " ", 1)
		}
		if code == "" {
			if m := pairingCode.FindStringSubmatch(t); m != nil {
				code = m[1]
			}
		}
	}
	return code, address
}
