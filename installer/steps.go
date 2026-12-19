package main

// What setup.exe does, as data. Nothing here touches the machine: main.go runs the plan.
// Every step is one action of scripts/windows/keyring.ps1, the same script the Makefile's Windows targets call,
// so setup.exe and "make ..." can never drift into doing different things.

import (
	"fmt"
	"strings"
)

type step struct {
	ID    string
	Title string
	Args  []string // arguments after -File keyring.ps1
	Env   []string // extra KEY=VALUE for this step only
	Fatal bool     // a failure stops the run (nothing later can work)
}

type options struct {
	SkipInstall bool
	NoBrowser   bool
	NoStart     bool
	UI          bool
	Login       string // email handed to the sign-in step; "" lets keyring ask for it
	LoginNow    bool   // include the sign-in step
	Consents    bool
	DryRun      bool
	NoPause     bool
	Only        []string
	Help        bool

	decidedConsents, decidedLogin, decidedUI bool
}

// knownSteps lists every step id, in the order they can run.
var knownSteps = []string{"install", "setup", "collectors", "browser", "start", "consents", "login", "ui", "status", "stop"}

func isKnown(id string) bool {
	for _, k := range knownSteps {
		if k == id {
			return true
		}
	}
	return false
}

// plan turns the options into the ordered list of steps. The default is the Makefile's quick start:
// install tools, build and set up, register the browsers, start the agent.
func plan(o options) ([]step, error) {
	all := map[string]step{
		"install":    {"install", "Check the build tools and install what is missing (JDK 21, Maven, Firefox)", []string{"install"}, nil, true},
		"setup":      {"setup", "Build the package, add the keyring command for your user, write the settings", []string{"setup"}, nil, true},
		"collectors": {"collectors", "Allow the experimental Windows collectors for your user (they stay off until you consent to each)", []string{"collectors-on"}, nil, false},
		"browser":    {"browser", "Register the browser host (Chrome, Edge, Firefox)", []string{"browser"}, nil, false},
		"start":      {"start", "Start the background agent", []string{"start"}, nil, false},
		"consents":   {"consents", "Review each optional consent (each one asks you in this window)", nil, nil, false},
		"login":      {"login", "Sign in", []string{"login"}, []string{"EMAIL=" + o.Login}, false},
		"ui":         {"ui", "Open the KeyRing window", []string{"ui"}, nil, false},
		"status":     {"status", "Show the agent status", []string{"status"}, nil, false},
		"stop":       {"stop", "Stop the background agent", []string{"stop"}, nil, false},
	}
	var ids []string
	if len(o.Only) > 0 {
		for _, id := range o.Only {
			if !isKnown(id) {
				return nil, fmt.Errorf("unknown step %q (steps: %s)", id, strings.Join(knownSteps, ", "))
			}
		}
		for _, k := range knownSteps { // always the safe order, whatever order was typed
			for _, id := range o.Only {
				if id == k {
					ids = append(ids, k)
					break
				}
			}
		}
	} else {
		if !o.SkipInstall {
			ids = append(ids, "install")
		}
		ids = append(ids, "setup")
		if o.Consents {
			ids = append(ids, "collectors") // the user-level switch must exist before the agent starts
		}
		if !o.NoBrowser {
			ids = append(ids, "browser")
		}
		if !o.NoStart {
			ids = append(ids, "start")
		}
		if o.Consents {
			ids = append(ids, "consents")
		}
		if o.LoginNow || o.Login != "" {
			ids = append(ids, "login")
		}
		if o.UI {
			ids = append(ids, "ui")
		}
	}
	var out []step
	for _, id := range ids {
		s := all[id]
		if id == "consents" { // three keyring commands, each with its own consent prompt; never answered for the user
			out = append(out,
				step{"consents", "Consent: application names", []string{"run", "apps", "on"}, nil, false},
				step{"consents", "Consent: browser domains", []string{"run", "domains", "on"}, nil, false},
				step{"consents", "Consent: screenshots", []string{"run", "screenshots", "on"}, nil, false})
			continue
		}
		out = append(out, s)
	}
	return out, nil
}
