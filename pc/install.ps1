# DeskHub installer for Windows.
# Downloads everything it needs, installs to %LOCALAPPDATA%\DeskHub (no admin
# rights needed), starts with Windows, and installs the app on your phone.
# Safe to run again: it updates DeskHub to the newest version.

$ErrorActionPreference = 'Stop'
$ProgressPreference = 'SilentlyContinue'
[Net.ServicePointManager]::SecurityProtocol = [Net.SecurityProtocolType]::Tls12

$Repo     = 'ninjaivan2012-gif/deskhub'
$Release  = "https://github.com/$Repo/releases/latest/download"
$Dir      = Join-Path $env:LOCALAPPDATA 'DeskHub'
$PyVer    = '3.12.8'
$Pkg      = 'com.deskhub.app'
$Port     = 8765

function Step($msg) { Write-Host ''; Write-Host "==> $msg" -ForegroundColor Cyan }
function Ok($msg)   { Write-Host "    $msg" -ForegroundColor Green }
function Info($msg) { Write-Host "    $msg" }
function Warn($msg) { Write-Host "    $msg" -ForegroundColor Yellow }

function Get-File($url, $dest) {
    $wc = New-Object Net.WebClient
    $wc.Headers.Add('User-Agent', 'DeskHub-Installer')
    $wc.DownloadFile($url, $dest)
}

Write-Host ''
Write-Host '  ____            _    _   _       _     ' -ForegroundColor Cyan
Write-Host ' |  _ \  ___  ___| | _| | | |_   _| |__  ' -ForegroundColor Cyan
Write-Host ' | | | |/ _ \/ __| |/ / |_| | | | | |_ \ ' -ForegroundColor Cyan
Write-Host ' | |_| |  __/\__ \   <|  _  | |_| | |_) |' -ForegroundColor Cyan
Write-Host ' |____/ \___||___/_|\_\_| |_|\__,_|_.__/ ' -ForegroundColor Cyan
Write-Host ''
Info "Installing to $Dir"

New-Item -ItemType Directory -Force -Path $Dir | Out-Null
$Tmp = Join-Path $env:TEMP ('deskhub-' + [guid]::NewGuid().ToString('N'))
New-Item -ItemType Directory -Force -Path $Tmp | Out-Null

# ---- 1. Stop an older running copy -------------------------------------------
Step 'Stopping any running DeskHub'
Get-CimInstance Win32_Process -Filter "Name='pythonw.exe' OR Name='python.exe'" -ErrorAction SilentlyContinue |
    Where-Object { $_.CommandLine -like '*deck_server.py*' } |
    ForEach-Object { Stop-Process -Id $_.ProcessId -Force -ErrorAction SilentlyContinue }
Ok 'Done'

# ---- 2. Python (private copy, does not touch any Python you already have) -----
$PyDir = Join-Path $Dir 'python'
$PyW   = Join-Path $PyDir 'pythonw.exe'
Step 'Python'
if (Test-Path $PyW) {
    Ok 'Already installed'
} else {
    $arch = if ($env:PROCESSOR_ARCHITECTURE -eq 'ARM64') { 'arm64' } else { 'amd64' }
    $zip = Join-Path $Tmp 'python.zip'
    Info "Downloading Python $PyVer ($arch)..."
    Get-File "https://www.python.org/ftp/python/$PyVer/python-$PyVer-embed-$arch.zip" $zip
    Expand-Archive -Path $zip -DestinationPath $PyDir -Force
    Ok 'Installed'
}

# ---- 3. Android platform-tools (adb: talks to the phone over USB) -------------
$Adb = Join-Path $Dir 'platform-tools\adb.exe'
Step 'Android USB tools (adb)'
if (Test-Path $Adb) {
    Ok 'Already installed'
} else {
    Get-Process adb -ErrorAction SilentlyContinue | Stop-Process -Force -ErrorAction SilentlyContinue
    $zip = Join-Path $Tmp 'platform-tools.zip'
    Info 'Downloading from Google...'
    Get-File 'https://dl.google.com/android/repository/platform-tools-latest-windows.zip' $zip
    Expand-Archive -Path $zip -DestinationPath $Dir -Force
    Ok 'Installed'
}

# ---- 4. DeskHub itself --------------------------------------------------------
Step 'DeskHub files (latest release)'
foreach ($f in 'deck_server.py', 'index.html', 'DeskHub.apk') {
    Info "Downloading $f"
    Get-File "$Release/$f" (Join-Path $Dir $f)
}
Ok 'Downloaded'

