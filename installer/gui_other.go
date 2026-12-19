//go:build !windows

package main

import (
	"os"
	"os/exec"
)

// runHidden exists so the package builds everywhere; the wizard itself is Windows-only (main refuses earlier).
func runHidden(ps string, args []string) int {
	cmd := exec.Command(ps, args...)
	cmd.Stdout, cmd.Stderr = os.Stdout, os.Stderr
	if err := cmd.Run(); err != nil {
		if ee, ok := err.(*exec.ExitError); ok {
			return ee.ExitCode()
		}
		return 2
	}
	return 0
}
