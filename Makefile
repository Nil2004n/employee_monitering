# KeyRing employee agent - Linux development tasks. Run "make" for the list.  First time on a machine: "make setup".
# Everything except "deps" (package installation), "keyring", "install" and "uninstall" runs as your own user.

SHELL := /bin/sh
.DEFAULT_GOAL := help

ifeq ($(strip $(JAVA_HOME)),)
ifneq ($(wildcard /usr/lib/jvm/java-21-openjdk-amd64/bin/javac),)
export JAVA_HOME := /usr/lib/jvm/java-21-openjdk-amd64
endif
endif
JAVA := $(if $(JAVA_HOME),$(JAVA_HOME)/bin/java,java)
MVN  ?= $(or $(shell command -v mvn),$(HOME)/.m2/wrapper/dists/apache-maven-3.10.0/dae9a06d/bin/mvn)
export MVN   # scripts/Package.java uses the same Maven this Makefile found

# The project's PUBLIC Supabase settings (URL and PUBLISHABLE key) live in one checked-in file that the web app also uses; "make config" reuses them so the agent needs
# no manual editing. Only an sb_publishable_ key is ever taken from it, never a placeholder, and anything passed on the command line or in the environment wins.
PUBLIC_CFG := web/supabase.public.js
SUPABASE_URL ?= $(shell sed -n 's/^export const SUPABASE_URL = "\(https:[^"]*\)";.*/\1/p' $(PUBLIC_CFG) 2>/dev/null)
SUPABASE_KEY ?= $(shell sed -n 's/^export const SUPABASE_PUBLISHABLE_KEY = "\(sb_publishable_[A-Za-z0-9_-]*\)";.*/\1/p' $(PUBLIC_CFG) 2>/dev/null | grep -v -E 'REPLACE|PLACEHOLDER')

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

.PHONY: help setup deps deps-check build test db-test package keyring keyring-check config start stop restart \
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

# ---- one step: install what is missing, build, add the command, create the settings ----

# Required to build and run: a JDK 21+ with jpackage, Maven, and the desktop keyring tool. Needed by collectors (reported, not required to build):
# xprop (application usage) and xprintidle (idle time). Chromium and its extension (browser domains) are optional and are NOT installed here.
deps-check: ## Report which build and runtime tools are present (changes nothing)
	@bad=0; 	jdk="$(if $(JAVA_HOME),$(JAVA_HOME)/bin/,)"; 	if [ -x "$${jdk}jpackage" ] && [ -x "$${jdk}javac" ] && [ "$$("$${jdk}javac" -version 2>&1 | sed -n 's/^javac \([0-9]*\).*/\1/p')" -ge 21 ] 2>/dev/null; then 		echo "  ok       JDK $$("$${jdk}javac" -version 2>&1) with jpackage ($${jdk:-PATH})"; 	else echo "  MISSING  JDK 21 or newer with jpackage (package: openjdk-21-jdk)"; bad=1; fi; 	if [ -x "$(MVN)" ]; then echo "  ok       Maven ($(MVN))"; else echo "  MISSING  Maven (package: maven)"; bad=1; fi; 	if command -v secret-tool >/dev/null; then echo "  ok       secret-tool (desktop keyring)"; else echo "  MISSING  secret-tool (packages: libsecret-tools gnome-keyring)"; bad=1; fi; 	if command -v xprop >/dev/null; then echo "  ok       xprop (application monitoring)"; else echo "  missing  xprop: application monitoring cannot read the foreground app (package: x11-utils)"; fi; 	if command -v xprintidle >/dev/null; then echo "  ok       xprintidle (idle-time monitoring)"; else echo "  missing  xprintidle: idle time would read 'unknown' (package: xprintidle)"; fi; 	if command -v chromium >/dev/null || command -v chromium-browser >/dev/null || command -v google-chrome >/dev/null; then echo "  ok       a Chromium-family browser (optional, for browser domains)"; else echo "  optional no Chromium-family browser found (only needed for browser-domain monitoring)"; fi; 	exit $$bad

