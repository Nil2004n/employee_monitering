# Shared helpers for scripts/windows/keyring.ps1 and scripts/package-windows.ps1 (dot-sourced). EXPERIMENTAL: written on Linux; the
# decision logic is unit-tested with scripts/windows/test-common.ps1, the Windows behaviour is not yet verified on a real machine.
# Keep this file ASCII and free of PowerShell 7-only syntax: Windows PowerShell 5.1 reads a BOM-less file as ANSI.

# ---------------------------------------------------------------- architecture (the OS, not the current process)

# Pure decision. $OsArchitecture is RuntimeInformation.OSArchitecture (X64, X86, Arm64, Arm) or empty when it could not be asked.
# The environment values are only a fallback: a 32-bit process on 64-bit Windows reports PROCESSOR_ARCHITECTURE=x86 and the native
# architecture in PROCESSOR_ARCHITEW6432, which therefore takes precedence. Anything ambiguous or unexpected is 'unknown', never x64.
function Resolve-WindowsArchitecture {
  param([string]$OsArchitecture, [string]$ProcessorArchitecture, [string]$ProcessorArchitectureW6432)
  $known = @{ 'x64' = 'x64'; 'x86' = 'x86'; 'arm64' = 'arm64'; 'arm' = 'arm' }
  $k = "$OsArchitecture".Trim().ToLowerInvariant()
  if ($known.ContainsKey($k)) { return $known[$k] }
  $envMap = @{ 'AMD64' = 'x64'; 'X86' = 'x86'; 'ARM64' = 'arm64'; 'ARM' = 'arm' }
  $arch = "$ProcessorArchitecture".Trim().ToUpperInvariant()
  $wow = "$ProcessorArchitectureW6432".Trim().ToUpperInvariant()
  if ($wow -ne '') {
    if (@('X86', 'AMD64', 'ARM') -notcontains $arch) { return 'unknown' }
    $arch = $wow
  }
  if ($envMap.ContainsKey($arch)) { return $envMap[$arch] }
  return 'unknown'
}

function Get-WindowsArchitecture {
  $os = ''
  try { $os = [string][System.Runtime.InteropServices.RuntimeInformation]::OSArchitecture } catch { $os = '' }
  return (Resolve-WindowsArchitecture $os $env:PROCESSOR_ARCHITECTURE $env:PROCESSOR_ARCHITEW6432)
}

function Test-X64 { return ((Get-WindowsArchitecture) -eq 'x64') }

function Assert-X64 {
  if (-not (Test-X64)) {
    throw "Windows x64 is the only declared target (OS architecture: $(Get-WindowsArchitecture); PROCESSOR_ARCHITECTURE=$env:PROCESSOR_ARCHITECTURE, PROCESSOR_ARCHITEW6432=$env:PROCESSOR_ARCHITEW6432)."
  }
}

# ---------------------------------------------------------------- the experimental collectors switch

# Pure. The switch is a USER-level setting, but a terminal that was already open when "make windows-collectors-on" ran does not have it in its
# environment, and neither does an agent started from that terminal. The effective value is '1' when either the process or the user setting says '1';
# anything else is off (null).
function Resolve-CollectorSwitch {
  param([string]$ProcessValue, [string]$UserValue)
  if ($ProcessValue -eq '1' -or $UserValue -eq '1') { return '1' }
  return $null
}

# Gives THIS process (and so the keyring commands and the agent it starts) the effective switch.
function Update-CollectorSwitch {
  $name = 'KEYRING_EXPERIMENTAL_WINDOWS_COLLECTORS'
  $v = Resolve-CollectorSwitch ([Environment]::GetEnvironmentVariable($name, 'Process')) ([Environment]::GetEnvironmentVariable($name, 'User'))
  if ($v) { Set-Item -Path "env:$name" -Value $v }
}

# ---------------------------------------------------------------- PATH of THIS process

