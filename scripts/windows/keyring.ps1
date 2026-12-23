# Windows helper behind mk/windows.mk. EXPERIMENTAL: written on Linux, never run on Windows. No elevation; per-user only.
param([Parameter(Mandatory, Position = 0)][string]$Action, [Parameter(ValueFromRemainingArguments)][string[]]$Rest)
$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'common.ps1')
# Tools installed by winget are not on PATH in a terminal that was already open: ADD what the registry has to THIS process's PATH (never replace it).
function Refresh-Path { Update-ProcessPath }
Refresh-Path
Update-CollectorSwitch   # make targets honour the user-level switch at once, even from a terminal opened before it was set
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
  # Nothing is persisted: Find-Mvn looks in this folder on later runs.
}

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

$winApps = 'code,notepad,devenv,idea64,pycharm64,windowsterminal,powershell,cmd,winword,excel,powerpnt,outlook,teams,ms-teams,slack,zoom,chrome,msedge,firefox,explorer,spotify,steam'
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
  if (-not ($text -match '^screenshot\.interval-sec=')) { Add-Content $config 'screenshot.interval-sec=1800' }
  if (-not ($text -match '^activity\.browsers=')) { Add-Content $config 'activity.browsers=chrome,msedge,firefox' }
  if (-not ($text -match '^logs\.approved-apps=')) { Add-Content $config "logs.approved-apps=$winApps" }
  if (-not ($text -match '^logs\.sources=')) { Add-Content $config 'logs.sources=user' }
}

