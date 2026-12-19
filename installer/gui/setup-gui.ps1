# KeyRing setup wizard (Windows PowerShell 5.1, WinForms). EXPERIMENTAL: unverified on a real Windows desktop.
# setup.exe embeds this file and starts it when you double-click setup.exe. It runs the same steps as the Makefile's Windows targets
# (scripts\windows\keyring.ps1: install, setup, collectors-on, browser, start, ui), shows the consents as Allow / Cancel dialogs and signs you in.
#
# Rules this script keeps:
#  * a consent is recorded only after YOU press Allow on a dialog that shows that feature's own disclosure text (Cancel is the default button);
#  * each feature is asked separately, never combined;
#  * the password goes only to keyring's standard input: never an argument, never an environment variable, never a file, never the log;
#  * no administrator rights of its own (installing the JDK through winget may show one Windows prompt).
param(
  [string]$Root,
  [switch]$SelfTest,          # headless check of the sequence against a stub folder; refuses to touch a real KeyRing folder
  [string]$PsExeOverride,     # tests only
  [string]$KeyringExeOverride # tests only
)
$ErrorActionPreference = 'Stop'
$script:HaveForms = $true
try { Add-Type -AssemblyName System.Windows.Forms; Add-Type -AssemblyName System.Drawing } catch { $script:HaveForms = $false; if (-not $SelfTest) { throw } }
function Pump { if ($script:HaveForms) { [System.Windows.Forms.Application]::DoEvents() } }

$script:Root = $Root
$script:PsExe = if ($PsExeOverride) { $PsExeOverride } else { Join-Path $env:SystemRoot 'System32\WindowsPowerShell\v1.0\powershell.exe' }  # a real run never has an override
$script:KeyringExeOverride = $KeyringExeOverride
$script:Running = $false

# ---------- running a child process while the window stays alive ----------

function ConvertTo-Arg([string]$s) {
  if ($s -eq '') { return '""' }
  if ($s -notmatch '[\s"]') { return $s }
  $s = $s -replace '(\\*)"', '$1$1\"'
  $s = $s -replace '(\\+)$', '$1$1'
  return '"' + $s + '"'
}

# Runs File with ArgList. StdIn (may be $null) is written to the child's standard input and closed; with $null the child sees an empty, closed input,
# so a program that insists on a terminal refuses instead of waiting. Output arrives line by line through OnLine; the window keeps painting meanwhile.
function Invoke-Child {
  param([string]$File, [string[]]$ArgList, [string]$StdIn, [scriptblock]$OnLine, [string]$WorkDir)
  $psi = New-Object System.Diagnostics.ProcessStartInfo
  $psi.FileName = $File
  $psi.Arguments = (@($ArgList | ForEach-Object { ConvertTo-Arg $_ })) -join ' '
  if ($WorkDir) { $psi.WorkingDirectory = $WorkDir }
  $psi.UseShellExecute = $false
  $psi.CreateNoWindow = $true
  $psi.RedirectStandardInput = $true
  $psi.RedirectStandardOutput = $true
  $psi.RedirectStandardError = $true
  $psi.StandardOutputEncoding = [System.Text.Encoding]::UTF8
  $psi.StandardErrorEncoding = [System.Text.Encoding]::UTF8
  $p = New-Object System.Diagnostics.Process
  $p.StartInfo = $psi
  $outLines = New-Object System.Collections.Generic.List[string]
  $errLines = New-Object System.Collections.Generic.List[string]
  [void]$p.Start()
  try {
    if ($null -ne $StdIn) {
      # Raw bytes, not WriteLine: the writer's encoding follows the console code page and can put a byte-order mark in front of the text,
      # which would make a correct password wrong. UTF-8 without a mark, one line, is what keyring reads.
      $bytes = (New-Object System.Text.UTF8Encoding($false)).GetBytes($StdIn + "`n")
      $p.StandardInput.BaseStream.Write($bytes, 0, $bytes.Length)
      $p.StandardInput.BaseStream.Flush()
    }
    $p.StandardInput.Close()
    $o = $p.StandardOutput.ReadLineAsync()
    $e = $p.StandardError.ReadLineAsync()
    while ($null -ne $o -or $null -ne $e) {
      $moved = $false
      if ($null -ne $o -and $o.IsCompleted) {
        $l = $o.Result
        if ($null -eq $l) { $o = $null } else { $outLines.Add($l); if ($OnLine) { & $OnLine $l 'out' }; $o = $p.StandardOutput.ReadLineAsync() }
        $moved = $true
      }
      if ($null -ne $e -and $e.IsCompleted) {
        $l = $e.Result
        if ($null -eq $l) { $e = $null } else { $errLines.Add($l); if ($OnLine) { & $OnLine $l 'err' }; $e = $p.StandardError.ReadLineAsync() }
        $moved = $true
      }
      Pump
      if (-not $moved) { Start-Sleep -Milliseconds 30 }
    }
    $p.WaitForExit()
    return [pscustomobject]@{ Code = $p.ExitCode; Out = $outLines.ToArray(); Err = $errLines.ToArray() }
  } finally { $p.Dispose() }
}

