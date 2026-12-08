# Windows helper behind mk/windows.mk. EXPERIMENTAL: written on Linux, never run on Windows. No elevation; per-user only.
param([Parameter(Mandatory, Position = 0)][string]$Action, [Parameter(ValueFromRemainingArguments)][string[]]$Rest)
$ErrorActionPreference = 'Stop'
# Tools installed by winget or by this script are not on PATH in a terminal that was already open: rebuild it from the registry.
function Refresh-Path {
  $m = [Environment]::GetEnvironmentVariable('Path', 'Machine'); $u = [Environment]::GetEnvironmentVariable('Path', 'User')
  $env:Path = (@($m, $u) | Where-Object { $_ }) -join ';'
  foreach ($v in 'MVN', 'JAVA_HOME') { $x = [Environment]::GetEnvironmentVariable($v, 'User'); if ($x -and -not (Get-Item "env:$v" -ErrorAction SilentlyContinue)) { Set-Item "env:$v" $x } }
}
Refresh-Path
$root = (Resolve-Path (Join-Path $PSScriptRoot '..\..')).Path
Set-Location $root
$profileDir = if ($env:KEYRING_HOME) { $env:KEYRING_HOME } else { Join-Path $env:USERPROFILE '.keyring-agent' }
$config = Join-Path $profileDir 'keyring.properties'

function Find-Image {
  if (-not (Test-Path dist)) { return $null }
  Get-ChildItem dist -Directory -Filter 'keyring-agent-*-windows-*' | Sort-Object LastWriteTime | Select-Object -Last 1
}
function Keyring-Exe {
  $img = Find-Image
  $exe = if ($img) { Join-Path $img.FullName 'keyring\keyring.exe' }
  if (-not $exe -or -not (Test-Path $exe)) { throw 'not built yet: run "make setup"' }
  $exe
}
function Need-X64 { if ($env:PROCESSOR_ARCHITECTURE -ne 'AMD64') { throw "Windows x64 is the only declared target (found $env:PROCESSOR_ARCHITECTURE)." } }
function Find-Jdk {
  # Temurin does not always put itself on PATH: look in its usual folders and add the newest 21 to this session and to the user PATH.
  if ((Get-Command jpackage -ErrorAction SilentlyContinue) -and (Get-Command java -ErrorAction SilentlyContinue)) {
    $v = (& java -version 2>&1 | Select-Object -First 1) -replace '^[^"]*"(\d+).*$', '$1'
    if ([int]$v -ge 21) { return $true }
  }
  $dirs = foreach ($b in $env:ProgramFiles, $env:LOCALAPPDATA) { if ($b) { Get-ChildItem (Join-Path $b 'Eclipse Adoptium') -Directory -Filter 'jdk-21*' -ErrorAction SilentlyContinue } }
  $jdk = $dirs | Where-Object { Test-Path (Join-Path $_.FullName 'bin\jpackage.exe') } | Sort-Object Name | Select-Object -Last 1
  if (-not $jdk) { return $false }
  $bin = Join-Path $jdk.FullName 'bin'
  $env:Path = "$bin;$env:Path"
  $up = [Environment]::GetEnvironmentVariable('Path', 'User')
  if (($up -split ';') -notcontains $bin) { [Environment]::SetEnvironmentVariable('Path', ($up.TrimEnd(';') + ';' + $bin), 'User') }
  [Environment]::SetEnvironmentVariable('JAVA_HOME', $jdk.FullName, 'User'); $env:JAVA_HOME = $jdk.FullName
  return $true
}
function Winget-Install($id, $what) {
  if (-not (Get-Command winget -ErrorAction SilentlyContinue)) { throw "winget not found: install 'App Installer' from the Microsoft Store, or install $what yourself" }
  Write-Host "installing $what ($id)"
  & winget install --id $id -e --accept-package-agreements --accept-source-agreements
  if ($LASTEXITCODE -ne 0 -and $LASTEXITCODE -ne -1978335189) { throw "winget could not install $what (exit $LASTEXITCODE)" }   # -1978335189: already installed
  Refresh-Path
}
function Install-MavenZip {
  # Fallback when winget has no Maven: the official Apache archive, SHA-512 checked, per user, no admin.
  $ver = '3.9.9'; $base = "https://archive.apache.org/dist/maven/maven-3/$ver/binaries/apache-maven-$ver-bin.zip"
  $dest = Join-Path $env:LOCALAPPDATA 'keyring-tools'; $zip = Join-Path $env:TEMP "maven-$ver.zip"
  New-Item -ItemType Directory -Force $dest | Out-Null
  Invoke-WebRequest $base -OutFile $zip -UseBasicParsing
  $want = ((Invoke-WebRequest "$base.sha512" -UseBasicParsing).Content -split '\s+')[0].ToLower()
  if ((Get-FileHash $zip -Algorithm SHA512).Hash.ToLower() -ne $want) { Remove-Item $zip; throw 'Maven download failed its SHA-512 check' }
  Expand-Archive $zip -DestinationPath $dest -Force; Remove-Item $zip
  $mvn = Join-Path $dest "apache-maven-$ver\bin\mvn.cmd"
  [Environment]::SetEnvironmentVariable('MVN', $mvn, 'User'); $env:MVN = $mvn
}
function Find-Mvn { if ($env:MVN) { $env:MVN } elseif (Get-Command mvn.cmd -ErrorAction SilentlyContinue) { 'mvn.cmd' } else { throw 'Maven not found: install it (winget install Apache.Maven) or set MVN' } }

