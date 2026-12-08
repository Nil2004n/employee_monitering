# Self-test of scripts/windows/common.ps1. Plain PowerShell (no Pester), runs in Windows PowerShell 5.1 and PowerShell 7.
# Decision logic and temp-folder behaviour only: it touches no registry, no user environment and no real package.
# Exit status 0 = all passed. Run:  powershell -NoProfile -File scripts/windows/test-common.ps1   (or pwsh -File ...)
$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'common.ps1')
$script:failed = 0; $script:passed = 0
function Check([string]$name, $actual, $expected) {
  if ("$actual" -ceq "$expected") { $script:passed++; Write-Host "PASS  $name" }
  else { $script:failed++; Write-Host "FAIL  $name : expected [$expected] got [$actual]" }
}
$isWin = ($env:OS -eq 'Windows_NT')
Write-Host "PowerShell $($PSVersionTable.PSVersion) on $(if ($isWin) { 'Windows' } else { 'non-Windows' })"

# ---- B5/B6: architecture decision (pure)
Check 'native x64 (OS query)'                   (Resolve-WindowsArchitecture 'X64' '' '') 'x64'
Check 'x86 process on x64 (OS query)'           (Resolve-WindowsArchitecture 'X64' 'x86' 'AMD64') 'x64'
Check 'ARM64 (OS query)'                        (Resolve-WindowsArchitecture 'Arm64' 'AMD64' '') 'arm64'
Check 'x86 (OS query)'                          (Resolve-WindowsArchitecture 'X86' 'x86' '') 'x86'
Check 'fallback: native x64'                    (Resolve-WindowsArchitecture '' 'AMD64' '') 'x64'
Check 'fallback: 32-bit process on x64'         (Resolve-WindowsArchitecture '' 'x86' 'AMD64') 'x64'
Check 'fallback: x64 emulated on ARM64 is NOT x64' (Resolve-WindowsArchitecture '' 'AMD64' 'ARM64') 'arm64'
Check 'fallback: native ARM64'                  (Resolve-WindowsArchitecture '' 'ARM64' '') 'arm64'
Check 'fallback: actual x86'                    (Resolve-WindowsArchitecture '' 'x86' '') 'x86'
Check 'fallback: missing'                       (Resolve-WindowsArchitecture '' '' '') 'unknown'
Check 'fallback: unexpected value'              (Resolve-WindowsArchitecture '' 'sparc' '') 'unknown'
Check 'fallback: ambiguous pair'                (Resolve-WindowsArchitecture '' 'ARM64' 'AMD64') 'unknown'
Check 'OS query garbage falls to env, then unknown' (Resolve-WindowsArchitecture 'wasm' '' '') 'unknown'

# ---- B8: java version detection against fake java programs
$tmp = Join-Path ([System.IO.Path]::GetTempPath()) ("kr-test-" + [guid]::NewGuid().ToString('N'))
New-Item -ItemType Directory -Force $tmp | Out-Null
function New-FakeJava([string]$name, [string]$banner, [int]$exit) {
  $dir = Join-Path $tmp $name; New-Item -ItemType Directory -Force $dir | Out-Null
  if ($isWin) {
    $lines = @('@echo off')
    if ($banner) { $lines += "echo $banner 1>&2" }
    $lines += "exit /b $exit"
    Set-Content -Path (Join-Path $dir 'java.cmd') -Value $lines -Encoding ascii
    return (Join-Path $dir 'java.cmd')
  }
  $f = Join-Path $dir 'java'
  $body = "#!/bin/sh`n"
  if ($banner) { $body += "echo '$banner' >&2`n" }
  $body += "exit $exit`n"
  [System.IO.File]::WriteAllText($f, $body)
  & chmod +x $f
  return $f
}
$j21 = New-FakeJava 'j21' 'openjdk version "21.0.13" 2026-10-21' 0
$j17 = New-FakeJava 'j17' 'openjdk version "17.0.9" 2023-10-17' 0
$j25 = New-FakeJava 'j25' 'openjdk version "25.0.1" 2026-10-21' 0
$j8  = New-FakeJava 'j8'  'java version "1.8.0_391"' 0
$jbad = New-FakeJava 'jbad' 'this is not a java banner' 0
$jempty = New-FakeJava 'jempty' '' 0
$jfail = New-FakeJava 'jfail' 'openjdk version "21.0.13" 2026-10-21' 3
$r = Get-JavaMajor $j21;   Check 'java 21 accepted'               "$($r.Ok)/$($r.Major)" 'True/21'
$r = Get-JavaMajor $j25;   Check 'java 25 accepted'               "$($r.Ok)/$($r.Major)" 'True/25'
$r = Get-JavaMajor $j17;   Check 'java 17 rejected'               "$($r.Ok)/$($r.Major)" 'False/17'
$r = Get-JavaMajor $j8;    Check 'java 1.8 is Java 8, rejected'   "$($r.Ok)/$($r.Major)" 'False/8'
$r = Get-JavaMajor $jbad;  Check 'garbage banner rejected'        "$($r.Ok)" 'False'
$r = Get-JavaMajor $jempty;Check 'empty output rejected'          "$($r.Ok)" 'False'
$r = Get-JavaMajor $jfail; Check 'valid banner + nonzero exit rejected' "$($r.Ok)" 'False'
Check 'nonzero exit is named in the detail'      ($r.Detail -match 'status 3') 'True'
$r = Get-JavaMajor (Join-Path $tmp 'nope\java');  Check 'missing executable rejected' "$($r.Ok)" 'False'
Check 'missing executable is named in the detail' ($r.Detail -match 'not found') 'True'