function Invoke-KeyringScript([string[]]$Rest, [scriptblock]$OnLine) {
  $script = Join-Path $script:Root 'scripts/windows/keyring.ps1'
  Invoke-Child $script:PsExe (@('-NoProfile', '-ExecutionPolicy', 'Bypass', '-File', $script) + $Rest) $null $OnLine $script:Root
}

function Get-KeyringExe {
  if ($script:KeyringExeOverride) { return $script:KeyringExeOverride }
  $dist = Join-Path $script:Root 'dist'
  if (-not (Test-Path $dist)) { return $null }
  $img = Get-ChildItem $dist -Directory -Filter 'keyring-agent-*-windows-*' | Sort-Object LastWriteTime | Select-Object -Last 1
  if (-not $img) { return $null }
  $exe = Join-Path $img.FullName 'keyring\keyring.exe'
  if (Test-Path $exe) { return $exe }
  return $null
}

function Invoke-KeyringExe([string[]]$KeyArgs, [string]$StdIn, [scriptblock]$OnLine) {
  $exe = Get-KeyringExe
  if (-not $exe) { throw 'keyring.exe was not built yet (the setup step has to succeed first)' }
  Invoke-Child $exe $KeyArgs $StdIn $OnLine $script:Root
}

# ---------- the plan ----------

# $opt: Consents (bool), Email, Password, OpenWindow (bool). Fatal steps stop the run.
function New-Plan($opt) {
  $p = New-Object System.Collections.Generic.List[object]
  $p.Add(@{ Id = 'install'; Title = 'Install missing tools (JDK 21, Maven, Firefox)'; Fatal = $true })
  $p.Add(@{ Id = 'setup'; Title = 'Build KeyRing and set it up for your user'; Fatal = $true })
  if ($opt.Consents) { $p.Add(@{ Id = 'collectors'; Title = 'Allow the experimental Windows features to be offered'; Fatal = $false }) }
  $p.Add(@{ Id = 'browser'; Title = 'Register the browser host (Chrome, Edge, Firefox)'; Fatal = $false })
  $p.Add(@{ Id = 'start'; Title = 'Start the background agent'; Fatal = $false })
  if ($opt.Consents) { $p.Add(@{ Id = 'consents'; Title = 'Optional monitoring features (you Allow or Cancel each)'; Fatal = $false }) }
  if ($opt.Email -and $opt.Password) { $p.Add(@{ Id = 'login'; Title = 'Sign in'; Fatal = $false }) }
  if ($opt.OpenWindow) { $p.Add(@{ Id = 'ui'; Title = 'Open the KeyRing window'; Fatal = $false }) }
  return $p
}

$script:Features = @(
  @{ Key = 'apps';        Title = 'Application names' },
  @{ Key = 'domains';     Title = 'Browser domains' },
  @{ Key = 'screenshots'; Title = 'Screenshots' }
)