function Protect-Profile {
  # Owner-only, inherited by new files. The agent verifies this again before writing secrets and fails closed.
  New-Item -ItemType Directory -Force $profileDir | Out-Null
  & icacls.exe $profileDir /inheritance:r /grant:r "$($env:USERNAME):(OI)(CI)F" | Out-Null
  if ($LASTEXITCODE -ne 0) { throw "could not restrict $profileDir to your account" }
}

function Public-Setting($name, $pattern) {
  $m = Select-String -Path 'web\supabase.public.js' -Pattern $pattern | Select-Object -First 1
  if ($m) { $m.Matches[0].Groups[1].Value }
}

$winApps = 'code,notepad,notepad++,devenv,idea64,pycharm64,windowsterminal,powershell,cmd,winword,excel,powerpnt,outlook,teams,ms-teams,slack,zoom,chrome,msedge,firefox,explorer,spotify,steam'
$winDomains = 'github.com,gitlab.com,stackoverflow.com,developer.mozilla.org,supabase.com,google.com,youtube.com,facebook.com,instagram.com,reddit.com'

function Starter-Policy {
  # Same idea as the Linux starter: a local file, never uploaded; Windows names are executable names without .exe.
  $pol = Join-Path $profileDir 'policy.json'
  if (-not (Test-Path $pol)) {
    $apps = [ordered]@{}
    foreach ($a in 'code','notepad','devenv','idea64','pycharm64','windowsterminal','powershell','cmd','winword','excel','powerpnt') { $apps[$a] = 'productive' }
    foreach ($a in 'outlook','teams','ms-teams','slack','zoom','chrome','msedge','firefox','explorer') { $apps[$a] = 'neutral' }
    foreach ($a in 'spotify','steam') { $apps[$a] = 'unproductive' }
    $doms = [ordered]@{ 'github.com'='productive'; 'gitlab.com'='productive'; 'stackoverflow.com'='productive'; 'developer.mozilla.org'='productive'; 'supabase.com'='productive'; 'google.com'='neutral'; 'youtube.com'='unproductive'; 'facebook.com'='unproductive'; 'instagram.com'='unproductive'; 'reddit.com'='unproductive' }
    $obj = [ordered]@{ policyVersion='starter-1'; source='synthetic-local'; workspace='*'; defaults=[ordered]@{ apps=$apps; domains=$doms } }
    $obj | ConvertTo-Json -Depth 5 | Set-Content -Path $pol -Encoding ascii
    Write-Host "created a starter rating policy: $pol (edit it; anything not listed stays uncategorized)"
  }
  $text = Get-Content $config
  if (-not ($text -match '^activity\.approved-apps=')) { Add-Content $config "activity.approved-apps=$winApps" }
  if (-not ($text -match '^activity\.approved-domains=')) { Add-Content $config "activity.approved-domains=$winDomains" }
  if (-not ($text -match '^screenshot\.interval-sec=')) { Add-Content $config 'screenshot.interval-sec=60' }
  if (-not ($text -match '^activity\.browsers=')) { Add-Content $config 'activity.browsers=chrome,msedge,firefox' }
}