# Pure. Keeps every entry of $Current in its order, then appends the entries of $Registry that are missing (case-insensitive, trailing
# backslash ignored). Never drops anything: a tool put on this process's PATH by the shell, a profile or a CI step must stay visible.
function Merge-PathLists {
  param([string]$Current, [string]$Registry)
  $seen = @{}
  $out = New-Object System.Collections.Generic.List[string]
  foreach ($e in @(("$Current;$Registry") -split ';')) {
    if ($e -eq '') { continue }
    $k = $e.TrimEnd('\').ToLowerInvariant()
    if ($seen.ContainsKey($k)) { continue }
    $seen[$k] = $true
    $out.Add($e)
  }
  return ($out -join ';')
}

# Adds what installers wrote to the machine and user PATH since this terminal opened, without losing what is already on this process's PATH.
function Update-ProcessPath {
  $m = [Environment]::GetEnvironmentVariable('Path', 'Machine'); $u = [Environment]::GetEnvironmentVariable('Path', 'User')
  $env:Path = Merge-PathLists $env:Path ((@($m, $u) | Where-Object { $_ }) -join ';')
}

# ---------------------------------------------------------------- Java (no PATH or user-environment changes)

# Runs "java -version" as a real process (stdout and stderr read intentionally, no PowerShell error stream involved, so it behaves
# the same in Windows PowerShell 5.1 and 7) and checks the exit status. Ok only for a running Java of at least $MinMajor.
function Get-JavaMajor {
  param([string]$Java = 'java', [int]$MinMajor = 21)
  $r = [pscustomobject]@{ Ok = $false; Major = 0; Detail = '' }
  $cmd = Get-Command $Java -ErrorAction SilentlyContinue | Select-Object -First 1
  if (-not $cmd) { $r.Detail = "$Java was not found"; return $r }
  $path = $cmd.Source
  if (-not $path) { $path = $cmd.Path }
  $psi = New-Object System.Diagnostics.ProcessStartInfo
  $psi.FileName = $path
  $psi.Arguments = '-version'
  $psi.UseShellExecute = $false
  $psi.RedirectStandardOutput = $true
  $psi.RedirectStandardError = $true
  $psi.CreateNoWindow = $true
  try { $p = [System.Diagnostics.Process]::Start($psi) } catch { $r.Detail = "$path could not be started"; return $r }
  $outTask = $p.StandardOutput.ReadToEndAsync()
  $errTask = $p.StandardError.ReadToEndAsync()
  if (-not $p.WaitForExit(20000)) { try { $p.Kill() } catch { }; $r.Detail = "$path did not finish"; return $r }
  $p.WaitForExit()
  if ($p.ExitCode -ne 0) { $r.Detail = "$path exited with status $($p.ExitCode)"; return $r }
  $text = $errTask.Result + "`n" + $outTask.Result
  $m = [regex]::Match($text, '(?i)version\s+"(\d+)(?:\.(\d+))?')
  if (-not $m.Success) { $r.Detail = "$path printed no version"; return $r }
  $major = [int]$m.Groups[1].Value
  if ($major -eq 1 -and $m.Groups[2].Success) { $major = [int]$m.Groups[2].Value }   # 1.8.0 means Java 8
  $r.Major = $major
  if ($major -lt $MinMajor) { $r.Detail = "Java $major is older than the required $MinMajor"; return $r }
  $r.Ok = $true
  return $r
}

# Looks for a usable JDK (java AND jpackage, version ok). Changes nothing: no PATH, no JAVA_HOME, no user environment.
# Returns @{ Home; Bin } or $null.
function Find-Jdk {
  $java = Get-Command java -ErrorAction SilentlyContinue | Select-Object -First 1
  $jp = Get-Command jpackage -ErrorAction SilentlyContinue | Select-Object -First 1
  if ($java -and $jp) {
    $v = Get-JavaMajor $java.Source
    if ($v.Ok) { $bin = Split-Path $java.Source; return [pscustomobject]@{ Home = (Split-Path $bin); Bin = $bin } }
  }
  # JAVA_HOME is the standard signal (setup-java, SDK managers, a shell profile set it); it is only READ here.
  if ($env:JAVA_HOME) {
    $bin = Join-Path $env:JAVA_HOME 'bin'
    $ext = if ($env:OS -eq 'Windows_NT') { '.exe' } else { '' }
    if ((Test-Path (Join-Path $bin ('jpackage' + $ext))) -and (Test-Path (Join-Path $bin ('java' + $ext)))) {
      $v = Get-JavaMajor (Join-Path $bin ('java' + $ext))
      if ($v.Ok) { return [pscustomobject]@{ Home = $env:JAVA_HOME; Bin = $bin } }
    }
  }
  $roots = @($env:ProgramFiles, $env:LOCALAPPDATA) | Where-Object { $_ }
  $dirs = foreach ($b in $roots) { Get-ChildItem (Join-Path $b 'Eclipse Adoptium') -Directory -Filter 'jdk-*' -ErrorAction SilentlyContinue }
  foreach ($d in @($dirs | Sort-Object Name -Descending)) {
    $bin = Join-Path $d.FullName 'bin'
    if (-not (Test-Path (Join-Path $bin 'jpackage.exe'))) { continue }
    $v = Get-JavaMajor (Join-Path $bin 'java.exe')
    if ($v.Ok) { return [pscustomobject]@{ Home = $d.FullName; Bin = $bin } }
  }
  return $null
}

# Makes a found JDK the one used by THIS process only (and the processes it starts).
function Use-Jdk($jdk) {
  $env:JAVA_HOME = $jdk.Home
  if (($env:Path -split ';') -notcontains $jdk.Bin) { $env:Path = $jdk.Bin + ';' + $env:Path }
}

function Find-Mvn {
  if ($env:MVN) { return $env:MVN }
  $c = Get-Command mvn.cmd -ErrorAction SilentlyContinue | Select-Object -First 1
  if ($c) { return $c.Source }
  $tools = Join-Path $env:LOCALAPPDATA 'keyring-tools'
  $own = Get-ChildItem $tools -Directory -Filter 'apache-maven-*' -ErrorAction SilentlyContinue | Sort-Object Name -Descending | Select-Object -First 1
  if ($own -and (Test-Path (Join-Path $own.FullName 'bin\mvn.cmd'))) { return (Join-Path $own.FullName 'bin\mvn.cmd') }
  throw 'Maven not found: run "make install-win", install it (winget install Apache.Maven) or set MVN'
}

# ---------------------------------------------------------------- the user PATH entry KeyRing manages

# Pure. Returns the new PATH text: exactly one entry for $NewDir; any OTHER entry that is one of this repository's own package folders
# ($DistRoot\keyring-agent-<version>-windows-<arch>\keyring) is obsolete and removed; every other entry, similar-looking or not, is kept as is.
function Update-OwnedPathEntries {
  param([string]$PathValue, [string]$DistRoot, [string]$NewDir)
  $owned = '^' + [regex]::Escape($DistRoot.TrimEnd('\')) + '\\keyring-agent-[^\\]+-windows-[^\\]+\\keyring$'
  $new = $NewDir.TrimEnd('\')
  $out = New-Object System.Collections.Generic.List[string]
  $placed = $false
  foreach ($e in @($PathValue -split ';')) {
    if ($e -eq '') { continue }
    $n = $e.TrimEnd('\')
    if ($n -ieq $new) {
      if (-not $placed) { $out.Add($e); $placed = $true }
      continue
    }
    if ($n -imatch $owned) { continue }
    $out.Add($e)
  }
  if (-not $placed) { $out.Add($NewDir) }
  return ($out -join ';')
}

# The unexpanded user PATH (so %VARS% in other entries survive) and a write that keeps its type and tells running programs.
function Get-UserPathRaw { return [string](Get-Item 'HKCU:\Environment').GetValue('Path', '', 'DoNotExpandEnvironmentNames') }
function Set-UserPathRaw([string]$Value) {
  Set-ItemProperty -Path 'HKCU:\Environment' -Name 'Path' -Value $Value -Type ExpandString
  [Environment]::SetEnvironmentVariable('KEYRING_ENV_REFRESH', '1', 'User')   # setting and removing a variable broadcasts the change
  [Environment]::SetEnvironmentVariable('KEYRING_ENV_REFRESH', $null, 'User')
}

# ---------------------------------------------------------------- replacing a package safely

# Pure. From a list of process objects (ProcessId, ExecutablePath, CommandLine) returns those running from, or started with a path inside, $PackageDir.
function Select-ProcessesInPackage {
  param($Processes, [string]$PackageDir, [int]$ExceptProcessId = 0)
  $needle = ($PackageDir.TrimEnd('\') + '\').ToLowerInvariant()
  foreach ($p in @($Processes)) {
    if ($p.ProcessId -eq $ExceptProcessId) { continue }
    $exe = "$($p.ExecutablePath)".ToLowerInvariant()
    $cl = "$($p.CommandLine)".ToLowerInvariant()
    if ($exe.StartsWith($needle) -or $cl.Contains($needle)) { $p }
  }
}

function Get-PackageProcesses([string]$PackageDir) {
  $procs = @(Get-CimInstance Win32_Process -ErrorAction SilentlyContinue)
  return @(Select-ProcessesInPackage $procs $PackageDir $PID)
}

# A rename with a few bounded retries for a transient lock (antivirus, indexer). Never loops forever.
function Move-WithRetry([string]$From, [string]$To, [int]$Tries = 5) {
  for ($i = 1; $i -le $Tries; $i++) {
    try { Move-Item -LiteralPath $From -Destination $To -ErrorAction Stop; return }
    catch { if ($i -eq $Tries) { throw "cannot move $From (files in use?): $($_.Exception.Message)" }; Start-Sleep -Milliseconds (200 * $i) }
  }
}

function Remove-IfEmpty([string]$Dir) {
  try { if ((Test-Path $Dir) -and @(Get-ChildItem -LiteralPath $Dir -Force).Count -eq 0) { [System.IO.Directory]::Delete($Dir) } } catch { }
}

# Moves one old package item aside. First the whole folder. If only the FOLDER itself is held (another terminal whose current folder is inside it,
# an open File Explorer window), its CONTENTS can still be moved: they are moved instead and the empty folder is left in place (the build then
# creates the new package inside it). Returns 'whole' or 'contents'. On failure everything it moved is put back and it throws.
function Move-PackageAside([string]$From, [string]$To) {
  try { Move-WithRetry $From $To 3; return 'whole' }
  catch {
    $first = $_.Exception.Message
    if (-not (Test-Path -LiteralPath $From -PathType Container)) { throw }
    New-Item -ItemType Directory -Force $To | Out-Null
    $kids = New-Object System.Collections.Generic.List[string]
    try {
      foreach ($k in @(Get-ChildItem -LiteralPath $From -Force)) { Move-WithRetry $k.FullName (Join-Path $To $k.Name) 3; $kids.Add($k.Name) }
    } catch {
      foreach ($n in $kids) { Move-Item -LiteralPath (Join-Path $To $n) -Destination (Join-Path $From $n) -ErrorAction SilentlyContinue }
      Remove-IfEmpty $To
      throw "cannot replace the previous package: $first Close any terminal whose current folder is inside dist\, any File Explorer window showing it, run make stop and close keyring-ui, then run make setup-win again. Nothing was changed."
    }
    Write-Host "the previous package folder itself is in use (a terminal or Explorer window is inside it); its contents were moved aside instead"
    return 'contents'
  }
}

# Puts an item moved by Move-PackageAside back.
function Restore-PackageAside([string]$Prev, [string]$DistDir, $item) {
  $from = Join-Path $Prev $item.Name
  $to = Join-Path $DistDir $item.Name
  if ($item.Mode -eq 'contents') {
    New-Item -ItemType Directory -Force $to | Out-Null
    foreach ($k in @(Get-ChildItem -LiteralPath $from -Force -ErrorAction SilentlyContinue)) { Move-Item -LiteralPath $k.FullName -Destination (Join-Path $to $k.Name) -ErrorAction SilentlyContinue }
    Remove-IfEmpty $from
  } else {
    Move-Item -LiteralPath $from -Destination $to -ErrorAction SilentlyContinue
  }
}

# Keeps the previous package until the new one is built AND validated. $Build and $Validate are script blocks; either may throw.
# On any failure the new output is removed and the previous package is put back, so the old executable is still usable.
function Invoke-SafeReplace {
  param([string]$DistDir, [scriptblock]$Build, [scriptblock]$Validate)
  $prev = Join-Path $DistDir '.previous'
  $pattern = 'keyring-agent-*-windows-*'
  New-Item -ItemType Directory -Force $DistDir | Out-Null
  $moved = New-Object System.Collections.Generic.List[object]
  $olds = @(Get-ChildItem $DistDir -Filter $pattern -ErrorAction SilentlyContinue)
  if ($olds.Count -eq 0 -and (Test-Path $prev)) {
    # an earlier run died between moving the package aside and finishing: put the working package back first
    foreach ($f in @(Get-ChildItem $prev -Filter $pattern -ErrorAction SilentlyContinue)) {
      Restore-PackageAside $prev $DistDir ([pscustomobject]@{ Name = $f.Name; Mode = $(if ($f.PSIsContainer) { 'contents' } else { 'whole' }) })
    }
    Remove-IfEmpty $prev
    $olds = @(Get-ChildItem $DistDir -Filter $pattern -ErrorAction SilentlyContinue)
  }
  if ($olds.Count -gt 0) {
    if (Test-Path $prev) { Remove-Item -LiteralPath $prev -Recurse -Force -ErrorAction SilentlyContinue }
    New-Item -ItemType Directory -Force $prev | Out-Null
    try {
      foreach ($o in $olds) { $mode = Move-PackageAside $o.FullName (Join-Path $prev $o.Name); $moved.Add([pscustomobject]@{ Name = $o.Name; Mode = $mode }) }
    } catch {
      foreach ($m in $moved) { Restore-PackageAside $prev $DistDir $m }
      Remove-IfEmpty $prev
      throw
    }
  }
  try {
    & $Build
    & $Validate
  } catch {
    $why = $_
    foreach ($f in @(Get-ChildItem $DistDir -Filter $pattern -ErrorAction SilentlyContinue)) { Remove-Item -LiteralPath $f.FullName -Recurse -Force -ErrorAction SilentlyContinue }
    foreach ($m in $moved) { Restore-PackageAside $prev $DistDir $m }
    Remove-IfEmpty $prev
    throw $why
  }
  if (Test-Path $prev) { Remove-Item -LiteralPath $prev -Recurse -Force -ErrorAction SilentlyContinue }
}
