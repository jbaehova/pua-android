package main

import (
	"fmt"
	"os"
	"os/exec"
	"path/filepath"
	"strings"

	"github.com/jbaehova/pua-android/internal/doctor"
)

// setup checks the phone and adds pua-android to the agents found on this computer. With printOnly it changes
// nothing and prints what it would run.
func setup(serial string, printOnly bool) error {
	exe, err := os.Executable()
	if err != nil {
		return err
	}
	if resolved, err := filepath.EvalSymlinks(exe); err == nil {
		exe = resolved
	}

	fmt.Println("1. Checking the phone")
	if printOnly {
		// The check itself starts adb, puts the helper on the phone and reads a screen: not something a preview does.
		fmt.Println("   would run: pua-android doctor (starts adb, puts the helper on the phone, reads one screen)")
	} else {
		checks, ok := doctor.Run(serial)
		fmt.Println(doctor.Print(checks))
		if !ok {
			fmt.Println("\nFix the failed checks above first. The agents can still be set up now.")
		}
	}
	// With several phones connected, the agent's server has to be told which one, the same way this command was.
	mcp := []string{"mcp"}
	if serial != "" {
		mcp = []string{"--serial", serial, "mcp"}
	}

	fmt.Println("\n2. Adding pua-android to your agents")
	added := 0
	// Agents with a command line for MCP servers: the name of the binary and the arguments that add a server.
	agents := []struct {
		name string
		bin  string
		has  []string
		add  []string
	}{
		{"Claude Code", "claude", []string{"mcp", "get", "pua-android"}, append([]string{"mcp", "add", "--scope", "user", "pua-android", "--", exe}, mcp...)},
		{"Codex", "codex", []string{"mcp", "get", "pua-android"}, append([]string{"mcp", "add", "pua-android", "--", exe}, mcp...)},
	}
	for _, a := range agents {
		path, err := exec.LookPath(a.bin)
		if err != nil {
			continue
		}
		command := a.bin + " " + strings.Join(a.add, " ")
		if printOnly {
			fmt.Printf("   %s: would run: %s\n", a.name, command)
			added++
			continue
		}
		if out, err := exec.Command(path, a.has...).CombinedOutput(); err == nil {
			// An entry from an earlier install may point at a binary that is gone or was moved.
			if strings.Contains(string(out), exe) {
				fmt.Printf("   %s: already set up\n", a.name)
			} else {
				fmt.Printf("   %s: already has an entry named pua-android that starts another program than %s. Remove it (%s mcp remove pua-android) and run setup again to use this one\n", a.name, exe, a.bin)
			}
			added++
			continue
		}
		if out, err := exec.Command(path, a.add...).CombinedOutput(); err != nil {
			fmt.Printf("   %s: could not add it (%s). Run it yourself: %s\n", a.name, strings.TrimSpace(string(out)), command)
			continue
		}
		fmt.Printf("   %s: added\n", a.name)
		added++
	}
	if added == 0 {
		fmt.Println("   No agent with an MCP command line was found (looked for claude and codex).")
	} else {
		fmt.Println("   Your agent asks you before each action on the phone until you allow these tools in it. The README says")
		fmt.Println("   how, under Approvals. Codex without a user to ask (codex exec) needs that step.")
	}
	fmt.Printf(`
   For Cursor and other agents, add this to their MCP settings:

   {
     "mcpServers": {
       "pua-android": { "command": %q, "args": %s }
     }
   }

3. Try it: ask your agent to "open the calculator on my phone and work out 12 times 34".
   No cable later? Run: pua-android wifi
`, exe, `["`+strings.Join(mcp, `", "`)+`"]`)
	return nil
}
