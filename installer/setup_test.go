package main

import (
	"bytes"
	"os"
	"path/filepath"
	"reflect"
	"strings"
	"testing"
)

func ids(steps []step) []string {
	var o []string
	for _, s := range steps {
		o = append(o, s.ID)
	}
	return o
}

func mustPlan(t *testing.T, o options) []step {
	t.Helper()
	s, err := plan(o)
	if err != nil {
		t.Fatal(err)
	}
	return s
}

func TestDefaultPlanIsTheMakefileQuickStart(t *testing.T) {
	got := ids(mustPlan(t, options{}))
	want := []string{"install", "setup", "browser", "start"}
	if !reflect.DeepEqual(got, want) {
		t.Fatalf("got %v want %v", got, want)
	}
}

func TestOptionsRemoveOrAddSteps(t *testing.T) {
	got := ids(mustPlan(t, options{SkipInstall: true, NoBrowser: true, NoStart: true}))
	if !reflect.DeepEqual(got, []string{"setup"}) {
		t.Fatalf("got %v", got)
	}
	got = ids(mustPlan(t, options{Consents: true, Login: "a@b.c", UI: true}))
	want := []string{"install", "setup", "collectors", "browser", "start", "consents", "consents", "consents", "login", "ui"}
	if !reflect.DeepEqual(got, want) {
		t.Fatalf("got %v want %v", got, want)
	}
}

func TestCollectorsSwitchComesBeforeTheAgentStarts(t *testing.T) {
	g := ids(mustPlan(t, options{Consents: true}))
	idx := func(id string) int {
		for i, x := range g {
			if x == id {
				return i
			}
		}
		return -1
	}
	if !(idx("collectors") < idx("start") && idx("start") < idx("consents")) {
		t.Fatalf("wrong order: %v", g)
	}
}

func TestSetupAndInstallAreFatalAndTheRestAreNot(t *testing.T) {
	for _, s := range mustPlan(t, options{Consents: true, Login: "a@b.c", UI: true}) {
		want := s.ID == "install" || s.ID == "setup"
		if s.Fatal != want {
			t.Errorf("%s: Fatal=%v want %v", s.ID, s.Fatal, want)
		}
	}
}

func TestConsentsAreOnlyKeyringCommandsThatAskTheUser(t *testing.T) {
	// setup.exe passes no "yes", no stdin text and no env var that answers for the user.
	for _, s := range mustPlan(t, options{Consents: true}) {
		if s.ID != "consents" {
			continue
		}
		if len(s.Args) != 3 || s.Args[0] != "run" || s.Args[2] != "on" || len(s.Env) != 0 {
			t.Errorf("unexpected consent step: %+v", s)
		}
		for _, a := range s.Args {
			if strings.Contains(strings.ToLower(a), "yes") || a == "-y" || a == "--yes" {
				t.Errorf("consent step auto-answers: %v", s.Args)
			}
		}
	}
}

func TestOnlyUsesTheSafeOrderAndRejectsUnknownSteps(t *testing.T) {
	got := ids(mustPlan(t, options{Only: []string{"start", "setup"}}))
	if !reflect.DeepEqual(got, []string{"setup", "start"}) {
		t.Fatalf("got %v", got)
	}
	if _, err := plan(options{Only: []string{"nope"}}); err == nil {
		t.Fatal("unknown step accepted")
	}
	if _, err := plan(options{Only: []string{"login"}}); err == nil {
		t.Fatal("login without an email accepted")
	}
}

func TestLoginPassesTheEmailThroughTheEnvironmentNeverTheCommandLine(t *testing.T) {
	for _, s := range mustPlan(t, options{Login: "x@y.z"}) {
		if s.ID == "login" {
			if !reflect.DeepEqual(s.Env, []string{"EMAIL=x@y.z"}) || len(s.Args) != 1 {
				t.Fatalf("%+v", s)
			}
		}
	}
}

func TestParse(t *testing.T) {
	var b bytes.Buffer
	o, err := parse([]string{"--skip-install", "--login", "a@b.c", "--only", "setup, start", "--dry-run"}, &b)
	if err != nil || !o.SkipInstall || o.Login != "a@b.c" || !o.DryRun || !reflect.DeepEqual(o.Only, []string{"setup", "start"}) {
		t.Fatalf("%+v %v", o, err)
	}
	if _, err := parse([]string{"--bogus"}, &b); err == nil {
		t.Fatal("unknown flag accepted")
	}
	if _, err := parse([]string{"stray"}, &b); err == nil {
		t.Fatal("stray argument accepted")
	}
}

