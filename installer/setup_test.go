package main

import (
	"bufio"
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
	if got := ids(mustPlan(t, options{Only: []string{"login"}})); !reflect.DeepEqual(got, []string{"login"}) {
		t.Fatalf("login alone: %v", got) // no email: keyring asks for it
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

func answers(lines string) (*bufio.Reader, *bytes.Buffer) {
	return bufio.NewReader(strings.NewReader(lines)), &bytes.Buffer{}
}

func TestAtATerminalTheWholeSequenceIsOfferedAndEachPartAsked(t *testing.T) {
	var o options
	in, out := answers("\n\nyou@example.com\n\n") // Enter = consents yes, Enter = sign in yes, an email, Enter = window yes
	askMissing(&o, in, out)
	got := ids(mustPlan(t, o))
	want := []string{"install", "setup", "collectors", "browser", "start", "consents", "consents", "consents", "login", "ui"}
	if !reflect.DeepEqual(got, want) {
		t.Fatalf("got %v want %v", got, want)
	}
	for _, s := range mustPlan(t, o) {
		if s.ID == "login" && !reflect.DeepEqual(s.Env, []string{"EMAIL=you@example.com"}) {
			t.Fatalf("%+v", s)
		}
	}
}

func TestSayingNoDropsThePartAndAnEmptyEmailLetsKeyringAsk(t *testing.T) {
	var o options
	in, out := answers("n\ny\n\nn\n")
	askMissing(&o, in, out)
	got := ids(mustPlan(t, o))
	if !reflect.DeepEqual(got, []string{"install", "setup", "browser", "start", "login"}) {
		t.Fatalf("got %v", got)
	}
}

func TestWhatAFlagDecidedIsNotAskedAgain(t *testing.T) {
	var b bytes.Buffer
	o, err := parse([]string{"--no-consents", "--no-ui", "--login", "a@b.c"}, &b)
	if err != nil {
		t.Fatal(err)
	}
	in, out := answers("")
	askMissing(&o, in, out)
	if out.Len() != 0 {
		t.Fatalf("asked again: %q", out.String())
	}
	if got := ids(mustPlan(t, o)); !reflect.DeepEqual(got, []string{"install", "setup", "browser", "start", "login"}) {
		t.Fatalf("got %v", got)
	}
	if _, err := parse([]string{"--consents", "--no-consents"}, &b); err == nil {
		t.Fatal("contradictory options accepted")
	}
}

func TestNoAnswerIsNeverAssumedWhenInputEnds(t *testing.T) {
	// If the terminal input is closed, the questions fall back to their defaults, but the consents themselves are still asked by keyring.
	var o options
	in, out := answers("")
	askMissing(&o, in, out)
	for _, s := range mustPlan(t, o) {
		if s.ID == "consents" && (len(s.Env) != 0 || len(s.Args) != 3) {
			t.Fatalf("%+v", s)
		}
	}
}

func TestNoOptionsMeansTheWindow(t *testing.T) {
	if !wantsGUI(nil) || !wantsGUI([]string{"--gui"}) {
		t.Fatal("no options (or --gui) must open the window")
	}
	for _, a := range [][]string{{"--dry-run"}, {"--cli"}, {"--only", "status"}, {"--gui", "--no-ui"}} {
		if wantsGUI(a) {
			t.Fatalf("%v must stay in terminal mode", a)
		}
	}
	var b bytes.Buffer
	if _, err := parse([]string{"--cli"}, &b); err != nil {
		t.Fatal(err)
	}
}

func TestTheWizardIsEmbeddedAndKeepsItsConsentRules(t *testing.T) {
	g := guiScript
	if len(g) < 5000 || !strings.Contains(g, "Show-ConsentDialog") {
		t.Fatal("wizard not embedded")
	}
	for _, must := range []string{
		"$f.AcceptButton = $cancel",     // Enter means Cancel
		"$f.CancelButton = $cancel",     // Escape and the window's close button mean Cancel
		"'--password-stdin'",            // the password only ever goes to keyring's standard input
		"--yes",                         // used only after an Allow
		"if (& $Ui.Ask $f.Title $text)", // the only path to --yes goes through the dialog
	} {
		if !strings.Contains(g, must) {
			t.Errorf("wizard lost %q", must)
		}
	}
	prod := strings.SplitN(g, "# ---------- headless self-test", 2)[0] // the self-test's own stub may mention --yes
	if strings.Count(prod, "'--yes'") != 1 {
		t.Errorf("--yes must appear exactly once, after the Allow check")
	}
	if strings.Contains(g, "$env:EMAIL") || strings.Contains(strings.ToLower(g), "password =") && strings.Contains(g, "Set-Content") && strings.Contains(g, "password.txt") {
		t.Error("the wizard must not pass the email or password through the environment or a file")
	}
}

func TestGuiArgsPassTheFolderAsOneArgument(t *testing.T) {
	a := guiArgs(`C:\t\setup-gui.ps1`, `C:\Users\A B\keyring`)
	if a[len(a)-1] != `C:\Users\A B\keyring` || a[len(a)-2] != "-Root" {
		t.Fatalf("%v", a)
	}
	has := false
	for _, x := range a {
		if x == "-STA" {
			has = true
		}
	}
	if !has {
		t.Fatal("WinForms needs a single-threaded apartment")
	}
}
