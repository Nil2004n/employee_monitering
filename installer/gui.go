package main

// Double-click mode. setup.exe embeds the wizard (gui/setup-gui.ps1, Windows PowerShell 5.1 + WinForms) and starts it.
// The wizard runs the same keyring.ps1 steps as the CLI mode and the Makefile; see the comments in that file for its rules.

import (
	_ "embed"
	"fmt"
	"os"
	"path/filepath"
)

//go:embed gui/setup-gui.ps1
var guiScript string

// guiArgs is the PowerShell command line for the wizard. The folder is passed as one argument; nothing is built through a shell.
func guiArgs(script, root string) []string {
	return []string{"-NoProfile", "-STA", "-ExecutionPolicy", "Bypass", "-File", script, "-Root", root}
}

// wantsGUI: no options at all means "the person double-clicked it" (or typed setup.exe alone): open the window.
func wantsGUI(args []string) bool {
	if len(args) == 0 {
		return true
	}
	return len(args) == 1 && args[0] == "--gui"
}

// runGUI writes the wizard to a private temporary folder, runs it, waits for it and removes it.
func runGUI(root, ps string) int {
	dir, err := os.MkdirTemp("", "keyring-setup-")
	if err != nil {
		fmt.Fprintln(os.Stderr, "error: cannot create a temporary folder:", err)
		return 2
	}
	defer os.RemoveAll(dir)
	script := filepath.Join(dir, "setup-gui.ps1")
	if err := os.WriteFile(script, []byte(guiScript), 0o600); err != nil {
		fmt.Fprintln(os.Stderr, "error: cannot write the wizard:", err)
		return 2
	}
	return runHidden(ps, guiArgs(script, root))
}
