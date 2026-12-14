param(
  [string] $Dir = 'E:\objdev\examples\aaa\run\saves',
  [string] $Suffix = '.stale1'
)
# 把示例工程的旧存档改名让路（不删除），使下一次 runClient 用全新世界，
# 免得早期探针版本留下的方块混进验收截图。
Get-ChildItem $Dir | Select-Object Name, LastWriteTime | Format-Table -AutoSize
foreach ($d in Get-ChildItem $Dir -Directory) {
  if ($d.Name.EndsWith($Suffix)) { continue }
  $target = Join-Path $Dir ($d.Name + $Suffix)
  if (Test-Path -LiteralPath $target) {
    "target exists, skipped -> $target"
    continue
  }
  Rename-Item -LiteralPath $d.FullName -NewName ($d.Name + $Suffix)
  "renamed -> $($d.Name + $Suffix)"
}
Get-ChildItem $Dir | Select-Object Name | Format-Table -AutoSize