switch ($Action) {
  'install' {
    Assert-X64
    Write-Host '== build tools (each is installed only if missing; Windows may show one administrator prompt for the JDK)'
    if (-not (Find-Jdk)) {
      Winget-Install 'EclipseAdoptium.Temurin.21.JDK' 'JDK 21 (Temurin)'
      if (-not (Find-Jdk)) { throw 'JDK installed but no usable JDK 21 with jpackage was found: open a new terminal and run make install-win again' }
    } else { Write-Host 'ok  JDK 21 with jpackage' }
    $haveMvn = $false
    try { $null = Find-Mvn; $haveMvn = $true } catch { $haveMvn = $false }
    if (-not $haveMvn) {
      try { Winget-Install 'Apache.Maven' 'Maven' } catch { Write-Host "winget could not provide Maven ($($_.Exception.Message)); using the Apache archive" }
      try { $null = Find-Mvn } catch { Install-MavenZip; $null = Find-Mvn }
    } else { Write-Host 'ok  Maven' }
    if (-not ((Get-Command firefox -ErrorAction SilentlyContinue) -or (Test-Path "$env:ProgramFiles\Mozilla Firefox\firefox.exe") -or (Test-Path "${env:ProgramFiles(x86)}\Mozilla Firefox\firefox.exe"))) { Winget-Install 'Mozilla.Firefox' 'Firefox' } else { Write-Host 'ok  Firefox' }
    Write-Host 'Nothing in your user environment was changed. Done. Next: make setup-win'
  }
  'build' { Assert-X64; $jdk = Find-Jdk; if ($jdk) { Use-Jdk $jdk }; & (Find-Mvn) -q compile; if ($LASTEXITCODE) { exit $LASTEXITCODE } }
  'test'  { $jdk = Find-Jdk; if ($jdk) { Use-Jdk $jdk }; & (Find-Mvn) -B test; exit $LASTEXITCODE }
  'setup' {
    Assert-X64
    Write-Host '== 1/5 tools (nothing is installed or changed here)'
    $jdk = Find-Jdk
    if (-not $jdk) { throw 'JDK 21 with jpackage not found (or its "java -version" failed): run "make install-win" first' }
    Use-Jdk $jdk
    $env:MVN = Find-Mvn
    Write-Host '== 2/5 nothing from this package may be running'
    $distRoot = Join-Path $root 'dist'
    $running = @(Get-PackageProcesses $distRoot)
    if ($running.Count -gt 0) {
      $ids = ($running | ForEach-Object { $_.ProcessId }) -join ', '
      throw "a KeyRing agent or window from $distRoot is running (process $ids). Run `"make stop`" (and close keyring-ui), then run make setup-win again. Nothing was changed."
    }
    Write-Host '== 3/5 build (unsigned test package); the previous package is kept until the new one is validated'
    Invoke-SafeReplace $distRoot {
      & java scripts\Package.java
      if ($LASTEXITCODE -ne 0) { throw "package build failed (java scripts\Package.java exited with $LASTEXITCODE)" }
    } {
      $img = Find-Image
      if (-not $img) { throw 'the build produced no package folder' }
      $dir = Join-Path $img.FullName 'keyring'
      foreach ($f in 'keyring.exe', 'keyring-ui.exe') { if (-not (Test-Path (Join-Path $dir $f))) { throw "$f was not built in $dir" } }
      $help = & (Join-Path $dir 'keyring.exe') help
      if ($LASTEXITCODE -ne 0) { throw "the new keyring.exe failed its help check (exit $LASTEXITCODE)" }
    }
    $exe = Keyring-Exe
    $dir = Split-Path $exe
    Write-Host '== 4/5 the keyring command (your user PATH only) and the settings file'
    $before = Get-UserPathRaw
    $after = Update-OwnedPathEntries $before $distRoot $dir
    if ($after -ne $before) {
      Set-UserPathRaw $after
      Write-Host "your user PATH now has exactly one KeyRing entry: $dir (open a new terminal)"
    } else { Write-Host "your user PATH already has the KeyRing entry: $dir" }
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
    Write-Host '== 5/5 starter rating policy and approved names'
    Starter-Policy
    # The settings just written must load: a name the loader rejects would make every keyring command fail with a config error.
    $check = & $exe help 2>&1 | Out-String
    if ($LASTEXITCODE -ne 0) { throw "the settings written to $config are not accepted (keyring help exited with $LASTEXITCODE): $check" }
    $uiExe = Join-Path $dir 'keyring-ui.exe'
    Write-Host 'Done.'
    Write-Host 'Next:  make login you@example.com   ->   make ui   (or: make start, make clock-in WS=<workspace code>)'
    Write-Host "The window is:  $uiExe"
    if (Get-Command keyring-ui -ErrorAction SilentlyContinue) {
      Write-Host 'This terminal already finds the commands: keyring, keyring-ui.'
    } else {
      Write-Host 'This terminal does NOT see the new PATH entry yet, so "keyring" and "keyring-ui" will say "not recognized" here.'
      Write-Host 'Close EVERY terminal window (Windows Terminal and VS Code terminals too) and open a new PowerShell, or sign out and in.'
      Write-Host 'Until then: make ui, or run the full path above.'
    }
    Write-Host 'Optional collectors are OFF and unverified on Windows. To try them: make windows-collectors-on, restart the agent, then: keyring apps|activity|screenshots|domains on (each asks for your consent).'
    Write-Host 'Browser domains: make browser (registers the host), then load the extension once (printed by make browser).'
  }
  'collectors-on'  { [Environment]::SetEnvironmentVariable('KEYRING_EXPERIMENTAL_WINDOWS_COLLECTORS', '1', 'User'); Write-Host 'experimental Windows collectors allowed for your user. make targets use it at once: run make stop, make start, then make consents. A keyring command typed directly in a terminal that was already open needs a NEW terminal. Each collector still needs its own consent. Unverified.' }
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
      foreach ($f in 'background.js','domain.js','psl-data.js','status.js','popup.html','popup.css','popup.js') { Copy-Item (Join-Path $root "extension\chromium\$f") $ff }
      Copy-Item (Join-Path $root 'extension\chromium\icons') (Join-Path $ff 'icons') -Recurse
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
  'help' {
    Write-Host 'KeyRing agent (Windows, experimental, unverified)'
    Write-Host '  make install-win  install JDK 21, Maven, Firefox if missing (changes nothing in your user environment)'
    Write-Host '  make setup-win    build the package, add the keyring command for your user, create the settings file (same as make setup)'
    Write-Host '  make start | stop | status'
    Write-Host '  make ui           open the window (works even before your terminal sees the new PATH)'
    Write-Host '  make login you@example.com'
    Write-Host '  make clock-in WS=workspace-code | break MSG="reason" | resume | clock-out'
    Write-Host '  make upload | recover | test'
    Write-Host '  make browser      register the browser host (Chrome, Edge, Firefox) and print the one step each browser needs'
    Write-Host '  make windows-collectors-on | windows-collectors-off   allow or disallow the UNVERIFIED Windows collectors (off by default)'
    Write-Host '  make consents     review and accept apps, domains, screenshots one by one'
  }
  'ui' {
    $img = Find-Image
    $ui = if ($img) { Join-Path $img.FullName 'keyring\keyring-ui.exe' }
    if (-not $ui -or -not (Test-Path $ui)) { throw 'the window is not built yet: run "make setup-win"' }
    Start-Process -FilePath $ui
    Write-Host "started $ui"
  }
  'login'    { $e = $env:EMAIL; if ($e) { & (Keyring-Exe) login $e } else { & (Keyring-Exe) login }; exit $LASTEXITCODE }
  'clock-in' { if (-not $env:WS) { Write-Host 'usage: make clock-in WS=<workspace code>'; exit 2 }; & (Keyring-Exe) clock-in --workspace $env:WS; exit $LASTEXITCODE }
  'break'    { if (-not $env:MSG) { Write-Host 'usage: make break MSG="reason"'; exit 2 }; & (Keyring-Exe) break -m $env:MSG; exit $LASTEXITCODE }
  'run'    { & (Keyring-Exe) @Rest; exit $LASTEXITCODE }
  default  { throw "unknown action: $Action" }
}
