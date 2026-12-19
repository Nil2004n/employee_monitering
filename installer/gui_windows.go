//go:build windows

package main

import (
	"fmt"
	"os"
	"os/exec"
	"syscall"
)

var freeConsole = kernel32.NewProc("FreeConsole")

// runHidden runs PowerShell without a console window of its own and returns its exit code.
func runHidden(ps string, args []string) int {
	if startedByDoubleClick() {
		freeConsole.Call() // the black window Windows made for this program is not needed; the wizard has its own window
	}
	cmd := exec.Command(ps, args...)
	cmd.SysProcAttr = &syscall.SysProcAttr{HideWindow: true, CreationFlags: 0x08000000} // CREATE_NO_WINDOW
	cmd.Stdout, cmd.Stderr = os.Stdout, os.Stderr
	if err := cmd.Run(); err != nil {
		if ee, ok := err.(*exec.ExitError); ok {
			return ee.ExitCode()
		}
		fmt.Fprintln(os.Stderr, "could not start PowerShell:", err)
		return 2
	}
	return 0
}
