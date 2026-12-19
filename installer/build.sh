#!/bin/sh
# Builds setup.exe (Windows x64) in the repository root. Needs Go; runs on Linux, macOS or Windows (Git Bash).
# Reproducible: stdlib only, -trimpath, no build ids from the machine. The version is the git commit.
set -eu
cd "$(dirname "$0")"
v="$(git describe --always --dirty 2>/dev/null || echo dev)"
GOOS=windows GOARCH=amd64 CGO_ENABLED=0 go build -trimpath -buildvcs=false -ldflags "-s -w -X main.version=$v" -o ../setup.exe .
ls -l ../setup.exe
