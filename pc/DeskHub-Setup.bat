@echo off
title DeskHub Setup
echo Downloading the DeskHub installer...
powershell -NoProfile -ExecutionPolicy Bypass -Command "$ErrorActionPreference='Stop'; [Net.ServicePointManager]::SecurityProtocol='Tls12'; $p=Join-Path $env:TEMP 'deskhub-install.ps1'; (New-Object Net.WebClient).DownloadFile('https://github.com/ninjaivan2012-gif/deskhub/releases/latest/download/install.ps1',$p); & $p"
echo.
pause
