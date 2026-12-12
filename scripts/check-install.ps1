# Runs install.ps1 into an empty folder and checks that what it put there runs and is the version asked for. CI runs
# this on Windows, with PowerShell 7 and with Windows PowerShell 5.1. PUA_ANDROID_VERSION picks a release, as it does
# for install.ps1.
$ErrorActionPreference = 'Stop'

$dir = Join-Path ([IO.Path]::GetTempPath()) ("pua-check-" + [Guid]::NewGuid().ToString('N'))
$env:PUA_ANDROID_INSTALL_DIR = Join-Path $dir 'new folder\bin'
$exe = Join-Path $env:PUA_ANDROID_INSTALL_DIR 'pua-android.exe'
$asked = $env:PUA_ANDROID_VERSION
$userPath = [Environment]::GetEnvironmentVariable('Path', 'User')
try {
    # The documented command hands the script to iex as text, so this does too.
    $script = Get-Content -Raw (Join-Path $PSScriptRoot 'install.ps1')
    Invoke-Expression $script
    $got = & $exe --version
    $want = if ($asked) { $asked } else { 'v' }
    if (-not "$got".Contains($want)) { throw "installed '$got', expected $want" }
    if (-not (Get-Command pua-android -ErrorAction SilentlyContinue)) { throw 'this shell does not find pua-android on its PATH' }
    if (-not [Environment]::GetEnvironmentVariable('Path', 'User').Contains($env:PUA_ANDROID_INSTALL_DIR)) { throw 'the folder is not on the PATH of new terminals' }

    # A second run replaces the first, and adds the folder to the PATH only once.
    Invoke-Expression $script
    $left = @(Get-ChildItem $env:PUA_ANDROID_INSTALL_DIR)
    if ($left.Count -ne 1) { throw "left in the folder: $($left.Name -join ', ')" }
    $times = @([Environment]::GetEnvironmentVariable('Path', 'User') -split ';' | Where-Object { $_ -eq $env:PUA_ANDROID_INSTALL_DIR }).Count
    if ($times -ne 1) { throw "the folder is on the PATH $times times" }

    # A release that does not exist is an error and leaves the installed one alone.
    $env:PUA_ANDROID_VERSION = 'v0.0.0-none'
    $failed = $false
    try { Invoke-Expression $script } catch { $failed = $true }
    if (-not $failed) { throw 'installing a release that does not exist did not fail' }
    if ("$(& $exe --version)" -ne "$got") { throw 'a failed install changed the installed one' }
    Write-Host "ok: $got"
} finally {
    $env:PUA_ANDROID_VERSION = $asked
    [Environment]::SetEnvironmentVariable('Path', $userPath, 'User')
    Remove-Item -Path $dir -Recurse -Force -ErrorAction SilentlyContinue
}
