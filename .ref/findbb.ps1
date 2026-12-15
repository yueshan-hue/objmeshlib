# Look for a local Blockbench install and its MCP plugin folder.
$cands = @(
  (Join-Path $env:LOCALAPPDATA 'Programs\Blockbench'),
  'C:\Program Files\Blockbench',
  'C:\Program Files (x86)\Blockbench',
  'D:\Blockbench',
  'E:\Blockbench'
)
foreach ($c in $cands) {
  if (Test-Path $c) { Write-Output ('APP ' + $c) }
}
$plugins = Join-Path $env:APPDATA 'Blockbench\plugins'
if (Test-Path $plugins) {
  Get-ChildItem $plugins | ForEach-Object { Write-Output ('PLUGIN ' + $_.Name) }
} else {
  Write-Output 'NOPLUGINDIR'
}
Get-Process blockbench -ErrorAction SilentlyContinue | ForEach-Object { Write-Output ('RUNNING ' + $_.Id) }