switch ($Action) {
  'install' {
    Need-X64
    Write-Host '== build tools (each is installed only if missing; Windows may show one administrator prompt for the JDK)'
    if (-not (Find-Jdk)) { Winget-Install 'EclipseAdoptium.Temurin.21.JDK' 'JDK 21 (Temurin)'; if (-not (Find-Jdk)) { throw 'JDK installed but jpackage was not found: open a new terminal and run make install-win again' } }
    else { Write-Host 'ok  JDK 21 with jpackage' }
    if (-not ($env:MVN -or (Get-Command mvn.cmd -ErrorAction SilentlyContinue))) {
      try { Winget-Install 'Apache.Maven' 'Maven' } catch { Write-Host "winget could not provide Maven ($($_.Exception.Message)); using the Apache archive" }
      if (-not (Get-Command mvn.cmd -ErrorAction SilentlyContinue)) { Install-MavenZip }
    } else { Write-Host 'ok  Maven' }
    if (-not ((Get-Command firefox -ErrorAction SilentlyContinue) -or (Test-Path "$env:ProgramFiles\Mozilla Firefox\firefox.exe") -or (Test-Path "${env:ProgramFiles(x86)}\Mozilla Firefox\firefox.exe"))) { Winget-Install 'Mozilla.Firefox' 'Firefox' } else { Write-Host 'ok  Firefox' }
    Write-Host 'Done. Next: make setup-win'
  }
  'build' { Need-X64; & (Find-Mvn) -q compile; if ($LASTEXITCODE) { exit $LASTEXITCODE } }
  'test'  { & (Find-Mvn) -B test; exit $LASTEXITCODE }
  'setup' {
    Need-X64
    Write-Host '== 1/4 tools'
    if (-not (Find-Jdk)) { throw 'JDK 21 with jpackage not found: run "make install-win" first' }
    $null = Find-Mvn
    Write-Host '== 2/4 build (unsigned test package)'
    $env:MVN = Find-Mvn
    & java scripts\Package.java; if ($LASTEXITCODE) { throw 'package build failed' }
    $exe = Keyring-Exe
    Write-Host '== 3/4 the keyring command (your user PATH only) and the settings file'
    $dir = Split-Path $exe
    $path = [Environment]::GetEnvironmentVariable('Path', 'User')
    if (($path -split ';') -notcontains $dir) {
      [Environment]::SetEnvironmentVariable('Path', ($path.TrimEnd(';') + ';' + $dir), 'User')
      Write-Host "added $dir to your PATH (open a new terminal)"
    }
    if (-not (Test-Path (Join-Path $dir 'keyring-ui.exe'))) { throw "keyring-ui.exe was not built next to keyring.exe in $dir" }
    Protect-Profile
    if (Test-Path $config) { Write-Host "config exists, left unchanged: $config" } else {
      $url = Public-Setting 'url' '^export const SUPABASE_URL = "(https:[^"]*)";'
      $key = Public-Setting 'key' '^export const SUPABASE_PUBLISHABLE_KEY = "(sb_publishable_[A-Za-z0-9_-]*)";'
      $text = Get-Content config\keyring.sample.properties
      if ($url) { $text = $text -replace '^supabase\.url=.*', "supabase.url=$url" }
      if ($key) { $text = $text -replace '^supabase\.anon\.key=.*', "supabase.anon.key=$key" }
      $text = $text -replace '^auth\.persist-tokens=.*', 'auth.persist-tokens=true'
      Set-Content -Path $config -Value $text -Encoding ascii
      Write-Host "created $config"
    }
    Write-Host '== 4/4 starter rating policy and approved names'
    Starter-Policy
    Write-Host 'Done. Open a NEW terminal, then:  make login you@example.com   ->   keyring-ui   (or: make start, make clock-in WS=<workspace code>)'
    Write-Host 'Optional collectors are OFF and unverified on Windows. To try them: make windows-collectors-on, restart the agent, then: keyring apps|activity|screenshots|domains on (each asks for your consent).'
    Write-Host 'Browser domains: make browser (registers the host), then load the extension once (printed by make browser).'
  }
  'collectors-on'  { [Environment]::SetEnvironmentVariable('KEYRING_EXPERIMENTAL_WINDOWS_COLLECTORS', '1', 'User'); Write-Host 'experimental Windows collectors allowed for your user. Restart the agent (make stop, make start). Each still needs its own consent. Unverified.' }
  'collectors-off' { [Environment]::SetEnvironmentVariable('KEYRING_EXPERIMENTAL_WINDOWS_COLLECTORS', $null, 'User'); Write-Host 'experimental Windows collectors disallowed again. Restart the agent; turn each off with: keyring <name> off' }
  'browser' {
    $exe = Keyring-Exe
    $ext = (Get-Content extension\chromium\DEV_EXTENSION_ID.txt -ErrorAction SilentlyContinue | Select-Object -First 1)
    $found = $false
    $pf = @($env:ProgramFiles, ${env:ProgramFiles(x86)}, $env:LOCALAPPDATA)
    function Has($rel) { foreach ($b in $pf) { if ($b -and (Test-Path (Join-Path $b $rel))) { return $true } } return $false }
    if (Has 'Google\Chrome\Application\chrome.exe') { $found = $true; & $exe browser install --extension-id $ext --browser google-chrome; Write-Host "  Chrome: chrome://extensions -> Developer mode -> Load unpacked -> $root\extension\chromium" }
    if (Has 'Microsoft\Edge\Application\msedge.exe') { $found = $true; & $exe browser install --extension-id $ext --browser edge; Write-Host "  Edge: edge://extensions -> Developer mode -> Load unpacked -> $root\extension\chromium" }
    if (Has 'Mozilla Firefox\firefox.exe') {
      $found = $true
      $ff = Join-Path $root 'dist\firefox-extension'
      Remove-Item -Recurse -Force $ff -ErrorAction SilentlyContinue
      New-Item -ItemType Directory -Force $ff | Out-Null
      foreach ($f in 'background.js','domain.js','psl-data.js') { Copy-Item (Join-Path $root "extension\chromium\$f") $ff }
      Copy-Item (Join-Path $root 'extension\firefox\manifest.json') (Join-Path $ff 'manifest.json')
      & $exe browser install --browser firefox
      Write-Host "  Firefox: about:debugging#/runtime/this-firefox -> Load Temporary Add-on -> $ff\manifest.json (temporary: repeat after each Firefox restart)"
    }
    if (-not $found) { Write-Host 'note: no Chrome, Edge or Firefox found. Install one, then run: make browser' }
    Write-Host 'Then: keyring apps on, keyring domains on (each shows its own consent). Private windows are never reported.'
  }
  'start'  { & (Keyring-Exe) agent start; & (Keyring-Exe) status }
  'stop'   { & (Keyring-Exe) agent stop }
  'status' { & (Keyring-Exe) status }
  'run'    { & (Keyring-Exe) @Rest; exit $LASTEXITCODE }
  default  { throw "unknown action: $Action" }
}
