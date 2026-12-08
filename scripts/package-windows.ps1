# Windows 11 x64 packaging. NEVER RUN ON WINDOWS YET (check F2/R2 pending): treat as unverified.
# Test build (unsigned):   powershell -File scripts\package-windows.ps1
# Release build (signed):  powershell -File scripts\package-windows.ps1 -Release
# Signing material is read from the environment of the build machine, never from this repository:
#   KEYRING_WIN_CERT_THUMBPRINT  thumbprint of a code-signing certificate in the current user's store
# Output: dist\keyring-agent-<version>-windows-x86_64\ (app-image zip) and dist\KeyRing-<version>.msi (per user).
# Needs: JDK 21 with jpackage, Maven, WiX Toolset 3.x on PATH (verify it matches the JDK in use).
param([switch]$Release)
$ErrorActionPreference = 'Stop'
if ($env:PROCESSOR_ARCHITECTURE -ne 'AMD64') { throw "Windows x64 is the only declared target (found $env:PROCESSOR_ARCHITECTURE)." }
Set-Location (Join-Path $PSScriptRoot '..')
java scripts\Package.java
$image = Get-ChildItem dist -Directory | Where-Object { $_.Name -like 'keyring-agent-*-windows-*' } | Sort-Object LastWriteTime | Select-Object -Last 1
if (-not $image) { throw 'app image not produced' }
$version = ($image.Name -replace '^keyring-agent-(.+)-windows-.*$', '$1') -replace '-.*$', '' -replace '^0\.', '1.'
# Per-user MSI: installs under %LOCALAPPDATA%, no elevation, no service.
jpackage --type msi --app-image (Join-Path $image.FullName 'keyring') --name KeyRing --app-version $version `
  --win-per-user-install --win-menu --win-shortcut-prompt --dest dist
if ($Release) {
  if (-not $env:KEYRING_WIN_CERT_THUMBPRINT) { throw 'release build needs KEYRING_WIN_CERT_THUMBPRINT (certificate in the user store)' }
  Get-ChildItem dist -Filter *.msi | ForEach-Object {
    signtool sign /sha1 $env:KEYRING_WIN_CERT_THUMBPRINT /fd SHA256 /tr http://timestamp.digicert.com /td SHA256 $_.FullName
    signtool verify /pa /v $_.FullName
  }
} else {
  Write-Host 'UNSIGNED TEST BUILD: SmartScreen and endpoint protection may block it; not a release artifact.'
}
Get-ChildItem dist -Filter *.msi | Get-FileHash -Algorithm SHA256
