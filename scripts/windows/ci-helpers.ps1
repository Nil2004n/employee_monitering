# Helpers for the Windows CI job (dot-sourced by its steps). Not used by the product. ASCII only; Windows PowerShell 5.1 and 7.
# Every check states its expectation explicitly: an exit status AND, where a command is supposed to refuse, the expected reason text.

function Invoke-Capture([scriptblock]$Block) {
  $old = $ErrorActionPreference; $ErrorActionPreference = 'Continue'
  $global:LASTEXITCODE = 0
  try { $out = (& $Block 2>&1 | Out-String) } finally { $ErrorActionPreference = $old }
  $code = $LASTEXITCODE
  $global:LASTEXITCODE = 0   # the status is in the result; it must not leak out as the step's own exit status
  return [pscustomobject]@{ Code = $code; Output = $out }
}

# Expected failures (a build that is made to fail, a consent that must be refused) print real error text. The runner turns any line that
# starts with a workflow command such as ##[error] into a red annotation on a GREEN step, so the captured text is printed with that prefix defused.
function Show-Output([string]$Text) {
  Write-Host ($Text -replace '##\[(error|warning|notice|debug)\]', '# [$1]' -replace '(?m)^::(error|warning|notice)\b', ': :$1')
}

function Assert-That([bool]$Condition, [string]$Message) {
  if (-not $Condition) { throw "ASSERTION FAILED: $Message" }
}

# The command must have exited with $Code (default: any non-zero) and its output must match $Match (and not $NotMatch).
function Assert-Result($Result, [string]$What, [int]$Code = -1, [string]$Match = '', [string]$NotMatch = '') {
  Write-Host "--- $What (exit $($Result.Code))"
  Show-Output $Result.Output
  if ($Code -ge 0) { Assert-That ($Result.Code -eq $Code) "${What}: expected exit $Code, got $($Result.Code)" }
  else { Assert-That ($Result.Code -ne 0) "${What}: expected a non-zero exit, got 0" }
  if ($Match -ne '') { Assert-That ($Result.Output -match $Match) "${What}: output did not match [$Match]" }
  if ($NotMatch -ne '') { Assert-That ($Result.Output -notmatch $NotMatch) "${What}: output unexpectedly matched [$NotMatch]" }
}

function Assert-Success($Result, [string]$What, [string]$Match = '') {
  Write-Host "--- $What (exit $($Result.Code))"
  Show-Output $Result.Output
  Assert-That ($Result.Code -eq 0) "${What}: expected exit 0, got $($Result.Code)"
  if ($Match -ne '') { Assert-That ($Result.Output -match $Match) "${What}: output did not match [$Match]" }
}

function Get-OwnedPathEntries([string]$DistRoot) {
  $owned = '^' + [regex]::Escape($DistRoot.TrimEnd('\')) + '\\keyring-agent-[^\\]+-windows-[^\\]+\\keyring$'
  return @(((Get-Item 'HKCU:\Environment').GetValue('Path', '', 'DoNotExpandEnvironmentNames') -split ';') | Where-Object { $_ -and ($_.TrimEnd('\') -imatch $owned) })
}
