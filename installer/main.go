// setup.exe - one program that does what the Windows Makefile targets do, for people without GNU make.
// It must sit in the KeyRing folder (next to pom.xml) because the package is built from that source.
// It needs no administrator rights of its own; installing the JDK through winget may show one Windows prompt.
// It never answers a consent for you: each consent is asked in this window by the keyring command itself.
package main

import (
	"bufio"
	"flag"
	"fmt"
	"io"
	"os"
	"os/exec"
	"path/filepath"
	"strings"
	"time"
)

var version = "dev" // set with -ldflags "-X main.version=..."

type runner interface {
	run(root string, s step) int // exit code; -1 when the step could not even start
}

type psRunner struct{ ps string }

func (r psRunner) run(root string, s step) int {
	args := append([]string{"-NoProfile", "-ExecutionPolicy", "Bypass", "-File", filepath.Join(root, "scripts", "windows", "keyring.ps1")}, s.Args...)
	cmd := exec.Command(r.ps, args...)
	cmd.Dir = root
	cmd.Env = append(os.Environ(), s.Env...)
	cmd.Stdin, cmd.Stdout, cmd.Stderr = os.Stdin, os.Stdout, os.Stderr
	if err := cmd.Run(); err != nil {
		if ee, ok := err.(*exec.ExitError); ok {
			return ee.ExitCode()
		}
		fmt.Fprintln(os.Stderr, "could not start PowerShell:", err)
		return -1
	}
	return 0
}

type result struct {
	s    step
	code int
	took time.Duration
	ran  bool
}

// checkRoot says whether dir is the KeyRing folder this program can build from.
func checkRoot(dir string) error {
	for _, rel := range []string{"pom.xml", filepath.Join("scripts", "Package.java"), filepath.Join("scripts", "windows", "keyring.ps1")} {
		if _, err := os.Stat(filepath.Join(dir, rel)); err != nil {
			return fmt.Errorf("%s is not the KeyRing folder (missing %s)", dir, rel)
		}
	}
	return nil
}

func findRoot() (string, error) {
	var tried []string
	if exe, err := os.Executable(); err == nil {
		tried = append(tried, filepath.Dir(exe))
	}
	if wd, err := os.Getwd(); err == nil {
		tried = append(tried, wd)
	}
	var last error
	for _, d := range tried {
		if last = checkRoot(d); last == nil {
			return d, nil
		}
	}
	return "", fmt.Errorf("setup.exe must sit in the KeyRing folder (the one with pom.xml). %v", last)
}

func findPowerShell() (string, error) {
	if sr := os.Getenv("SystemRoot"); sr != "" {
		p := filepath.Join(sr, "System32", "WindowsPowerShell", "v1.0", "powershell.exe")
		if _, err := os.Stat(p); err == nil {
			return p, nil
		}
	}
	return exec.LookPath("powershell.exe")
}

func parse(args []string, out io.Writer) (options, error) {
	var o options
	var only string
	fs := flag.NewFlagSet("setup", flag.ContinueOnError)
	fs.SetOutput(out)
	fs.BoolVar(&o.SkipInstall, "skip-install", false, "do not install missing build tools")
	fs.BoolVar(&o.NoBrowser, "no-browser", false, "do not register the browser host")
	fs.BoolVar(&o.NoStart, "no-start", false, "do not start the background agent")
	fs.BoolVar(&o.UI, "ui", false, "open the KeyRing window at the end")
	fs.StringVar(&o.Login, "login", "", "sign in as this email at the end (the password is typed in the window, never here)")
	fs.BoolVar(&o.Consents, "consents", false, "allow the experimental collectors and review each consent")
	fs.BoolVar(&o.DryRun, "dry-run", false, "print what would run and change nothing")
	fs.BoolVar(&o.NoPause, "no-pause", false, "do not wait for Enter at the end")
	fs.StringVar(&only, "only", "", "run only these steps, comma separated: "+strings.Join(knownSteps, ","))
	fs.BoolVar(&o.Help, "help", false, "show this help")
	if err := fs.Parse(args); err != nil {
		return o, err
	}
	if fs.NArg() > 0 {
		return o, fmt.Errorf("unexpected argument %q", fs.Arg(0))
	}
	if only != "" {
		for _, p := range strings.Split(only, ",") {
			if p = strings.TrimSpace(p); p != "" {
				o.Only = append(o.Only, p)
			}
		}
	}
	return o, nil
}

