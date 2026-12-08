# Installs pua-android on Windows by downloading the release binary for this machine.
#
#   irm https://raw.githubusercontent.com/jbaehova/pua-android/main/scripts/install.ps1 | iex
#
# Environment:
#   PUA_ANDROID_VERSION      release tag to install, for example v0.1.0 (default: the latest release)
#   PUA_ANDROID_INSTALL_DIR  where to put the binary (default: %LOCALAPPDATA%\Programs\pua-android)
#
# Works on Windows PowerShell 5.1 and PowerShell 7. On macOS and Linux use install.sh instead.

# Everything runs inside a function, so a download that stops halfway cannot run half a script, and so that
# errors do not close the PowerShell window the way "exit" would under "iex".
function Install-PuaAndroid {
    $ErrorActionPreference = 'Stop'
    $ProgressPreference = 'SilentlyContinue'
    $repo = 'jbaehova/pua-android'

    # Windows PowerShell 5.1 can default to TLS 1.0, which GitHub refuses.
    try {
        [Net.ServicePointManager]::SecurityProtocol = [Net.ServicePointManager]::SecurityProtocol -bor [Net.SecurityProtocolType]::Tls12
    } catch { }

    if ($PSVersionTable.PSVersion.Major -ge 6 -and -not $IsWindows) {
        throw "This script is for Windows. On macOS and Linux run: curl -fsSL https://raw.githubusercontent.com/$repo/main/scripts/install.sh | sh"
    }

    # A 32-bit PowerShell on 64-bit Windows reports the real CPU in PROCESSOR_ARCHITEW6432.
    $cpu = $env:PROCESSOR_ARCHITEW6432
    if (-not $cpu) { $cpu = $env:PROCESSOR_ARCHITECTURE }
    switch ($cpu) {
        'AMD64' { $arch = 'amd64' }
        'ARM64' { $arch = 'arm64' }
        default { throw "Unsupported CPU: $cpu. pua-android has builds for 64-bit Intel, AMD and ARM." }
    }

    $asset = "pua-android-windows-$arch.exe"
    $version = $env:PUA_ANDROID_VERSION
    if ($version) {
        $base = "https://github.com/$repo/releases/download/$version"
        $label = $version
    } else {
        $base = "https://github.com/$repo/releases/latest/download"
        $label = 'latest release'
    }

    $tmp = Join-Path ([IO.Path]::GetTempPath()) ("pua-android-" + [Guid]::NewGuid().ToString('N'))
    New-Item -ItemType Directory -Path $tmp -Force | Out-Null
    try {
        Write-Host "Downloading $asset ($label)"
        $exe = Join-Path $tmp $asset
        $sums = Join-Path $tmp 'checksums.txt'
        try {
            Invoke-WebRequest -UseBasicParsing -Uri "$base/$asset" -OutFile $exe
        } catch {
            throw "Could not download $base/$asset. Check that a release exists: https://github.com/$repo/releases"
        }
        Invoke-WebRequest -UseBasicParsing -Uri "$base/checksums.txt" -OutFile $sums

        $want = $null
        foreach ($line in Get-Content -Path $sums) {
            $parts = $line.Trim() -split '\s+', 2
            if ($parts.Count -eq 2 -and $parts[1].TrimStart('*') -eq $asset) { $want = $parts[0].ToLower() }
        }
        if (-not $want) { throw "checksums.txt has no entry for $asset" }
        $got = (Get-FileHash -Path $exe -Algorithm SHA256).Hash.ToLower()
        if ($want -ne $got) {
            # Without a pinned version the two files come from "latest" one after the other, and a release
            # published in between leaves them from different versions.
            $hint = if ($version) { '' } else { ' A new release may have come out during the download: run the installer again.' }
            throw "Checksum mismatch for $asset (expected $want, got $got).$hint"
        }

        $dir = $env:PUA_ANDROID_INSTALL_DIR
        if (-not $dir) { $dir = Join-Path $env:LOCALAPPDATA 'Programs\pua-android' }
        New-Item -ItemType Directory -Path $dir -Force | Out-Null
        $target = Join-Path $dir 'pua-android.exe'
        try {
            Copy-Item -Path $exe -Destination $target -Force
        } catch {
            throw "Could not write $target. If pua-android is running (for example as an MCP server in your agent), close it and run this again."
        }
    } finally {
        Remove-Item -Path $tmp -Recurse -Force -ErrorAction SilentlyContinue
    }

    # Add the folder to the user's PATH, for new terminals and for this one.
    $userPath = [Environment]::GetEnvironmentVariable('Path', 'User')
    $entries = @()
    if ($userPath) { $entries = $userPath -split ';' | Where-Object { $_ } }
    $onPath = $false
    foreach ($e in $entries) { if ($e.TrimEnd('\') -ieq $dir.TrimEnd('\')) { $onPath = $true } }
    if (-not $onPath) {
        [Environment]::SetEnvironmentVariable('Path', (($entries + $dir) -join ';'), 'User')
        Write-Host "Added $dir to your PATH. Terminals you open from now on will find pua-android."
    }
    if (-not (($env:Path -split ';') | Where-Object { $_.TrimEnd('\') -ieq $dir.TrimEnd('\') })) {
        $env:Path = "$env:Path;$dir"
    }

    $installed = 'pua-android'
    try { $installed = (& $target --version) } catch { }
    Write-Host "Installed $installed to $target"

    if (-not (Get-Command adb -ErrorAction SilentlyContinue)) {
        Write-Host ''
        Write-Host 'adb was not found. pua-android needs it to reach the phone:'
        Write-Host '  winget install Google.PlatformTools'
        Write-Host 'Samsung phones also need the Samsung USB driver: https://developer.samsung.com/android-usb-driver'
    }

    Write-Host ''
    Write-Host 'Next: plug in the phone with USB debugging on, then run'
    Write-Host '  pua-android doctor'
}

Install-PuaAndroid
