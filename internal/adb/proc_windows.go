//go:build windows

package adb

import (
	"os/exec"
	"syscall"
)

// hideWindow keeps adb from flashing a console window when the host runs without one, for example as an MCP
// server started by a desktop app.
func hideWindow(cmd *exec.Cmd) {
	cmd.SysProcAttr = &syscall.SysProcAttr{HideWindow: true}
}
