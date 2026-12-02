# KeyRing employee agent - Linux development tasks. Run "make" for the list.
# Everything except "keyring", "install" and "uninstall" runs as your own user.

SHELL := /bin/sh
.DEFAULT_GOAL := help

ifeq ($(strip $(JAVA_HOME)),)
ifneq ($(wildcard /usr/lib/jvm/java-21-openjdk-amd64/bin/javac),)
export JAVA_HOME := /usr/lib/jvm/java-21-openjdk-amd64
endif
endif
JAVA := $(if $(JAVA_HOME),$(JAVA_HOME)/bin/java,java)
MVN  ?= $(or $(shell command -v mvn),$(HOME)/.m2/wrapper/dists/apache-maven-3.10.0/dae9a06d/bin/mvn)

VERSION := $(shell sed -n '/<artifactId>keyring-agent<\/artifactId>/{n;s/.*<version>\(.*\)<\/version>.*/\1/p;}' pom.xml)
DIST    := dist/keyring-agent-$(VERSION)-linux-$(shell uname -m)
BIN     := $(CURDIR)/$(DIST)/keyring/bin
KEYRING     ?= $(BIN)/keyring
SOURCES := $(shell find src -type f) pom.xml scripts/Package.java config/keyring.sample.properties

PROFILE := $(or $(KEYRING_HOME),$(HOME)/.keyring-agent)
CONFIG  := $(PROFILE)/keyring.properties

# System-wide install locations (override for testing: SUDO= APPDIR=... PREFIX=...)
SUDO   ?= sudo
PREFIX ?= /usr/local
APPDIR ?= /opt/keyring-agent

WS  ?=
MSG ?=

.PHONY: help build test db-test package keyring keyring-check config start stop restart \
        status logs login logout ui clock-in break resume clock-out recover upload \
        link unlink install uninstall autostart autostart-remove clean

help: ## Show this list
	@echo "KeyRing agent $(VERSION)"
	@awk -F':.*## ' '/^[a-z-]+:.*## /{printf "  make %-18s %s\n", $$1, $$2}' $(MAKEFILE_LIST)

# ---- build ----

build: ## Compile the sources
	"$(MVN)" -q compile

test: ## Run the application tests
	"$(MVN)" -B test

db-test: ## Run the database tests on a throwaway local PostgreSQL
	sh supabase/tests/run_local.sh

package: $(BIN)/keyring ## Build the package with a bundled Java runtime

# Rebuilding replaces the files a running agent was started from.
$(BIN)/keyring: $(SOURCES)
	@if pgrep -f '$(CURDIR)/dist/.*[c]om.keyring.cli.Main agent run' >/dev/null; then \
		echo "error: an agent is running from dist/. Run 'make stop' first."; exit 1; fi
	"$(JAVA)" scripts/Package.java
	@touch $@

# ---- setup ----

keyring: ## Install secret-tool system-wide (asks for your sudo password)
	@if command -v secret-tool >/dev/null; then \
		echo "secret-tool already installed: $$(command -v secret-tool)"; \
	elif command -v apt-get >/dev/null; then \
		$(SUDO) apt-get update && $(SUDO) apt-get install -y libsecret-tools gnome-keyring; \
	elif command -v dnf >/dev/null; then \
		$(SUDO) dnf install -y libsecret gnome-keyring; \
	elif command -v pacman >/dev/null; then \
		$(SUDO) pacman -S --needed --noconfirm libsecret gnome-keyring; \
	else echo "error: install libsecret's secret-tool with your package manager"; exit 1; fi
	@$(MAKE) --no-print-directory keyring-check

keyring-check: ## Check that your desktop keyring answers (reads nothing of yours)
	@command -v secret-tool >/dev/null || { echo "secret-tool is not installed: run 'make keyring'"; exit 1; }
	@if [ "$$(id -u)" = 0 ]; then echo "run 'make keyring-check' as your own user, not root"; exit 0; fi; \
	rc=0; err=$$(timeout 20 secret-tool lookup service keyring-agent account availability-check 2>&1 >/dev/null) || rc=$$?; \
	if [ $$rc = 0 ] || { [ $$rc = 1 ] && [ -z "$$err" ]; }; then echo "keyring: ready"; \
	elif [ $$rc = 124 ]; then echo "keyring: no answer, probably locked. Unlock it and retry."; exit 1; \
	else echo "keyring: not usable: $$err"; exit 1; fi

