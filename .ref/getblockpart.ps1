$ErrorActionPreference = 'Continue'
$root = (Get-Location).Path
$twin = Get-ChildItem -LiteralPath 'E:\' -Directory | Where-Object { $_.Name -like '1.21.1obj*' -and $_.FullName -ne $root } | Select-Object -First 1
$mc = Join-Path $twin.FullName '.ref\mc'
$dst = Join-Path $root '.ref\mc'
$names = @('BlockPart.java', 'Direction.java', 'MeshDefines.java')
$found = Get-ChildItem -LiteralPath $mc -Recurse -File | Where-Object { $names -contains $_.Name }
foreach ($f in $found) {
  Copy-Item -LiteralPath $f.FullName -Destination (Join-Path $dst $f.Name) -Force
  Write-Output "COPIED=$($f.Name) $($f.Length)"
}
# Blockbench 安装目录里有没有可读的导出器源码
$bb = Get-ChildItem -LiteralPath 'E:\' -Directory | Where-Object { $_.Name -eq 'blockbench' } | Select-Object -First 1
if ($bb) {
  Write-Output "BB=$($bb.FullName)"
  Get-ChildItem -LiteralPath $bb.FullName -Recurse -Depth 3 -File -Include '*.asar','*.js' -ErrorAction SilentlyContinue | Select-Object -First 25 FullName, Length | Out-String -Width 220
}
