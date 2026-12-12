# Junction the private gradle home's neoformruntime/assets back to the real cache,
# so runClient stops trying to re-download ~600 MB of Minecraft assets (network is blocked here).
# Uses $env:USERPROFILE so no non-ASCII literal ever appears in this file.
$real = Join-Path $env:USERPROFILE '.gradle\caches\neoformruntime\assets'
$mine = 'E:\gh2\caches\neoformruntime\assets'

Write-Output ('real exists: ' + (Test-Path -LiteralPath $real))
if (Test-Path -LiteralPath $real) {
  $objects = Join-Path $real 'objects'
  $indexes = Join-Path $real 'indexes'
  Write-Output ('  objects: ' + (Test-Path -LiteralPath $objects) + ' count=' + @(Get-ChildItem -LiteralPath $objects -ErrorAction SilentlyContinue).Count)
  foreach ($f in @(Get-ChildItem -LiteralPath $indexes -ErrorAction SilentlyContinue)) {
    Write-Output ('  index: ' + $f.Name + ' ' + $f.Length)
  }
}

if (Test-Path -LiteralPath $mine) {
  $item = Get-Item -LiteralPath $mine -Force
  if ($item.LinkType) {
    Write-Output ('mine is already a link: ' + $item.LinkType + ' -> ' + ($item.Target -join ','))
    exit 0
  }
  $kids = @(Get-ChildItem -LiteralPath $mine -Recurse -File)
  $moved = 'E:\gh2\caches\neoformruntime\_assets_partial'
  if (Test-Path -LiteralPath $moved) { Remove-Item -LiteralPath $moved -Recurse -Force }
  Write-Output ('mine is a real dir with ' + $kids.Count + ' files -> renamed to ' + $moved)
  Rename-Item -LiteralPath $mine -NewName '_assets_partial'
}

New-Item -ItemType Junction -Path $mine -Target $real | Out-Null
Write-Output ('linked: ' + $mine + ' -> ' + $real)