# ---- process PATH is merged, never replaced (the CI failure: setup-java's Java was dropped)
Check 'process-only entries are kept'            (Merge-PathLists 'C:\java\bin;C:\a' 'C:\a;C:\new') 'C:\java\bin;C:\a;C:\new'
Check 'registry-only entries are appended'       (Merge-PathLists 'C:\a' 'C:\b;C:\c') 'C:\a;C:\b;C:\c'
Check 'duplicates are dropped, case-insensitive' (Merge-PathLists 'C:\A\' 'c:\a;C:\b') 'C:\A\;C:\b'
Check 'empty parts are ignored'                  (Merge-PathLists ';C:\a;;' ';') 'C:\a'
if (-not $isWin) {
  $jh = Join-Path $tmp 'jhome'; $jb = Join-Path $jh 'bin'; New-Item -ItemType Directory -Force $jb | Out-Null
  Copy-Item $j21 (Join-Path $jb 'java'); [System.IO.File]::WriteAllText((Join-Path $jb 'jpackage'), "#!/bin/sh`nexit 0`n")
  & chmod +x (Join-Path $jb 'java') (Join-Path $jb 'jpackage')
  $savedPath = $env:PATH; $savedHome = $env:JAVA_HOME
  $env:PATH = $tmp; $env:JAVA_HOME = $jh
  $f = Find-Jdk
  $env:PATH = $savedPath; $env:JAVA_HOME = $savedHome
  Check 'Find-Jdk honours JAVA_HOME when java is not on PATH' "$($f.Home)" $jh
}

# ---- collectors switch: a stale terminal still gets the user-level value
Check 'user-level on, process unset'             (Resolve-CollectorSwitch '' '1') '1'
Check 'process on, user unset'                   (Resolve-CollectorSwitch '1' '') '1'
Check 'both unset is off'                        ("$(Resolve-CollectorSwitch '' '')") ''
Check 'anything other than 1 is off'             ("$(Resolve-CollectorSwitch '0' 'yes')") ''

# ---- B10: discovery changes nothing
$beforePath = $env:Path; $beforeHome = $env:JAVA_HOME
$null = Find-Jdk
Check 'Find-Jdk leaves PATH alone (process)'     ($env:Path -ceq $beforePath) 'True'
Check 'Find-Jdk leaves JAVA_HOME alone (process)' ("$env:JAVA_HOME" -ceq "$beforeHome") 'True'

# ---- B14: owned PATH entries (pure)
$dist = 'C:\work\repo\dist'
$new = 'C:\work\repo\dist\keyring-agent-0.3.0-windows-x86_64\keyring'
$old = 'C:\work\repo\dist\keyring-agent-0.2.0-phase2-windows-x86_64\keyring'
$other = 'C:\other\dist\keyring-agent-0.2.0-windows-x86_64\keyring'          # similar-looking, another repository
$tools = 'C:\work\repo\dist\keyring-agent-tools'                              # similar-looking, not a package folder
$unrel = 'C:\Windows\System32;%USERPROFILE%\bin;' + $other + ';' + $tools
Check 'adds the entry once'                      (Update-OwnedPathEntries $unrel $dist $new) ($unrel + ';' + $new)
$once = Update-OwnedPathEntries $unrel $dist $new
Check 'repeat setup does not grow PATH'          (Update-OwnedPathEntries $once $dist $new) $once
Check 'obsolete owned entry is replaced'         (Update-OwnedPathEntries ('C:\a;' + $old + ';C:\b') $dist $new) ('C:\a;C:\b;' + $new)
Check 'duplicates collapse to one'               (Update-OwnedPathEntries ($new + ';C:\a;' + $new + '\') $dist $new) ($new + ';C:\a')
Check 'unrelated and look-alike entries kept'    ((Update-OwnedPathEntries $unrel $dist $new) -split ';' -contains $other) 'True'
Check 'look-alike non-package folder kept'       ((Update-OwnedPathEntries $unrel $dist $new) -split ';' -contains $tools) 'True'
Check 'unexpanded variables kept'                ((Update-OwnedPathEntries $unrel $dist $new) -split ';' -contains '%USERPROFILE%\bin') 'True'
Check 'case-insensitive match of the same entry' (Update-OwnedPathEntries ($new.ToUpper()) $dist $new) ($new.ToUpper())

# ---- B2: which processes block a replacement (pure)
$pkg = 'C:\work\repo\dist\keyring-agent-0.2.0-windows-x86_64'
$procs = @(
  [pscustomobject]@{ ProcessId = 10; ExecutablePath = $pkg + '\keyring\runtime\bin\javaw.exe'; CommandLine = '' },
  [pscustomobject]@{ ProcessId = 11; ExecutablePath = 'C:\Windows\notepad.exe'; CommandLine = 'notepad' },
  [pscustomobject]@{ ProcessId = 12; ExecutablePath = 'C:\Java\bin\java.exe'; CommandLine = ('java -cp ' + $pkg + '\keyring\app\keyring-agent.jar Main') },
  [pscustomobject]@{ ProcessId = 13; ExecutablePath = 'C:\work\repo\dist\keyring-agent-0.2.0-windows-x86_64-other\x.exe'; CommandLine = '' }
)
$hit = @(Select-ProcessesInPackage $procs $pkg 0 | ForEach-Object { $_.ProcessId })
Check 'finds the agent by path and by command line' ($hit -join ',') '10,12'
Check 'ignores this process'                     (@(Select-ProcessesInPackage $procs $pkg 10 | ForEach-Object { $_.ProcessId }) -join ',') '12'

# ---- B2: safe replacement with temp folders
function New-Pkg([string]$dist, [string]$name, [string]$marker) {
  $d = Join-Path $dist $name; New-Item -ItemType Directory -Force (Join-Path $d 'keyring') | Out-Null
  Set-Content -Path (Join-Path $d 'keyring\keyring.exe') -Value $marker -Encoding ascii
}
$d1 = Join-Path $tmp 'dist1'; New-Item -ItemType Directory -Force $d1 | Out-Null
New-Pkg $d1 'keyring-agent-0.1.0-windows-x86_64' 'OLD'
$ok = $false
try { Invoke-SafeReplace $d1 { throw 'injected build failure' } { } } catch { $ok = ($_.Exception.Message -match 'injected build failure') }
Check 'build failure is reported'                "$ok" 'True'
Check 'build failure keeps the old executable'   ((Get-Content (Join-Path $d1 'keyring-agent-0.1.0-windows-x86_64\keyring\keyring.exe'))) 'OLD'
Check 'no stray previous folder after a failure' (Test-Path (Join-Path $d1 '.previous')) 'False'
$ok = $false
try { Invoke-SafeReplace $d1 { New-Pkg $d1 'keyring-agent-0.2.0-windows-x86_64' 'NEW' } { throw 'injected validation failure' } } catch { $ok = $true }
Check 'validation failure is reported'           "$ok" 'True'
Check 'validation failure keeps the old executable' ((Get-Content (Join-Path $d1 'keyring-agent-0.1.0-windows-x86_64\keyring\keyring.exe'))) 'OLD'
Check 'validation failure removes the new output' (Test-Path (Join-Path $d1 'keyring-agent-0.2.0-windows-x86_64')) 'False'
Invoke-SafeReplace $d1 { New-Pkg $d1 'keyring-agent-0.2.0-windows-x86_64' 'NEW' } { if (-not (Test-Path (Join-Path $d1 'keyring-agent-0.2.0-windows-x86_64\keyring\keyring.exe'))) { throw 'x' } }
Check 'success installs the new package'         ((Get-Content (Join-Path $d1 'keyring-agent-0.2.0-windows-x86_64\keyring\keyring.exe'))) 'NEW'
Check 'success removes the old package'          (Test-Path (Join-Path $d1 'keyring-agent-0.1.0-windows-x86_64')) 'False'
Check 'success leaves no previous folder'        (Test-Path (Join-Path $d1 '.previous')) 'False'
# an earlier run died after moving the package aside: it is restored before anything else
$d2 = Join-Path $tmp 'dist2'; New-Item -ItemType Directory -Force (Join-Path $d2 '.previous') | Out-Null
New-Pkg (Join-Path $d2 '.previous') 'keyring-agent-0.1.0-windows-x86_64' 'OLD'
$ok = $false
try { Invoke-SafeReplace $d2 { throw 'boom' } { } } catch { $ok = $true }
Check 'an interrupted earlier run is recovered'  ((Get-Content (Join-Path $d2 'keyring-agent-0.1.0-windows-x86_64\keyring\keyring.exe'))) 'OLD'

# ---- the previous package FOLDER is held (a terminal inside it, an Explorer window) but its contents can be moved
# Move-WithRetry is replaced from here on by a version that refuses chosen paths, to model the lock; everything else is the real code.
$script:locked = @()
function Move-WithRetry {
  param([string]$From, [string]$To, [int]$Tries = 5)
  if ($script:locked -contains $From) { throw "cannot move $From (files in use?): Access to the path '$From' is denied." }
  Move-Item -LiteralPath $From -Destination $To -ErrorAction Stop
}
$d3 = Join-Path $tmp 'dist3'; New-Item -ItemType Directory -Force $d3 | Out-Null
$oldDir = Join-Path $d3 'keyring-agent-0.1.0-windows-x86_64'
New-Pkg $d3 'keyring-agent-0.1.0-windows-x86_64' 'OLD'
$script:locked = @($oldDir)
Invoke-SafeReplace $d3 { New-Pkg $d3 'keyring-agent-0.1.0-windows-x86_64' 'NEW' } { if (-not (Test-Path (Join-Path $oldDir 'keyring\keyring.exe'))) { throw 'x' } }
Check 'a held folder: the new package is built inside it' ((Get-Content (Join-Path $oldDir 'keyring\keyring.exe'))) 'NEW'
Check 'a held folder: nothing is left in .previous'      (Test-Path (Join-Path $d3 '.previous')) 'False'
# the same, but the build fails: the old contents come back into the held folder
$d4 = Join-Path $tmp 'dist4'; New-Item -ItemType Directory -Force $d4 | Out-Null
$oldDir4 = Join-Path $d4 'keyring-agent-0.1.0-windows-x86_64'
New-Pkg $d4 'keyring-agent-0.1.0-windows-x86_64' 'OLD'
$script:locked = @($oldDir4)
$ok = $false
try { Invoke-SafeReplace $d4 { New-Pkg $d4 'keyring-agent-0.1.0-windows-x86_64' 'PARTIAL'; throw 'injected build failure' } { } } catch { $ok = ($_.Exception.Message -match 'injected build failure') }
Check 'a held folder + failed build is reported'          "$ok" 'True'
Check 'a held folder + failed build restores the old exe' ((Get-Content (Join-Path $oldDir4 'keyring\keyring.exe'))) 'OLD'
Check 'a held folder + failed build leaves no .previous'  (Test-Path (Join-Path $d4 '.previous')) 'False'
# the folder AND a file inside it are held: nothing can be moved, the old package is untouched and the message says what to close
$d5 = Join-Path $tmp 'dist5'; New-Item -ItemType Directory -Force $d5 | Out-Null
$oldDir5 = Join-Path $d5 'keyring-agent-0.1.0-windows-x86_64'
New-Pkg $d5 'keyring-agent-0.1.0-windows-x86_64' 'OLD'
$script:locked = @($oldDir5, (Join-Path $oldDir5 'keyring'))
$msg = ''
try { Invoke-SafeReplace $d5 { throw 'the build must not run' } { } } catch { $msg = $_.Exception.Message }
Check 'everything held: the old package is untouched'     ((Get-Content (Join-Path $oldDir5 'keyring\keyring.exe'))) 'OLD'
Check 'everything held: the message says what to close'   ($msg -match 'Close any terminal whose current folder is inside dist') 'True'
Check 'everything held: the build did not run'            ($msg -notmatch 'must not run') 'True'
$script:locked = @()

Remove-Item -LiteralPath $tmp -Recurse -Force -ErrorAction SilentlyContinue
Write-Host "$script:passed passed, $script:failed failed"
if ($script:failed -gt 0) { exit 1 }
exit 0