deps: ## Install whatever deps-check reports missing, with your package manager (asks for your sudo password)
	@set -e; apt=""; dnf=""; pac=""; 	jdk="$(if $(JAVA_HOME),$(JAVA_HOME)/bin/,)"; 	if ! { [ -x "$${jdk}jpackage" ] && [ -x "$${jdk}javac" ] && [ "$$("$${jdk}javac" -version 2>&1 | sed -n 's/^javac \([0-9]*\).*/\1/p')" -ge 21 ] 2>/dev/null; }; then 		apt="$$apt openjdk-21-jdk"; dnf="$$dnf java-21-openjdk-devel"; pac="$$pac jdk21-openjdk"; fi; 	[ -x "$(MVN)" ] || { apt="$$apt maven"; dnf="$$dnf maven"; pac="$$pac maven"; }; 	command -v secret-tool >/dev/null || { apt="$$apt libsecret-tools gnome-keyring"; dnf="$$dnf libsecret gnome-keyring"; pac="$$pac libsecret gnome-keyring"; }; 	command -v xprop >/dev/null || { apt="$$apt x11-utils"; dnf="$$dnf xorg-x11-utils"; pac="$$pac xorg-xprop"; }; 	command -v xprintidle >/dev/null || { apt="$$apt xprintidle"; dnf="$$dnf xprintidle"; }; 	if [ -z "$$apt$$dnf$$pac" ]; then echo "all tools are already installed"; 	elif command -v apt-get >/dev/null; then echo "installing:$$apt"; $(SUDO) apt-get update && $(SUDO) apt-get install -y $$apt; 	elif command -v dnf >/dev/null; then echo "installing:$$dnf"; $(SUDO) dnf install -y $$dnf; 	elif command -v pacman >/dev/null; then echo "installing:$$pac"; $(SUDO) pacman -S --needed --noconfirm $$pac; 		command -v xprintidle >/dev/null || echo "note: xprintidle is in the AUR on Arch; install it with your AUR helper"; 	else echo "error: no supported package manager found. Install: JDK 21 with jpackage, Maven, secret-tool, xprop, xprintidle"; exit 1; fi
	@$(MAKE) --no-print-directory deps-check

setup: ## ONE STEP: install missing tools, build the package, add the keyring command, create the settings file
	@echo "== 1/4 tools"; $(MAKE) --no-print-directory deps
	@echo "== 2/4 build (this replaces dist/; a running agent is stopped first and started again afterwards, nothing is clocked out)"; 	running=0; if pgrep -f '$(CURDIR)/dist/.*[c]om.keyring.cli.Main agent run' >/dev/null; then running=1; $(MAKE) --no-print-directory stop || exit $$?; fi; 	$(MAKE) --no-print-directory package || { rc=$$?; [ $$running = 1 ] && echo "note: the agent was stopped for the build; start it with: make start"; exit $$rc; }; 	echo "== 3/4 the keyring command, and the settings file"; 	$(MAKE) --no-print-directory link config || { rc=$$?; [ $$running = 1 ] && echo "note: the agent was stopped for the build; start it with: make start"; exit $$rc; }; 	if [ $$running = 1 ]; then echo "== restarting the agent"; $(MAKE) --no-print-directory start; fi
	@echo "== 4/4 check"; $(MAKE) --no-print-directory keyring-check || true
	@echo
	@echo "Done. Next:  make start   (if the agent is not running)  ->  make login EMAIL=you@example.com  ->  make clock-in WS=<workspace code>"
	@echo "Optional:    make test   (runs the application tests);  keyring screenshots|monitor|activity|apps|domains on   (each asks for your consent)"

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

# "make login you@example.com" works as well as "make login EMAIL=you@example.com": the second word is taken as the email, and is not treated as a target.
ifeq ($(firstword $(MAKECMDGOALS)),login)
ifneq ($(word 2,$(MAKECMDGOALS)),)
EMAIL ?= $(word 2,$(MAKECMDGOALS))
.PHONY: $(word 2,$(MAKECMDGOALS))
$(word 2,$(MAKECMDGOALS)): ; @:
endif
endif

login: ## Sign in with email and password: make login you@example.com  (or EMAIL=you@example.com)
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