config: ## Create the settings file if missing (SUPABASE_URL=... SUPABASE_KEY=...)
	@if [ -f "$(CONFIG)" ]; then echo "config exists, left unchanged: $(CONFIG)"; else \
		mkdir -p -m 700 "$(PROFILE)" && \
		( umask 077; sed \
			$(if $(SUPABASE_URL),-e 's|^supabase.url=.*|supabase.url=$(SUPABASE_URL)|') \
			$(if $(SUPABASE_KEY),-e 's|^supabase.anon.key=.*|supabase.anon.key=$(SUPABASE_KEY)|') \
			-e 's|^auth.persist-tokens=.*|auth.persist-tokens=true|' \
			config/keyring.sample.properties > "$(CONFIG)" ) && \
		echo "created $(CONFIG)"; fi
	@if grep -qE 'YOUR_PROJECT_REF|YOUR_ANON' "$(CONFIG)"; then \
		echo "error: set supabase.url and supabase.anon.key (publishable key) in $(CONFIG)"; exit 1; fi

# ---- run ----

start: $(BIN)/keyring config ## Build if needed, check setup, start the background agent
	@$(MAKE) --no-print-directory keyring-check || \
		echo "warning: without a keyring, work times are recorded but no evidence or sign-in is stored"
	"$(KEYRING)" agent start
	@"$(KEYRING)" status
	@echo
	@echo "next: make login, then make clock-in WS=<workspace code>"

# "agent stop" returns before the process has exited, so wait for it.
stop: ## Stop the agent (does not clock you out)
	@pid=$$("$(KEYRING)" agent status 2>/dev/null | sed -n 's/.*(pid \([0-9]*\)).*/\1/p'); \
	"$(KEYRING)" agent stop || exit $$?; \
	if [ -n "$$pid" ]; then n=0; while kill -0 $$pid 2>/dev/null; do \
		n=$$((n+1)); [ $$n -le 150 ] || { echo "error: agent $$pid is still running"; exit 1; }; \
		sleep 0.2; done; fi

restart: stop start ## Stop, rebuild if needed, start

status: ## Show session, collectors and upload state
	"$(KEYRING)" status

logs: ## Follow the agent log
	tail -n 50 -f "$(PROFILE)/agent.log"

login: ## Sign in with email and password: make login EMAIL=you@example.com
	"$(KEYRING)" login $(if $(EMAIL),"$(EMAIL)")

logout: ## Remove the sign-in (pending records are kept)
	"$(KEYRING)" logout

ui: ## Open the window
	"$(BIN)/keyring-ui"

clock-in: ## Start work: make clock-in WS=DEV-WS
	@test -n "$(WS)" || { echo "usage: make clock-in WS=<workspace code>"; exit 2; }
	"$(KEYRING)" clock-in --workspace "$(WS)"

break: ## Pause collection: make break MSG="Lunch"
	@test -n "$$MSG" || { echo 'usage: make break MSG="reason"'; exit 2; }
	"$(KEYRING)" break -m "$$MSG"
# The reason reaches the shell through the environment, exactly as typed.
break: override export MSG := $(value MSG)

resume: ## End the break
	"$(KEYRING)" resume

clock-out: ## Finish work; upload follows automatically
	"$(KEYRING)" clock-out

recover: ## Acknowledge an interruption so collection may resume
	"$(KEYRING)" recover

upload: ## Retry pending uploads now
	"$(KEYRING)" upload

# ---- the "keyring" terminal command, for your user only (no sudo) ----

USERBIN ?= $(HOME)/.local/bin

