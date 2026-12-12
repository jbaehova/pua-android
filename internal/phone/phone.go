// Package phone connects to the phone-side server: it deploys the embedded server jar with adb, starts it, and
// sends JSON requests over a forwarded socket.
package phone

import (
	"bufio"
	"crypto/sha256"
	_ "embed"
	"encoding/hex"
	"encoding/json"
	"fmt"
	"net"
	"os"
	"path/filepath"
	"strconv"
	"strings"
	"sync"
	"time"

	"github.com/jbaehova/pua-android/internal/adb"
	"github.com/jbaehova/pua-android/internal/policy"
	"github.com/jbaehova/pua-android/internal/store"
)

// ServerVersion must match dev.pua.server.Main.VERSION in the jar.
const ServerVersion = "0.1.0"

const (
	socketName = "pua-android"
	remoteDir  = "/data/local/tmp"
	remoteLog  = remoteDir + "/pua-server.log"
	// idleMs is how long the phone-side server stays up without a client.
	idleMs = 60_000
)

//go:embed pua-server.jar
var serverJar []byte

// Error is an error from the phone-side server or from connecting to it. Code is stable, for example
// "label_not_found", "needs_owner", "blocked_app", "ui_automation_busy", "timeout". "disconnected" means the
// request was never sent, so it is safe to reconnect and retry. "connection_lost" means the connection dropped
// after the request was sent, so the action may have happened.
type Error struct {
	Code    string
	Message string
	Hint    string
}

func (e *Error) Error() string { return e.Message }

// Hello is the server's answer to "hello".
type Hello struct {
	Version      string `json:"version"`
	SDK          int    `json:"sdk"`
	Release      string `json:"release"`
	Model        string `json:"model"`
	Manufacturer string `json:"manufacturer"`
	Width        int    `json:"width"`
	Height       int    `json:"height"`
	DPI          int    `json:"dpi"`
	AgentDisplay int    `json:"agentDisplay"`
	StartedAt    int64  `json:"startedAt"`
	Build        string `json:"build"`
}

type response struct {
	ID     int64           `json:"id"`
	Result json.RawMessage `json:"result"`
	Error  *struct {
		Code    string `json:"code"`
		Message string `json:"message"`
	} `json:"error"`
}

type reply struct {
	result json.RawMessage
	err    error
}

// Phone is a live connection to one phone's server.
type Phone struct {
	// Serial is the adb serial in use (USB serial or Wi-Fi address).
	Serial string
	Hello  Hello

	mu      sync.Mutex
	conn    net.Conn
	nextID  int64
	pending map[int64]chan reply
}

// Connect picks the phone (see adb.PickDevice), starts the server when needed, replaces a server from another
// build, and sends the owner's policy.
func Connect(serial string) (*Phone, error) {
	picked, err := adb.PickDevice(serial)
	if err != nil {
		return nil, err
	}
	p := &Phone{Serial: picked, pending: map[int64]chan reply{}}
	if err := p.open(); err != nil {
		p.Close()
		return nil, err
	}
	// The owner's limits go to the phone side before any action, on every connection. A config file that
	// cannot be used stops here: running with only the defaults would drop the owner's own limits.
	limits, err := policy.Read()
	if err != nil {
		p.Close()
		return nil, &Error{Code: "bad_config", Message: err.Error(), Hint: "Fix or remove the file, then try again"}
	}
	if _, err := p.Call("policy", limits, 0); err != nil {
		p.Close()
		return nil, err
	}
	return p, nil
}

// FromConn wraps an already open connection to a phone-side server, without adb. Tests use it with a fake
// server on the other end.
func FromConn(conn net.Conn, hello Hello) *Phone {
	p := &Phone{Serial: "test", Hello: hello, pending: map[int64]chan reply{}, conn: conn}
	go p.read(conn)
	return p
}

func jarHash() string {
	sum := sha256.Sum256(serverJar)
	return hex.EncodeToString(sum[:])[:10]
}

func (p *Phone) hello() (Hello, bool) {
	var h Hello
	if err := p.CallInto("hello", nil, 5*time.Second, &h); err != nil {
		return h, false
	}
	return h, true
}