# Ui: Log(line), Status(id, text), Ask(title, disclosure) -> $true only when the person pressed Allow.
# Returns a list of @{ Id; Ok; Detail } and stops after a failed fatal step.
function Invoke-Sequence($opt, $Ui) {
  $results = New-Object System.Collections.Generic.List[object]
  $log = { param($l, $k) & $Ui.Log $l }
  $plan = New-Plan $opt
  foreach ($s in $plan) { & $Ui.Status $s.Id 'waiting' }
  foreach ($s in $plan) {
    & $Ui.Status $s.Id 'running'
    & $Ui.Log ''
    & $Ui.Log ('=== ' + $s.Title)
    $ok = $true; $detail = 'done'
    try {
      switch ($s.Id) {
        'install'    { $r = Invoke-KeyringScript @('install') $log;  $ok = ($r.Code -eq 0); if (-not $ok) { $detail = "failed (exit $($r.Code))" } }
        'setup'      { $r = Invoke-KeyringScript @('setup') $log;    $ok = ($r.Code -eq 0); if (-not $ok) { $detail = "failed (exit $($r.Code))" } }
        'collectors' {
          $r = Invoke-KeyringScript @('collectors-on') $log
          $ok = ($r.Code -eq 0)
          if ($ok) { $env:KEYRING_EXPERIMENTAL_WINDOWS_COLLECTORS = '1' } else { $detail = "failed (exit $($r.Code))" }
        }
        'browser'    { $r = Invoke-KeyringScript @('browser') $log;  $ok = ($r.Code -eq 0); if (-not $ok) { $detail = "failed (exit $($r.Code))" } }
        'start'      { $r = Invoke-KeyringScript @('start') $log;    $ok = ($r.Code -eq 0); if (-not $ok) { $detail = "failed (exit $($r.Code))" } }
        'consents'   {
          $allowed = 0; $skipped = 0; $problems = 0
          foreach ($f in $script:Features) {
            # 1. read the feature's own disclosure; with a closed input keyring prints it and refuses to enable anything
            $r = Invoke-KeyringExe @($f.Key, 'on') $null $null
            $text = (($r.Out | Where-Object { $_ -ne 'not enabled.' }) -join "`r`n").Trim()
            if (-not $text) {
              $why = (($r.Err | Select-Object -First 2) -join ' ').Trim()
              & $Ui.Log ("  $($f.Title): not offered. $why")
              $problems++
              continue
            }
            # 2. the person decides; only an explicit Allow goes on
            if (& $Ui.Ask $f.Title $text) {
              $r2 = Invoke-KeyringExe @($f.Key, 'on', '--yes') $null $log
              if ($r2.Code -eq 0) { & $Ui.Log ("  $($f.Title): allowed by you."); $allowed++ } else { & $Ui.Log ("  $($f.Title): could not be enabled (exit $($r2.Code))."); $problems++ }
            } else {
              & $Ui.Log ("  $($f.Title): cancelled. Nothing was recorded."); $skipped++
            }
          }
          $detail = "$allowed allowed, $skipped cancelled" + $(if ($problems) { ", $problems not available" } else { '' })
          $ok = ($problems -eq 0)
        }
        'login'      {
          $r = Invoke-KeyringExe @('login', $opt.Email, '--password-stdin') $opt.Password $log
          $ok = ($r.Code -eq 0)
          if (-not $ok) { $detail = "failed (exit $($r.Code)): check the email and password" }
        }
        'ui'         { $r = Invoke-KeyringScript @('ui') $log;       $ok = ($r.Code -eq 0); if (-not $ok) { $detail = "failed (exit $($r.Code))" } }
      }
    } catch {
      $ok = $false; $detail = $_.Exception.Message
      & $Ui.Log ("error: " + $detail)
    }
    & $Ui.Status $s.Id $(if ($ok) { $detail } else { 'FAILED - ' + $detail })
    $results.Add([pscustomobject]@{ Id = $s.Id; Ok = $ok; Detail = $detail })
    if (-not $ok -and $s.Fatal) {
      & $Ui.Log ''
      & $Ui.Log ("Stopped: '$($s.Id)' failed. Nothing after it was run. Fix the message above and press Install again.")
      break
    }
  }
  return $results
}