func usage(w io.Writer) {
	fmt.Fprintf(w, `KeyRing setup %s (Windows, experimental, unverified on a real desktop)

Run it from the KeyRing folder. With no options it does: install tools, build and set up, register browsers, start the agent.

  setup.exe [options]
    --skip-install   do not install missing build tools (JDK 21, Maven, Firefox)
    --no-browser     do not register the browser host
    --no-start       do not start the agent
    --consents       allow the experimental collectors, then review each consent (you answer each one)
    --login EMAIL    sign in at the end (type the password when asked)
    --ui             open the KeyRing window at the end
    --only STEPS     run just these steps: %s
    --dry-run        print what would run, change nothing
    --no-pause       do not wait for Enter at the end

Nothing is signed, nothing is uploaded, and no consent is ever answered for you.
`, version, strings.Join(knownSteps, ", "))
}

func ask(in *bufio.Reader, out io.Writer, q string, def bool) bool {
	d := "y/N"
	if def {
		d = "Y/n"
	}
	fmt.Fprintf(out, "%s [%s] ", q, d)
	line, _ := in.ReadString('\n')
	line = strings.ToLower(strings.TrimSpace(line))
	if line == "" {
		return def
	}
	return line == "y" || line == "yes"
}

// execute runs the plan. Fatal steps stop it; the others are recorded and the run goes on.
func execute(root string, steps []step, r runner, out io.Writer, dry bool) []result {
	var res []result
	for i, s := range steps {
		fmt.Fprintf(out, "\n=== [%d/%d] %s\n", i+1, len(steps), s.Title)
		if dry {
			fmt.Fprintf(out, "    would run: keyring.ps1 %s\n", strings.Join(s.Args, " "))
			res = append(res, result{s: s})
			continue
		}
		t := time.Now()
		code := r.run(root, s)
		res = append(res, result{s, code, time.Since(t), true})
		if code != 0 && s.Fatal {
			fmt.Fprintf(out, "\nStopped: %q failed (exit %d). Nothing after it was run. Fix the message above, then run setup.exe again.\n", s.ID, code)
			break
		}
	}
	return res
}

func summary(res []result, planned []step, out io.Writer, dry bool) int {
	fmt.Fprintln(out, "\n=== Summary")
	failed := 0
	for _, x := range res {
		switch {
		case !x.ran:
			fmt.Fprintf(out, "  dry-run  %s\n", x.s.Title)
		case x.code == 0:
			fmt.Fprintf(out, "  ok       %s (%.0fs)\n", x.s.Title, x.took.Seconds())
		default:
			failed++
			fmt.Fprintf(out, "  FAILED   %s (exit %d)\n", x.s.Title, x.code)
		}
	}
	for i := len(res); i < len(planned); i++ {
		fmt.Fprintf(out, "  not run  %s\n", planned[i].Title)
	}
	if failed == 0 && !dry && len(res) == len(planned) {
		fmt.Fprintln(out, "\nDone. Open a NEW terminal so the keyring command is on its PATH. The window: setup.exe --only ui")
	}
	if failed > 0 || len(res) < len(planned) {
		return 1
	}
	return 0
}

func main() { os.Exit(realMain(os.Args[1:], os.Stdin, os.Stdout)) }

func realMain(args []string, stdin io.Reader, out io.Writer) int {
	o, err := parse(args, out)
	if err != nil {
		if err != flag.ErrHelp {
			fmt.Fprintln(out, "error:", err)
		}
		usage(out)
		return 2
	}
	if o.Help {
		usage(out)
		return 0
	}
	pause := !o.NoPause && startedByDoubleClick()
	finish := func(code int) int {
		if pause {
			fmt.Fprint(out, "\nPress Enter to close this window.")
			bufio.NewReader(stdin).ReadString('\n')
		}
		return code
	}
	if !isWindows() && !o.DryRun {
		fmt.Fprintln(out, "error: this program drives the Windows setup; on Linux use make. (--dry-run only prints the plan.)")
		return 2
	}
	root, err := findRoot()
	if err != nil {
		fmt.Fprintln(out, "error:", err)
		return finish(2)
	}
	in := bufio.NewReader(stdin)
	if len(args) == 0 && interactive() && !o.DryRun { // plain double-click or "setup.exe": offer the optional extras, default to the safe answer
		o.UI = ask(in, out, "Open the KeyRing window when it is done?", true)
		o.Consents = ask(in, out, "Also review the optional monitoring consents (apps, domains, screenshots) now? You answer each one.", false)
	}
	steps, err := plan(o)
	if err != nil {
		fmt.Fprintln(out, "error:", err)
		return finish(2)
	}
	ps := "powershell.exe"
	if !o.DryRun {
		if ps, err = findPowerShell(); err != nil {
			fmt.Fprintln(out, "error: Windows PowerShell was not found:", err)
			return finish(2)
		}
	}
	fmt.Fprintf(out, "KeyRing setup %s in %s\n", version, root)
	res := execute(root, steps, psRunner{ps}, out, o.DryRun)
	return finish(summary(res, steps, out, o.DryRun))
}