func (p *Phone) open() error {
	if p.tryConnect() {
		if h, ok := p.hello(); ok && h.Version == ServerVersion && h.Build == jarHash() {
			p.Hello = h
			return nil
		}
		// A server from another build: ask it to release its display and exit, then start ours.
		p.Call("shutdown", nil, 3*time.Second)
		p.Close()
		time.Sleep(500 * time.Millisecond)
	}
	if err := p.start(); err != nil {
		return err
	}
	for i := 0; i < 50; i++ {
		if p.tryConnect() {
			if h, ok := p.hello(); ok {
				p.Hello = h
				return nil
			}
			p.Close()
		}
		time.Sleep(100 * time.Millisecond)
	}
	log, _ := adb.Shell(p.Serial, "cat "+remoteLog+" 2>/dev/null | tail -5")
	if strings.Contains(log, "ui_automation_busy") || strings.Contains(log, "already registered") {
		return &Error{
			Code:    "ui_automation_busy",
			Message: "another tool is using UI automation on the phone",
			Hint:    "Stop other phone tools first (uiautomator, mobile-mcp, agent-device, Appium), or run: pua-android doctor",
		}
	}
	return &Error{Code: "server_start_failed", Message: "the phone-side server did not start. Log:\n" + strings.TrimSpace(log)}
}

// start pushes the server jar when this build is not on the phone yet, and starts it in the background.
func (p *Phone) start() error {
	hash := jarHash()
	remote := fmt.Sprintf("%s/pua-server-%s-%s.jar", remoteDir, ServerVersion, hash)
	present, err := adb.Shell(p.Serial, "[ -f "+remote+" ] && echo yes || echo no")
	if err != nil {
		return err
	}
	if present != "yes" {
		local, err := localJar(hash)
		if err != nil {
			return err
		}
		adb.Shell(p.Serial, "rm -f "+remoteDir+"/pua-server-*.jar")
		if _, err := adb.Run(p.Serial, 60*time.Second, "push", local, remote); err != nil {
			return err
		}
	}
	// The server puts everything back when it ends. When it is killed it cannot, and apps would stay silent until
	// the next session: so the shell that started it runs it once more, only to put things right.
	run := fmt.Sprintf("app_process / dev.pua.server.Main --socket %s", socketName)
	cmd := fmt.Sprintf("CLASSPATH=%s nohup sh -c '%s --idle-ms %d --build %s || %s --recover' > %s 2>&1 &",
		remote, run, idleMs, hash, run, remoteLog)
	_, err = adb.Run(p.Serial, 0, "shell", cmd)
	return err
}

// localJar writes the embedded jar to the cache directory, since adb push needs a file.
func localJar(hash string) (string, error) {
	dir := store.CacheDir()
	if err := os.MkdirAll(dir, 0o755); err != nil {
		return "", err
	}
	path := filepath.Join(dir, "pua-server-"+hash+".jar")
	if info, err := os.Stat(path); err == nil && info.Size() == int64(len(serverJar)) {
		return path, nil
	}
	if err := os.WriteFile(path, serverJar, 0o644); err != nil {
		return "", err
	}
	return path, nil
}

func (p *Phone) forwardPort() (int, error) {
	list, err := adb.Run("", 0, "forward", "--list")
	if err != nil {
		return 0, err
	}
	for _, line := range strings.Split(list, "\n") {
		f := strings.Fields(line)
		if len(f) >= 3 && f[0] == p.Serial && f[2] == "localabstract:"+socketName && strings.HasPrefix(f[1], "tcp:") {
			if port, err := strconv.Atoi(f[1][4:]); err == nil {
				return port, nil
			}
		}
	}
	out, err := adb.Run(p.Serial, 0, "forward", "tcp:0", "localabstract:"+socketName)
	if err != nil {
		return 0, err
	}
	return strconv.Atoi(strings.TrimSpace(out))
}