# ---- 5. Start with Windows ----------------------------------------------------
Step 'Start DeskHub automatically when you log in'
$Startup = [Environment]::GetFolderPath('Startup')
$Shell = New-Object -ComObject WScript.Shell
$lnk = $Shell.CreateShortcut((Join-Path $Startup 'DeskHub.lnk'))
$lnk.TargetPath = $PyW
$lnk.Arguments = '"' + (Join-Path $Dir 'deck_server.py') + '"'
$lnk.WorkingDirectory = $Dir
$lnk.Description = 'DeskHub server'
$lnk.Save()
# Start-menu entries: re-run installer / uninstall
$Programs = [Environment]::GetFolderPath('Programs')
$lnk2 = $Shell.CreateShortcut((Join-Path $Programs 'DeskHub (start).lnk'))
$lnk2.TargetPath = $PyW
$lnk2.Arguments = $lnk.Arguments
$lnk2.WorkingDirectory = $Dir
$lnk2.Save()
Ok 'Added to Startup and Start menu'

Step 'Starting DeskHub'
Start-Process -FilePath $PyW -ArgumentList $lnk.Arguments -WorkingDirectory $Dir
Start-Sleep -Seconds 2
try {
    Invoke-WebRequest -UseBasicParsing "http://127.0.0.1:$Port/api/state" -TimeoutSec 5 | Out-Null
    Ok "Running on http://localhost:$Port"
} catch {
    Warn 'Server did not answer yet. It will start next time you log in.'
}

# ---- 6. Phone -----------------------------------------------------------------
Step 'Phone setup'
# adb prints normal status messages on stderr; don't treat those as fatal.
$ErrorActionPreference = 'Continue'
Write-Host ''
Write-Host '  On the phone:' -ForegroundColor White
Write-Host '   1. Settings > About phone > tap "Build number" 7 times'
Write-Host '      (on Samsung: About phone > Software information > Build number)'
Write-Host '   2. Settings > System > Developer options > turn ON "USB debugging"'
Write-Host '   3. Plug the phone into this PC with a USB cable (a data cable, not charge-only)'
Write-Host '   4. On the phone, tap "Allow" (tick "Always allow from this computer")'
Write-Host ''
Write-Host '  Waiting for the phone... (press S to skip and do it later)' -ForegroundColor Yellow

& $Adb start-server 2>$null | Out-Null
$serial = $null
$warnedUnauth = $false
$deadline = (Get-Date).AddMinutes(15)
while ((Get-Date) -lt $deadline) {
    $lines = (& $Adb devices 2>$null) -split "`n" | Select-Object -Skip 1 | Where-Object { $_.Trim() }
    foreach ($l in $lines) {
        $parts = $l.Trim() -split '\s+'
        if ($parts[1] -eq 'device') { $serial = $parts[0]; break }
        if ($parts[1] -eq 'unauthorized' -and -not $warnedUnauth) {
            Warn 'Phone found - tap "Allow" on the phone screen.'
            $warnedUnauth = $true
        }
    }
    if ($serial) { break }
    if ([Console]::KeyAvailable) {
        $k = [Console]::ReadKey($true)
        if ($k.Key -eq 'S') { break }
    }
    Start-Sleep -Milliseconds 1500
}

if (-not $serial) {
    Warn 'Skipped phone setup. Run this installer again any time with the phone plugged in.'
} else {
    Ok "Phone connected ($serial)"
    $apk = Join-Path $Dir 'DeskHub.apk'
    Info 'Installing DeskHub app on the phone...'
    $out = (& $Adb -s $serial install -r $apk 2>&1) -join "`n"
    if ($out -notmatch 'Success') {
        # Usually a signature mismatch with an older build: reinstall clean.
        & $Adb -s $serial uninstall $Pkg 2>&1 | Out-Null
        $out = (& $Adb -s $serial install $apk 2>&1) -join "`n"
    }
    if ($out -match 'Success') {
        Ok 'App installed'
        & $Adb -s $serial shell pm grant $Pkg android.permission.RECORD_AUDIO 2>&1 | Out-Null
        & $Adb -s $serial shell pm grant $Pkg android.permission.CAMERA 2>&1 | Out-Null
        # Keep the phone screen on while it's charging (USB / AC / wireless)
        & $Adb -s $serial shell settings put global stay_on_while_plugged_in 7 2>&1 | Out-Null
        & $Adb -s $serial reverse "tcp:$Port" "tcp:$Port" 2>&1 | Out-Null
        & $Adb -s $serial shell am start -n "$Pkg/.MainActivity" 2>&1 | Out-Null
        Ok 'DeskHub is open on the phone'
    } else {
        Warn 'App install failed:'
        Write-Host $out
        Warn 'Some phones need "Install via USB" turned on in Developer options too (Xiaomi, Oppo, Vivo).'
    }
}

Remove-Item -Recurse -Force $Tmp -ErrorAction SilentlyContinue

Write-Host ''
Write-Host '  All set!' -ForegroundColor Green
Write-Host '  - DeskHub starts by itself when you log into Windows.'
Write-Host '  - Plug the phone in and the app opens automatically.'
Write-Host '  - To update, just run DeskHub-Setup again.'
Write-Host ''
