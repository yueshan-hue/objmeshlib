# Drop the empty partial assets dir under the private gradle home and junction it to the real cache.
$real = Join-Path $env:USERPROFILE '.gradle\caches\neoformruntime\assets'
$mine = 'E:\gh2\caches\neoformruntime\assets'

if (Test-Path -LiteralPath $mine) {
  $item = Get-Item -LiteralPath $mine -Force
  if ($item.LinkType) {
    Write-Output ('already linked: ' + ($item.Target -join ','))
    exit 0
  }
  Write-Output ('removing partial dir, tree=' + @(Get-ChildItem -LiteralPath $mine -Recurse -Force).Count)
  Remove-Item -LiteralPath $mine -Recurse -Force
}

New-Item -ItemType Junction -Path $mine -Target $real | Out-Null
Write-Output ('linked: ' + $mine + ' -> ' + $real)
Write-Output ('indexes: ' + @(Get-ChildItem -LiteralPath (Join-Path $mine 'indexes')).Count)
Write-Output ('object dirs: ' + @(Get-ChildItem -LiteralPath (Join-Path $mine 'objects')).Count)