// tryConnect opens the socket. adb accepts the TCP connection even when nothing listens on the phone, so
// callers check with hello.
func (p *Phone) tryConnect() bool {
	p.Close()
	port, err := p.forwardPort()
	if err != nil {
		return false
	}
	conn, err := net.DialTimeout("tcp", net.JoinHostPort("127.0.0.1", strconv.Itoa(port)), 3*time.Second)
	if err != nil {
		return false
	}
	if tcp, ok := conn.(*net.TCPConn); ok {
		tcp.SetNoDelay(true)
	}
	p.mu.Lock()
	p.conn = conn
	p.mu.Unlock()
	go p.read(conn)
	return true
}

// read delivers responses to their callers until the connection ends, then fails whatever is still waiting.
func (p *Phone) read(conn net.Conn) {
	r := bufio.NewReaderSize(conn, 1<<16)
	for {
		line, err := r.ReadBytes('\n')
		if len(line) > 1 {
			var msg response
			if json.Unmarshal(line, &msg) == nil {
				p.mu.Lock()
				ch := p.pending[msg.ID]
				delete(p.pending, msg.ID)
				p.mu.Unlock()
				if ch != nil {
					if msg.Error != nil {
						ch <- reply{err: &Error{Code: msg.Error.Code, Message: msg.Error.Message}}
					} else {
						ch <- reply{result: msg.Result}
					}
				}
			}
		}
		if err != nil {
			break
		}
	}
	p.mu.Lock()
	if p.conn == conn {
		p.conn = nil
	}
	for id, ch := range p.pending {
		// The request was sent, so the action may have happened on the phone. Callers must not repeat it blindly.
		ch <- reply{err: &Error{
			Code:    "connection_lost",
			Message: "the phone connection dropped during this action, so it may or may not have happened. Observe the screen before trying again",
		}}
		delete(p.pending, id)
	}
	p.mu.Unlock()
}

// Call sends one request and returns the raw result. A zero timeout means 30 seconds. Server errors and a lost
// connection come back as *Error.
func (p *Phone) Call(method string, params any, timeout time.Duration) (json.RawMessage, error) {
	if timeout == 0 {
		timeout = 30 * time.Second
	}
	if params == nil {
		params = struct{}{}
	}
	p.mu.Lock()
	conn := p.conn
	if conn == nil {
		p.mu.Unlock()
		return nil, &Error{Code: "disconnected", Message: "not connected to the phone"}
	}
	p.nextID++
	id := p.nextID
	ch := make(chan reply, 1)
	p.pending[id] = ch
	p.mu.Unlock()

	line, err := json.Marshal(map[string]any{"id": id, "method": method, "params": params})
	if err == nil {
		_, err = conn.Write(append(line, '\n'))
	}
	if err != nil {
		p.mu.Lock()
		delete(p.pending, id)
		p.mu.Unlock()
		return nil, &Error{Code: "disconnected", Message: "could not send to the phone: " + err.Error()}
	}
	select {
	case r := <-ch:
		return r.result, r.err
	case <-time.After(timeout):
		p.mu.Lock()
		delete(p.pending, id)
		p.mu.Unlock()
		return nil, &Error{Code: "timeout", Message: fmt.Sprintf("%s took longer than %d ms", method, timeout.Milliseconds())}
	}
}

// CallInto is Call followed by json.Unmarshal into out.
func (p *Phone) CallInto(method string, params any, timeout time.Duration, out any) error {
	raw, err := p.Call(method, params, timeout)
	if err != nil {
		return err
	}
	if out == nil {
		return nil
	}
	return json.Unmarshal(raw, out)
}

// Close closes the socket. The server keeps running until its idle timeout.
func (p *Phone) Close() {
	p.mu.Lock()
	conn := p.conn
	p.conn = nil
	p.mu.Unlock()
	if conn != nil {
		conn.Close()
	}
}

// WaitForCleanup waits until the server process and its SurfaceFlinger layers are gone.
func (p *Phone) WaitForCleanup(timeout time.Duration) bool {
	deadline := time.Now().Add(timeout)
	for time.Now().Before(deadline) {
		out, _ := adb.Shell(p.Serial, "ps -A -o ARGS | grep -c '^app_process / dev.pua.server'; dumpsys SurfaceFlinger --list | grep -c pua-android; true")
		f := strings.Fields(out)
		if len(f) >= 2 && f[0] == "0" && f[1] == "0" {
			return true
		}
		time.Sleep(250 * time.Millisecond)
	}
	return false
}
