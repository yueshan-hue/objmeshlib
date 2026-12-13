$ErrorActionPreference = 'SilentlyContinue'
$mcps = Join-Path $env:APPDATA 'Qoder\SharedClientCache\projects\e--1.21.1obj预览\mcps'
Write-Host ("mcps_path=" + $mcps)
Write-Host ("blockbench_dir=" + (Test-Path (Join-Path $mcps 'blockbench')))
Write-Host "--- servers in mcps dir ---"
Get-ChildItem $mcps -Directory | ForEach-Object { Write-Host $_.Name }
Write-Host "--- ~/.qoder/mcp.json ---"
$cfg = Join-Path $env:USERPROFILE '.qoder\mcp.json'
Get-Content $cfg -Raw -Encoding UTF8