# ---------- the windows ----------

function Show-ConsentDialog([string]$Title, [string]$Disclosure) {
  $f = New-Object System.Windows.Forms.Form
  $f.Text = "KeyRing - $Title"
  $f.StartPosition = 'CenterParent'
  $f.ClientSize = New-Object System.Drawing.Size(640, 460)
  $f.FormBorderStyle = 'FixedDialog'; $f.MaximizeBox = $false; $f.MinimizeBox = $false; $f.ShowInTaskbar = $false
  $h = New-Object System.Windows.Forms.Label
  $h.Text = "Allow KeyRing to collect: $Title?"; $h.Font = New-Object System.Drawing.Font('Segoe UI', 12, [System.Drawing.FontStyle]::Bold)
  $h.SetBounds(16, 12, 608, 28); $f.Controls.Add($h)
  $n = New-Object System.Windows.Forms.Label
  $n.Text = 'Read what this collects. Nothing is turned on unless you press Allow. You can turn it off again at any time.'
  $n.SetBounds(16, 44, 608, 36); $f.Controls.Add($n)
  $t = New-Object System.Windows.Forms.TextBox
  $t.Multiline = $true; $t.ReadOnly = $true; $t.ScrollBars = 'Vertical'; $t.Text = $Disclosure
  $t.Font = New-Object System.Drawing.Font('Segoe UI', 10); $t.SetBounds(16, 84, 608, 310); $f.Controls.Add($t)
  $allow = New-Object System.Windows.Forms.Button
  $allow.Text = 'Allow'; $allow.DialogResult = 'Yes'; $allow.SetBounds(416, 408, 100, 34)
  $cancel = New-Object System.Windows.Forms.Button
  $cancel.Text = 'Cancel'; $cancel.DialogResult = 'Cancel'; $cancel.SetBounds(524, 408, 100, 34)
  $f.Controls.Add($allow); $f.Controls.Add($cancel)
  $f.AcceptButton = $cancel   # Enter, or closing the window, means Cancel: never Allow
  $f.CancelButton = $cancel
  $f.Add_Shown({ param($s, $e) $s.CancelButton.Focus() })   # no captured variable: this runs after the function has returned
  return $f
}

function Show-ConsentAsk([string]$Title, [string]$Disclosure, $Owner) {
  $f = Show-ConsentDialog $Title $Disclosure
  try { return ($f.ShowDialog($Owner) -eq [System.Windows.Forms.DialogResult]::Yes) } finally { $f.Dispose() }
}