link: $(BIN)/keyring ## Add the "keyring" command for your user (no sudo)
	@for f in keyring keyring-ui; do t="$(USERBIN)/$$f"; \
		if [ -e "$$t" ] && [ "$$(readlink "$$t")" != "$(BIN)/$$f" ]; then \
			echo "error: $$t already exists and was not created by this project"; exit 1; fi; done
	@mkdir -p "$(USERBIN)"
	@ln -sfn "$(BIN)/keyring" "$(USERBIN)/keyring"
	@ln -sfn "$(BIN)/keyring-ui" "$(USERBIN)/keyring-ui"
	@echo "added $(USERBIN)/keyring. Try: keyring help"
	@case ":$$PATH:" in *":$(USERBIN):"*) ;; *) echo "note: add $(USERBIN) to your PATH";; esac

unlink: ## Remove the user-level "keyring" command
	@for f in keyring keyring-ui; do t="$(USERBIN)/$$f"; \
		if [ "$$(readlink "$$t")" = "$(BIN)/$$f" ]; then rm -f "$$t"; echo "removed $$t"; fi; done

# ---- system-wide ----

install: $(BIN)/keyring ## Install the keyring and keyring-ui commands for all users (sudo)
	@case "$(APPDIR)" in /*/keyring-agent) ;; *) echo "error: APPDIR must be an absolute path ending in /keyring-agent"; exit 1;; esac
	@if [ -e "$(APPDIR)" ] && [ ! -x "$(APPDIR)/bin/keyring" ]; then \
		echo "error: $(APPDIR) exists and is not a KeyRing install"; exit 1; fi
	@for f in keyring keyring-ui; do t="$(PREFIX)/bin/$$f"; \
		if [ -e "$$t" ] && [ "$$(readlink "$$t")" != "$(APPDIR)/bin/$$f" ]; then \
			echo "error: $$t exists and was not created by this install"; exit 1; fi; done
	@if pgrep -f '$(APPDIR)/.*[c]om.keyring.cli.Main agent run' >/dev/null; then \
		echo "error: stop the installed agent first (keyring agent stop)"; exit 1; fi
	$(SUDO) rm -rf "$(APPDIR)"
	$(SUDO) mkdir -p "$(APPDIR)" "$(PREFIX)/bin"
	$(SUDO) cp -R "$(DIST)/keyring/." "$(APPDIR)/"
	$(SUDO) chmod -R a+rX,go-w "$(APPDIR)"
	$(SUDO) ln -sfn "$(APPDIR)/bin/keyring" "$(PREFIX)/bin/keyring"
	$(SUDO) ln -sfn "$(APPDIR)/bin/keyring-ui" "$(PREFIX)/bin/keyring-ui"
	@echo "installed: keyring and keyring-ui. Each user keeps their own settings and records in ~/.keyring-agent."

uninstall: ## Remove the system-wide commands (keeps every user's data)
	@if pgrep -f '$(APPDIR)/.*[c]om.keyring.cli.Main agent run' >/dev/null; then \
		echo "error: stop the installed agent first (keyring agent stop)"; exit 1; fi
	@for f in keyring keyring-ui; do t="$(PREFIX)/bin/$$f"; \
		if [ "$$(readlink "$$t")" = "$(APPDIR)/bin/$$f" ]; then $(SUDO) rm -f "$$t"; fi; done
	@case "$(APPDIR)" in /*/keyring-agent) ;; *) echo "error: refusing to remove $(APPDIR)"; exit 1;; esac
	@if [ -x "$(APPDIR)/bin/keyring" ]; then $(SUDO) rm -rf "$(APPDIR)"; fi
	@echo "removed. Run 'keyring agent uninstall' beforehand if you enabled start at login."

autostart: $(BIN)/keyring ## Start the agent at your desktop login (KEYRING=/usr/local/bin/keyring if installed)
	"$(KEYRING)" agent install

autostart-remove: ## Remove the login startup files
	"$(KEYRING)" agent uninstall

clean: ## Delete build output (never your records)
	@if pgrep -f '$(CURDIR)/dist/.*[c]om.keyring.cli.Main agent run' >/dev/null; then \
		echo "error: an agent is running from dist/. Run 'make stop' first."; exit 1; fi
	rm -rf target dist
