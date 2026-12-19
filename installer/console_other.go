//go:build !windows

package main

import "os"

func isWindows() bool { return false }

func interactive() bool {
	st, err := os.Stdin.Stat()
	return err == nil && st.Mode()&os.ModeCharDevice != 0
}

func startedByDoubleClick() bool { return false }
