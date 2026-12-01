# Copies the test build's prayer recordings off the phone (USB) and renders each as a video.
# Usage: .\tools\pull_sessions.ps1
$adb = "$env:LOCALAPPDATA\Android\Sdk\platform-tools\adb.exe"
$root = Split-Path $PSScriptRoot -Parent
$dest = Join-Path $root "recordings\video"
New-Item -ItemType Directory -Force $dest | Out-Null

$tarFile = Join-Path $env:TEMP "rakah_video.tar"
# exec-out keeps the bytes intact (PowerShell's > would corrupt them)
Start-Process -FilePath $adb -ArgumentList "exec-out", "run-as", "com.rakah.counter", "tar", "-cf", "-", "-C", "files", "video" `
    -RedirectStandardOutput $tarFile -NoNewWindow -Wait
tar -xf $tarFile -C (Split-Path $dest -Parent)
Remove-Item $tarFile

Get-ChildItem $dest -Directory | ForEach-Object {
    $mp4 = Join-Path $_.FullName ($_.Name + ".mp4")
    if (-not (Test-Path $mp4) -and (Test-Path (Join-Path $_.FullName "frames.bin"))) {
        python -I (Join-Path $PSScriptRoot "render_session.py") $_.FullName
    }
}
Get-ChildItem $dest -Recurse -Filter *.mp4 | Select-Object FullName, @{n = "MB"; e = { [math]::Round($_.Length / 1MB, 1) } }
