# KeyRing agent tasks. Run "make" for the list.  First time on a machine:  make setup
# One entry point for every OS. The OS is detected here and only that OS's task file is read:
#   Linux (X11)   -> mk/linux.mk    (supported: the existing, verified path)
#   Windows       -> mk/windows.mk  (EXPERIMENTAL: written on Linux, never run on Windows; collectors are not available)
#   macOS         -> not provided yet
# The explicit names work on the matching OS only: make setup-linux, make setup-windows.

.DEFAULT_GOAL := help

ifeq ($(OS),Windows_NT)
HOST_OS := windows
else
SHELL := /bin/sh
UNAME_S := $(shell uname -s 2>/dev/null)
ifeq ($(UNAME_S),Linux)
HOST_OS := linux
else ifeq ($(UNAME_S),Darwin)
HOST_OS := macos
else
HOST_OS := other
endif
endif

ifeq ($(HOST_OS),linux)
include mk/linux.mk
else ifeq ($(HOST_OS),windows)
include mk/windows.mk
else
.PHONY: help setup
help setup:
	@echo "KeyRing: this OS ($(HOST_OS)) has no make tasks yet. Declared targets: Linux x86_64, Windows 11 x64 (experimental), macOS Apple Silicon (not yet)."; exit 2
endif

# Names for an OS other than this one refuse clearly instead of running the wrong thing.
ifneq ($(HOST_OS),linux)
.PHONY: setup-linux
setup-linux:
	@echo "error: setup-linux is for Linux; this is $(HOST_OS). Use: make setup"; exit 2
endif
ifneq ($(HOST_OS),windows)
.PHONY: setup-windows setup-win install-win
setup-windows setup-win install-win:
	@echo "error: $@ is for Windows; this is $(HOST_OS). Use: make setup"; exit 2
endif