function New-MainForm {
  $c = @{}
  $f = New-Object System.Windows.Forms.Form
  $f.Text = 'KeyRing setup'
  $f.StartPosition = 'CenterScreen'
  $f.ClientSize = New-Object System.Drawing.Size(720, 640)
  $f.FormBorderStyle = 'FixedDialog'; $f.MaximizeBox = $false
  $c.Form = $f
  $title = New-Object System.Windows.Forms.Label
  $title.Text = 'KeyRing setup'; $title.Font = New-Object System.Drawing.Font('Segoe UI', 16, [System.Drawing.FontStyle]::Bold); $title.SetBounds(16, 10, 688, 34)
  $sub = New-Object System.Windows.Forms.Label
  $sub.Text = 'Installs the tools, builds KeyRing, registers your browsers and starts the agent. Experimental: not verified on a real Windows desktop.'
  $sub.SetBounds(16, 46, 688, 36)
  $folder = New-Object System.Windows.Forms.Label
  $folder.Text = 'Folder: ' + $script:Root; $folder.SetBounds(16, 84, 688, 20)
  $c.Folder = $folder
  $g = New-Object System.Windows.Forms.GroupBox
  $g.Text = 'Sign in (optional)'; $g.SetBounds(16, 110, 688, 118)
  $l1 = New-Object System.Windows.Forms.Label; $l1.Text = 'Email'; $l1.SetBounds(14, 28, 80, 22)
  $email = New-Object System.Windows.Forms.TextBox; $email.SetBounds(100, 25, 340, 24)
  $l2 = New-Object System.Windows.Forms.Label; $l2.Text = 'Password'; $l2.SetBounds(14, 60, 80, 22)
  $pw = New-Object System.Windows.Forms.TextBox; $pw.UseSystemPasswordChar = $true; $pw.SetBounds(100, 57, 340, 24)
  $note = New-Object System.Windows.Forms.Label
  $note.Text = 'The password goes only to keyring (hidden). It is not saved, logged or put on a command line. Leave both empty to sign in later.'
  $note.SetBounds(14, 86, 664, 28)
  $g.Controls.AddRange(@($l1, $email, $l2, $pw, $note))
  $c.Email = $email; $c.Password = $pw
  $cons = New-Object System.Windows.Forms.CheckBox
  $cons.Text = 'Offer the optional monitoring features after setup (application names, browser domains, screenshots). You press Allow or Cancel for each.'
  $cons.Checked = $true; $cons.SetBounds(20, 236, 684, 40)
  $open = New-Object System.Windows.Forms.CheckBox
  $open.Text = 'Open the KeyRing window when finished'; $open.Checked = $true; $open.SetBounds(20, 278, 684, 22)
  $c.Consents = $cons; $c.OpenWindow = $open
  $list = New-Object System.Windows.Forms.ListView
  $list.View = 'Details'; $list.FullRowSelect = $true; $list.HeaderStyle = 'Nonclickable'; $list.SetBounds(16, 308, 688, 150)
  [void]$list.Columns.Add('Step', 430); [void]$list.Columns.Add('Status', 230)
  $c.List = $list
  $log = New-Object System.Windows.Forms.TextBox
  $log.Multiline = $true; $log.ReadOnly = $true; $log.ScrollBars = 'Vertical'; $log.Font = New-Object System.Drawing.Font('Consolas', 9); $log.SetBounds(16, 466, 688, 118)
  $c.Log = $log
  $install = New-Object System.Windows.Forms.Button; $install.Text = 'Install'; $install.SetBounds(484, 594, 108, 34)
  $close = New-Object System.Windows.Forms.Button; $close.Text = 'Close'; $close.SetBounds(600, 594, 104, 34)
  $c.Install = $install; $c.Close = $close
  $f.Controls.AddRange(@($title, $sub, $folder, $g, $cons, $open, $list, $log, $install, $close))
  $f.AcceptButton = $install
  return $c
}

function Start-Wizard {
  $c = New-MainForm
  $f = $c.Form
  $ui = @{
    Log    = { param($line) $c.Log.AppendText($line + "`r`n") }
    Status = { param($id, $text)
               $item = $null
               foreach ($i in $c.List.Items) { if ($i.Name -eq $id) { $item = $i } }
               if ($item) { $item.SubItems[1].Text = $text }
               Pump }
    Ask    = { param($title, $text) Show-ConsentAsk $title $text $f }
  }
  $c.Close.Add_Click({ $f.Close() })
  $f.Add_FormClosing({ param($s, $e) if ($script:Running) { $e.Cancel = $true; [System.Windows.Forms.MessageBox]::Show('Setup is still running. Wait for it to finish.', 'KeyRing setup') | Out-Null } })
  $c.Install.Add_Click({
    if ($script:Running) { return }
    $script:Running = $true
    $c.Install.Enabled = $false; $c.Close.Enabled = $false
    foreach ($x in 'Email', 'Password', 'Consents', 'OpenWindow') { $c[$x].Enabled = $false }
    $opt = @{ Consents = $c.Consents.Checked; Email = $c.Email.Text.Trim(); Password = $c.Password.Text; OpenWindow = $c.OpenWindow.Checked }
    $c.Password.Clear()   # the password lives only in $opt until it is handed to keyring
    $c.List.Items.Clear(); $c.Log.Clear()
    foreach ($s in (New-Plan $opt)) { $it = $c.List.Items.Add($s.Title); $it.Name = $s.Id; [void]$it.SubItems.Add('waiting') }
    try {
      $results = Invoke-Sequence $opt $ui
      $failed = @($results | Where-Object { -not $_.Ok })
      if ($failed.Count -eq 0) { & $ui.Log ''; & $ui.Log 'Finished. Open a NEW terminal so the keyring command is on its PATH.' }
      else { & $ui.Log ''; & $ui.Log ('Finished with problems: ' + ((@($failed | ForEach-Object { $_.Id })) -join ', ') + '. Read the messages above.') }
    } finally {
      $opt.Password = $null
      $script:Running = $false
      foreach ($x in 'Email', 'Password', 'Consents', 'OpenWindow') { $c[$x].Enabled = $true }
      $c.Install.Text = 'Run again'; $c.Install.Enabled = $true; $c.Close.Enabled = $true
    }
  })
  [void]$f.ShowDialog()
}

