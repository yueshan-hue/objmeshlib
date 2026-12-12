$ErrorActionPreference = 'SilentlyContinue'
$root = (Get-Location).Path
$twin = Get-ChildItem -LiteralPath 'E:\' -Directory | Where-Object { $_.Name -like '1.21.1obj*' -and $_.FullName -ne $root } | Select-Object -First 1
if (-not $twin) { Write-Output 'NO_TWIN'; exit }
$mc = Join-Path $twin.FullName '.ref\mc'
Write-Output "MC=$mc"
Get-ChildItem -LiteralPath $mc -Force | Select-Object Mode, Name | Out-String -Width 160

# 找几个关键源码文件
$names = @('LevelRenderer.java', 'Minecraft.java', 'RenderBuffers.java', 'LevelRenderBuffers.java', 'Camera.java', 'Commands.java', 'CommandsSource.java')
$found = Get-ChildItem -LiteralPath $mc -Recurse -File | Where-Object { $names -contains $_.Name }
Write-Output '--- found ---'
$found | Select-Object FullName, Length | Out-String -Width 240

$dst = Join-Path $root '.ref\mc'
New-Item -ItemType Directory -Path $dst -Force | Out-Null
foreach ($f in $found) {
  Copy-Item -LiteralPath $f.FullName -Destination (Join-Path $dst $f.Name) -Force
  Write-Output "COPIED=$($f.Name)"
}
