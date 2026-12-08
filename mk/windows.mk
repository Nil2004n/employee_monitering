# KeyRing agent - Windows tasks (included by the Makefile on Windows). EXPERIMENTAL: written on Linux, NEVER RUN ON WINDOWS.
# Needs GNU make on Windows (for example: winget install ezwinports.make) and PowerShell 5.1+. No administrator rights are used.
# The core agent is the default. Foreground app, idle time, screenshots and browser domains are implemented but UNVERIFIED on Windows, so they stay
# refused until "make windows-collectors-on" (a user environment variable). System logs are not offered on Windows.
# Every task delegates to scripts/windows/keyring.ps1 so there is no shell-quoting logic here.

PS := powershell -NoProfile -ExecutionPolicy Bypass -File scripts/windows/keyring.ps1
WS  ?=
MSG ?=

.PHONY: help install-win setup-win setup setup-windows build test start stop status login logout clock-in break resume clock-out recover upload browser consents windows-collectors-on windows-collectors-off

help: ## Show this list
	@echo KeyRing agent (Windows, experimental, unverified)
	@echo   make install-win  install JDK 21, Maven, Firefox if missing
	@echo   make setup-win    (same as make setup)
	@echo   make setup        build the package, add the keyring command for your user, create the settings file
	@echo   make start/stop/status
	@echo   make login EMAIL=you@example.com
	@echo   make clock-in WS=workspace-code / break MSG="reason" / resume / clock-out
	@echo   make upload / recover / test
	@echo   make browser      register the browser host (Chrome, Edge, Firefox) and print the one step each browser needs
	@echo   make windows-collectors-on / -off   allow or disallow the UNVERIFIED Windows collectors (off by default)
	@echo   make consents     review and accept apps, domains, screenshots one by one

install-win: ## Install the build tools if missing: JDK 21, Maven, Firefox (winget; may show one administrator prompt for the JDK)
	$(PS) install

setup-win: setup

setup: ## Build, add the keyring command (user PATH), create the settings file
	$(PS) setup

setup-windows: setup

build test:
	$(PS) $@

start stop status:
	$(PS) $@

# "make login you@example.com" works as well as "make login EMAIL=you@example.com": the second word is the email, not a target.
ifeq ($(firstword $(MAKECMDGOALS)),login)
ifneq ($(word 2,$(MAKECMDGOALS)),)
EMAIL ?= $(word 2,$(MAKECMDGOALS))
.PHONY: $(word 2,$(MAKECMDGOALS))
$(word 2,$(MAKECMDGOALS)): ; @:
endif
endif

login:
	$(PS) run login $(if $(EMAIL),"$(EMAIL)")

logout resume clock-out recover upload:
	$(PS) run $@

clock-in:
	@if "$(WS)"=="" (echo usage: make clock-in WS=workspace-code & exit /b 2)
	$(PS) run clock-in --workspace "$(WS)"

break:
	@if "$(MSG)"=="" (echo usage: make break MSG="reason" & exit /b 2)
	$(PS) run break -m "$(MSG)"

browser:
	$(PS) browser

windows-collectors-on windows-collectors-off:
	$(PS) $(subst windows-,,$@)

consents:
	-$(PS) run apps on
	-$(PS) run domains on
	-$(PS) run screenshots on
