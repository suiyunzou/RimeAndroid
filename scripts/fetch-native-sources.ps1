#requires -Version 5.1
<#
.SYNOPSIS
  Fetch the pinned native sources for app/src/main/jni from docs/native-source-lock.json.
.DESCRIPTION
  Restores the exact commits that produced app/prebuilt/<abi>/librime_jni.so.
  Each component is downloaded as a codeload tag/commit archive and extracted into
  the directory the CMake build expects. Boost stays out of the tree: app/src/main/jni/cmake/Boost.cmake
  downloads it with a pinned SHA-256 on first configure.
.PARAMETER Component
  One or more component paths from the lock file. Defaults to every component.
.PARAMETER Force
  Re-extract a component that already exists. The directory is removed first.
#>
[CmdletBinding()]
param(
  [string[]] $Component = @(),
  [switch] $Force
)

$ErrorActionPreference = 'Stop'
Set-StrictMode -Version Latest

$repoRoot = Split-Path -Parent $PSScriptRoot
$lockPath = Join-Path $repoRoot 'docs/native-source-lock.json'
if (-not (Test-Path -LiteralPath $lockPath)) { throw "Missing lock file: $lockPath" }
$lock = Get-Content -LiteralPath $lockPath -Raw | ConvertFrom-Json

# Mirrors codegen/../docs/native-source-lock.json so a stale lock cannot silently build the wrong tree.
Write-Host "Lock: $($lock.upstream) @ $($lock.commit)"
foreach ($item in $lock.submodules) {
  $dest = Join-Path $repoRoot $item.path
  $selected = $Component.Count -eq 0 -or ($Component -contains $item.path)
  if (-not $selected) { continue }
  if ((Test-Path -LiteralPath $dest) -and -not $Force) {
    Write-Host "skip   $($item.path) (already present)"
    continue
  }
  $sha = $null
  if ($item.PSObject.Properties.Name -contains 'sha') { $sha = $item.sha }
  if ($item.PSObject.Properties.Name -contains 'revisionOf') {
    $source = $lock.submodules | Where-Object { $_.path -eq $item.revisionOf }
    if (-not $source) { throw "revisionOf target missing in lock: $($item.revisionOf)" }
    $sha = $source.sha
  }
  if ($item.PSObject.Properties.Name -notcontains 'url') { Write-Host "skip   $($item.path) (asset fixture, no url)"; continue }
  $url = "$($item.url)/archive/$sha.tar.gz"
  $stamp = Join-Path $env:TEMP ("native-" + [guid]::NewGuid().ToString('n'))
  New-Item -ItemType Directory -Force -Path $stamp | Out-Null
  $archive = Join-Path $stamp 'archive.tar.gz'
  Write-Host "fetch  $($item.path) <- $url"
  try {
    Invoke-WebRequest -Uri $url -OutFile $archive -UseBasicParsing
    tar -xzf $archive -C $stamp
    if ($LASTEXITCODE -ne 0) { throw "tar failed for $($item.path)" }
    $roots = @(Get-ChildItem -LiteralPath $stamp -Directory)
    if ($roots.Count -ne 1) { throw "Expected one top-level directory in $archive, found $($roots.Count)" }
    if (Test-Path -LiteralPath $dest) { Remove-Item -LiteralPath $dest -Recurse -Force }
    New-Item -ItemType Directory -Force -Path (Split-Path -Parent $dest) | Out-Null
    Move-Item -LiteralPath $roots[0].FullName -Destination $dest
    Write-Host "ok     $($item.path) @ $sha"
  } finally {
    Remove-Item -LiteralPath $stamp -Recurse -Force -ErrorAction SilentlyContinue
  }
}

foreach ($item in $lock.submodules) { $p = $null; if ($item.PSObject.Properties.Name -contains 'sha') { $p = $item.sha } else { $p = "(no sha)" }; Write-Host "pinned $($item.path)  $p" }
