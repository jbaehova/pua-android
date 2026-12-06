package phone

import (
	"bufio"
	"encoding/json"
	"errors"
	"net"
	"testing"
	"time"
)

// fakeServer answers requests on the other end of a pipe, the way the phone-side server does.
func fakeServer(t *testing.T, handle func(method string, params json.RawMessage) (any, *Error, bool)) *Phone {
	t.Helper()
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
				ID     int64           `json:"id"`
				Method string          `json:"method"`
				Params json.RawMessage `json:"params"`
			}
			if json.Unmarshal(line, &req) != nil {
				continue
			}
			result, rpcErr, hangUp := handle(req.Method, req.Params)
			if hangUp {
				server.Close()
				return
			}
			resp := map[string]any{"id": req.ID}
			if rpcErr != nil {
				resp["error"] = map[string]string{"code": rpcErr.Code, "message": rpcErr.Message}
			} else {
				resp["result"] = result
			}
			b, _ := json.Marshal(resp)
			server.Write(append(b, '\n'))
		}
	}()
	return FromConn(client, Hello{AgentDisplay: 7})
}

func TestCallReturnsResult(t *testing.T) {
	p := fakeServer(t, func(method string, params json.RawMessage) (any, *Error, bool) {
		if method != "hello" {
			t.Errorf("method = %q", method)
		}
		return map[string]any{"version": "0.1.0", "sdk": 37}, nil, false
	})
	var h Hello
	if err := p.CallInto("hello", nil, time.Second, &h); err != nil {
		t.Fatal(err)
	}
	if h.Version != "0.1.0" || h.SDK != 37 {
		t.Errorf("hello = %+v", h)
	}
}

func TestCallReturnsServerError(t *testing.T) {
	p := fakeServer(t, func(string, json.RawMessage) (any, *Error, bool) {
		return nil, &Error{Code: "needs_owner", Message: "ask the owner"}, false
	})
	_, err := p.Call("act", map[string]any{"ref": 1}, time.Second)
	var pe *Error
	if !errors.As(err, &pe) || pe.Code != "needs_owner" || pe.Message != "ask the owner" {
		t.Fatalf("err = %v", err)
	}
}

// A connection that drops after the request was sent must not look like one that was never open: the action
// may have happened, so callers must not retry it blindly.
func TestConnectionLostDuringCall(t *testing.T) {
	p := fakeServer(t, func(string, json.RawMessage) (any, *Error, bool) { return nil, nil, true })
	_, err := p.Call("act", map[string]any{"ref": 1}, 2*time.Second)
	var pe *Error
	if !errors.As(err, &pe) || pe.Code != "connection_lost" {
		t.Fatalf("err = %v, want connection_lost", err)
	}
	// The connection is gone now, so the next call was never sent and is safe to retry.
	deadline := time.Now().Add(time.Second)
	for {
		_, err = p.Call("observe", nil, time.Second)
		if errors.As(err, &pe) && pe.Code == "disconnected" {
			break
		}
		if time.Now().After(deadline) {
			t.Fatalf("err = %v, want disconnected", err)
		}
		time.Sleep(10 * time.Millisecond)
	}
}

func TestCallTimesOut(t *testing.T) {
	block := make(chan struct{})
	t.Cleanup(func() { close(block) })
	p := fakeServer(t, func(string, json.RawMessage) (any, *Error, bool) {
		<-block
		return nil, nil, true
	})
	_, err := p.Call("wait", nil, 50*time.Millisecond)
	var pe *Error
	if !errors.As(err, &pe) || pe.Code != "timeout" {
		t.Fatalf("err = %v, want timeout", err)
	}
}

func TestCallAfterClose(t *testing.T) {
	p := fakeServer(t, func(string, json.RawMessage) (any, *Error, bool) { return map[string]any{}, nil, false })
	p.Close()
	_, err := p.Call("observe", nil, time.Second)
	var pe *Error
	if !errors.As(err, &pe) || pe.Code != "disconnected" {
		t.Fatalf("err = %v, want disconnected", err)
	}
}
