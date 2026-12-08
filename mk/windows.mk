# KeyRing agent - Windows tasks (included by the Makefile on Windows). EXPERIMENTAL: written on Linux, not yet verified on a real Windows machine.
# Needs GNU make on Windows (for example: winget install ezwinports.make) and Windows PowerShell 5.1 or newer. No administrator rights are used.
# The core agent is the default. Foreground app, idle time, screenshots and browser domains are implemented but UNVERIFIED on Windows, so they stay
# refused until "make windows-collectors-on" (a user environment variable). System logs are not offered on Windows.
#
# SHELL-NEUTRAL BY DESIGN: GNU make may run recipes through cmd.exe or, when a bash is on PATH, through bash. So every recipe is ONE plain command
# line with no shell syntax (no if, &, ;, parentheses or nested quotes), and values reach PowerShell through exported environment variables, not through
# quoting. All logic and argument validation lives in scripts/windows/keyring.ps1.

PS := powershell -NoProfile -ExecutionPolicy Bypass -File scripts/windows/keyring.ps1
WS    ?=
MSG   ?=
EMAIL ?=
export WS MSG EMAIL

.PHONY: help install-win setup-win setup setup-windows build test start stop status login logout clock-in break resume clock-out recover upload browser consents windows-collectors-on windows-collectors-off

help:
	$(PS) help

install-win:
	$(PS) install

setup-win: setup

setup:
	$(PS) setup

setup-windows: setup

build test start stop status:
	$(PS) $@

# "make login you@example.com" works as well as "make login EMAIL=you@example.com": the second word is the email, not a target.
ifeq ($(firstword $(MAKECMDGOALS)),login)
ifneq ($(word 2,$(MAKECMDGOALS)),)
EMAIL := $(word 2,$(MAKECMDGOALS))
export EMAIL
.PHONY: $(word 2,$(MAKECMDGOALS))
$(word 2,$(MAKECMDGOALS)): ;
endif
endif

login clock-in break ui:
	$(PS) $@

logout resume clock-out recover upload:
	$(PS) run $@

browser:
	$(PS) browser

windows-collectors-on:
	$(PS) collectors-on

windows-collectors-off:
	$(PS) collectors-off

consents:
	-$(PS) run apps on
	-$(PS) run domains on
	-$(PS) run screenshots on