type fake struct {
	codes map[string]int
	ran   []string
}

func (f *fake) run(root string, s step) int {
	f.ran = append(f.ran, s.ID)
	return f.codes[s.ID]
}

func TestAFatalFailureStopsTheRun(t *testing.T) {
	steps := mustPlan(t, options{})
	f := &fake{codes: map[string]int{"setup": 1}}
	var b bytes.Buffer
	res := execute("r", steps, f, &b, false)
	if !reflect.DeepEqual(f.ran, []string{"install", "setup"}) {
		t.Fatalf("ran %v", f.ran)
	}
	if code := summary(res, steps, &b, false); code != 1 {
		t.Fatalf("exit %d", code)
	}
	if !strings.Contains(b.String(), "not run  Register the browser host") || !strings.Contains(b.String(), "FAILED") {
		t.Fatalf("summary hides the failure:\n%s", b.String())
	}
}

func TestANonFatalFailureIsReportedAndTheRunContinues(t *testing.T) {
	steps := mustPlan(t, options{})
	f := &fake{codes: map[string]int{"browser": 3}}
	var b bytes.Buffer
	res := execute("r", steps, f, &b, false)
	if !reflect.DeepEqual(f.ran, []string{"install", "setup", "browser", "start"}) {
		t.Fatalf("ran %v", f.ran)
	}
	if code := summary(res, steps, &b, false); code != 1 {
		t.Fatalf("a failed step must give a non-zero exit, got %d", code)
	}
	if strings.Contains(b.String(), "Done.") {
		t.Fatal("claims done after a failure")
	}
}

func TestDryRunRunsNothingAndSaysSo(t *testing.T) {
	steps := mustPlan(t, options{})
	f := &fake{}
	var b bytes.Buffer
	res := execute("r", steps, f, &b, true)
	if len(f.ran) != 0 {
		t.Fatalf("dry run executed %v", f.ran)
	}
	if code := summary(res, steps, &b, true); code != 0 || strings.Contains(b.String(), "Done.") {
		t.Fatalf("exit %d\n%s", code, b.String())
	}
}

func TestAllGoodGivesZeroAndDone(t *testing.T) {
	steps := mustPlan(t, options{})
	var b bytes.Buffer
	res := execute("r", steps, &fake{}, &b, false)
	if code := summary(res, steps, &b, false); code != 0 || !strings.Contains(b.String(), "Done.") {
		t.Fatalf("exit %d\n%s", code, b.String())
	}
}

func TestCheckRoot(t *testing.T) {
	d := t.TempDir()
	if err := checkRoot(d); err == nil {
		t.Fatal("empty folder accepted")
	}
	for _, rel := range []string{"pom.xml", "scripts/Package.java", "scripts/windows/keyring.ps1"} {
		p := filepath.Join(d, filepath.FromSlash(rel))
		os.MkdirAll(filepath.Dir(p), 0o755)
		os.WriteFile(p, []byte("x"), 0o644)
	}
	if err := checkRoot(d); err != nil {
		t.Fatal(err)
	}
}

func TestEveryPlannedActionExistsInTheScript(t *testing.T) {
	// The script is the single source of truth; a typo here would only fail on Windows, so check it on every platform.
	b, err := os.ReadFile(filepath.Join("..", "scripts", "windows", "keyring.ps1"))
	if err != nil {
		t.Skip("script not next to the installer sources")
	}
	text := string(b)
	for _, s := range mustPlan(t, options{Consents: true, Login: "a@b.c", UI: true, Only: nil}) {
		if !strings.Contains(text, "'"+s.Args[0]+"'") {
			t.Errorf("keyring.ps1 has no %q action (step %s)", s.Args[0], s.ID)
		}
	}
	for _, id := range []string{"status", "stop"} {
		for _, s := range mustPlan(t, options{Only: []string{id}}) {
			if !strings.Contains(text, "'"+s.Args[0]+"'") {
				t.Errorf("keyring.ps1 has no %q action", s.Args[0])
			}
		}
	}
}

func TestOnWindowsOnlyGuard(t *testing.T) {
	if isWindows() {
		t.Skip("Windows")
	}
	var b bytes.Buffer
	if code := realMain([]string{}, strings.NewReader(""), &b); code != 2 || !strings.Contains(b.String(), "use make") {
		t.Fatalf("%d %s", code, b.String())
	}
}