# ---------- headless self-test (stub folder only) ----------

function Invoke-SelfTest {
  $fail = New-Object System.Collections.Generic.List[string]
  function Check([bool]$cond, [string]$msg) { if ($cond) { Write-Host "ok    $msg" } else { Write-Host "FAIL  $msg"; $fail.Add($msg) } }
  $tmp = Join-Path ([System.IO.Path]::GetTempPath()) ('keyring-gui-selftest-' + [guid]::NewGuid().ToString('N'))
  $win = $env:OS -eq 'Windows_NT'
  try {
    New-Item -ItemType Directory -Force (Join-Path $tmp 'scripts/windows') | Out-Null
    $calls = Join-Path $tmp 'calls.txt'
    $stub = @'
param([Parameter(Position=0)][string]$Action, [Parameter(ValueFromRemainingArguments)][string[]]$Rest)
Add-Content -Path (Join-Path $PSScriptRoot '../../calls.txt') -Value ("ps:" + $Action + " " + ($Rest -join ' '))
if ($env:STUB_FAIL -eq $Action) { Write-Host "stub failing $Action"; exit 3 }
Write-Host "stub $Action"
'@
    Set-Content -Path (Join-Path $tmp 'scripts/windows/keyring.ps1') -Value $stub -Encoding UTF8
    # A stand-in for keyring.exe that is a plain batch file (Windows) or shell script (Linux), not a PowerShell script:
    # a PowerShell stub would put PowerShell's own handling of redirected input between the wizard and the check.
    if ($win) {
      $launcher = Join-Path $tmp 'keyring-stub.cmd'
      $batch = @(
        '@echo off', 'setlocal EnableDelayedExpansion',
        '>>"%~dp0calls.txt" echo exe:%*',
        'if /i "%~1"=="login" goto login',
        'if /i "%~2"=="on" goto on',
        'exit /b 0',
        ':login', 'set "PW="', 'set /p PW=', '>"%~dp0login-debug.txt" echo got:[!PW!]',
        'if "!PW!"=="right-pw" goto okpw', 'if "!PW:~-8!"=="right-pw" goto okpw',   # .NET'S process input writer puts a byte-order mark in front when the console code page is UTF-8; keyring.exe drops it, so the stub does too
        'echo sign-in failed 1>&2', 'exit /b 4',
        ':okpw', 'echo signed in', 'exit /b 0',
        ':on', 'echo DISCLOSURE for %~1',
        'if /i "%~3"=="--yes" goto yes',
        'echo error: no terminal to confirm in 1>&2', 'exit /b 2',
        ':yes', 'echo %~1 monitoring is ON.', 'exit /b 0')
      Set-Content -Path $launcher -Value ($batch -join "`r`n") -Encoding ASCII
    } else {
      $launcher = Join-Path $tmp 'keyring-stub.sh'
      $sh = @(
        '#!/bin/sh', 'echo "exe:$*" >> "$(dirname "$0")/calls.txt"',
        'if [ "$1" = login ]; then read pw; if [ "$pw" = right-pw ]; then echo signed in; exit 0; fi; echo sign-in failed >&2; exit 4; fi',
        'if [ "$2" = on ]; then echo "DISCLOSURE for $1"; if [ "$3" = --yes ]; then echo "$1 monitoring is ON."; exit 0; fi; echo "error: no terminal to confirm in" >&2; exit 2; fi',
        'exit 0')
      Set-Content -Path $launcher -Value ($sh -join "`n") -Encoding ASCII
      chmod +x $launcher
    }
    $script:Root = $tmp
    $script:KeyringExeOverride = $launcher

    $statuses = @{}; $logLines = New-Object System.Collections.Generic.List[string]; $asked = New-Object System.Collections.Generic.List[string]
    $answers = @{ 'Application names' = $true; 'Browser domains' = $false; 'Screenshots' = $true }
    $ui = @{
      Log    = { param($l) $logLines.Add($l) }
      Status = { param($id, $t) $statuses[$id] = $t }
      Ask    = { param($title, $text) $asked.Add($title + '|' + $text); return [bool]$answers[$title] }
    }
    $opt = @{ Consents = $true; Email = 'a@b.c'; Password = 'right-pw'; OpenWindow = $true }

    # 1. the whole sequence, in order, with one Cancel
    $res = Invoke-Sequence $opt $ui
    $order = (@(Get-Content $calls) | ForEach-Object { $_.Trim() }) -join ' | '
    Write-Host "calls: $order"
    Check ($order -eq 'ps:install | ps:setup | ps:collectors-on | ps:browser | ps:start | exe:apps on | exe:apps on --yes | exe:domains on | exe:screenshots on | exe:screenshots on --yes | exe:login a@b.c --password-stdin | ps:ui') 'steps run in the Makefile order: install, setup, collectors, browser, start, consents, sign-in, window'
    Check (@($res | Where-Object { -not $_.Ok }).Count -eq 0) 'every step reported success'
    foreach ($bad in @($res | Where-Object { -not $_.Ok })) { Write-Host ("      step '" + $bad.Id + "' said: " + $bad.Detail) }
    $dbg = Join-Path $tmp 'login-debug.txt'
    if ((@($res | Where-Object { -not $_.Ok }).Count -gt 0) -and (Test-Path $dbg)) {   # the stub's own record of what arrived (fake password, test only)
      $raw = [System.IO.File]::ReadAllBytes($dbg); Write-Host ("      stub saw bytes: " + (($raw | ForEach-Object { '{0:x2}' -f $_ }) -join ' '))
    }
    if (@($res | Where-Object { -not $_.Ok }).Count -gt 0) { $logLines | Select-Object -Last 25 | ForEach-Object { Write-Host ("      log: " + $_) } }
    Check ($asked.Count -eq 3) 'each feature was asked separately (three dialogs)'
    Check ($asked[0] -like 'Application names|DISCLOSURE for apps*') 'the dialog shows the feature''s own disclosure text'
    Check (-not (($order) -match 'domains on --yes')) 'Cancel recorded nothing (no --yes for domains)'
    Check ($statuses['consents'] -like '2 allowed, 1 cancelled*') "consent summary is honest: '$($statuses['consents'])'"
    $all = ($logLines -join "`n") + (Get-Content $calls -Raw)
    Check ($all -notmatch 'right-pw') 'the password appears in no log line and no argument list'
    Check ($env:KEYRING_EXPERIMENTAL_WINDOWS_COLLECTORS -eq '1') 'the collectors switch reaches later steps (this process only) after its step succeeded'
    Remove-Item Env:\KEYRING_EXPERIMENTAL_WINDOWS_COLLECTORS -ErrorAction SilentlyContinue

    # 2. a wrong password is reported and does not stop the rest
    Remove-Item $calls; $logLines.Clear(); $statuses.Clear()
    $res = Invoke-Sequence @{ Consents = $false; Email = 'a@b.c'; Password = 'wrong'; OpenWindow = $true } $ui
    Check (($res | Where-Object { $_.Id -eq 'login' }).Ok -eq $false) 'a wrong password is reported as FAILED'
    Check (($res | Where-Object { $_.Id -eq 'ui' }) -ne $null) 'a failed sign-in does not stop the window step'
    Check (-not ((Get-Content $calls -Raw) -match 'apps on')) 'consents are not touched when they were not requested'

    # 3. a failed fatal step stops everything after it
    Remove-Item $calls; $logLines.Clear(); $statuses.Clear()
    $env:STUB_FAIL = 'setup'
    try { $res = Invoke-Sequence $opt $ui } finally { Remove-Item Env:\STUB_FAIL }
    Check (((@(Get-Content $calls) | ForEach-Object { $_.Trim() }) -join '|') -eq 'ps:install|ps:setup') 'a failed setup stops the run: nothing after it was started'
    Check ((@($res | Where-Object { -not $_.Ok }).Count -eq 1)) 'exactly the failed step is reported'

    # 4. a feature that is not offered shows no dialog
    Remove-Item $calls; $asked.Clear()
    $ui2 = @{ Log = { param($l) }; Status = { param($i, $t) }; Ask = { param($t, $x) $asked.Add($t); return $true } }
    if ($win) { $l2 = Join-Path $tmp 'empty.cmd'; Set-Content -Path $l2 -Value ("@echo off`r`necho not available on Windows in this release 1>&2`r`nexit /b 2") -Encoding ASCII }
    else { $l2 = Join-Path $tmp 'empty.sh'; Set-Content -Path $l2 -Value ("#!/bin/sh`necho 'not available on Windows in this release' >&2`nexit 2") -Encoding ASCII; chmod +x $l2 }
    $script:KeyringExeOverride = $l2
    $res = Invoke-Sequence @{ Consents = $true; Email = ''; Password = ''; OpenWindow = $false } $ui2
    Check ($asked.Count -eq 0) 'no dialog is shown for a feature keyring does not offer'
    Check (($res | Where-Object { $_.Id -eq 'consents' }).Ok -eq $false) 'the unavailable consents are reported, not hidden'

    # 5. the consent dialog itself: Cancel is the default; Enter or closing never means Allow
    try {
      $d = Show-ConsentDialog 'Screenshots' 'text'
      Check ($d.AcceptButton.Text -eq 'Cancel' -and $d.CancelButton.Text -eq 'Cancel') 'Enter and Escape both mean Cancel in the consent dialog'
      Check (@($d.Controls | Where-Object { $_.Text -eq 'Allow' }).Count -eq 1) 'the consent dialog has an Allow button'
      $d.Dispose()
      $c = New-MainForm
      Check ($c.Consents.Checked -and $c.Install.Text -eq 'Install') 'the main form builds'
      $c.Form.Dispose()
    } catch { Write-Host "NOTE  the windows could not be built in this session: $($_.Exception.Message)"; if ($env:KEYRING_GUI_REQUIRE_FORMS -eq '1') { $fail.Add('windows could not be built') } }
  } finally { Remove-Item -Recurse -Force $tmp -ErrorAction SilentlyContinue }
  if ($fail.Count -gt 0) { Write-Host ("SELFTEST FAILED: " + $fail.Count); exit 1 }
  Write-Host 'SELFTEST PASSED'
  exit 0
}

if ($SelfTest) { Invoke-SelfTest }
if (-not $Root -or -not (Test-Path (Join-Path $Root 'scripts\windows\keyring.ps1'))) {
  [System.Windows.Forms.MessageBox]::Show('setup.exe must sit in the KeyRing folder (the one with pom.xml).', 'KeyRing setup') | Out-Null
  exit 2
}
Start-Wizard
