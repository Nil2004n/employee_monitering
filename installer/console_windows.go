//go:build windows

package main

import (
	"os"
	"syscall"
	"unsafe"
)

var (
	kernel32           = syscall.NewLazyDLL("kernel32.dll")
	getConsoleMode     = kernel32.NewProc("GetConsoleMode")
	getConsoleProcList = kernel32.NewProc("GetConsoleProcessList")
)

func isWindows() bool { return true }

// interactive: stdin is a real console, so questions and consent prompts can be answered.
func interactive() bool {
	var mode uint32
	r, _, _ := getConsoleMode.Call(os.Stdin.Fd(), uintptr(unsafe.Pointer(&mode)))
	return r != 0
}

// startedByDoubleClick: this program is the only process on its console, so Windows made the window for it and it will vanish on exit.
func startedByDoubleClick() bool {
	var ids [4]uint32
	n, _, _ := getConsoleProcList.Call(uintptr(unsafe.Pointer(&ids[0])), uintptr(len(ids)))
	return n == 1
}
