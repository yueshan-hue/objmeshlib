$ErrorActionPreference = 'Stop'
# Give this build a private nfrt intermediate cache. Downloaded inputs are shared via
# junctions so nothing has to be fetched again, but patch -> transformSources ->
# recompile will be regenerated from scratch instead of reusing a stale mixed record.
$src = 'C:\Users\' + $env:USERNAME + '\.gradle'
$dst = 'E:\gh2'

New-Item -ItemType Directory -Path (Join-Path $dst 'caches\neoformruntime') -Force | Out-Null

$links = @(
  @{ l = 'caches\modules-2';              t = 'caches\modules-2' },
  @{ l = 'caches\minecraft';              t = 'caches\minecraft' },
  @{ l = 'wrapper';                       t = 'wrapper' },
  @{ l = 'caches\neoformruntime\artifacts'; t = 'caches\neoformruntime\artifacts' }
)
foreach ($k in $links) {
  $lp = Join-Path $dst $k.l
  $tp = Join-Path $src $k.t
  if (-not (Test-Path -LiteralPath $tp)) { "skip (no source): $tp"; continue }
  if (Test-Path -LiteralPath $lp) { "exists: $lp"; continue }
  New-Item -ItemType Junction -Path $lp -Target $tp -Force | Out-Null
  "junction: $lp -> $tp"
}

"`n=== E:\gh2 layout ==="
Get-ChildItem -LiteralPath $dst -Recurse -Depth 2 | ForEach-Object {
  $k = if ($_.Attributes -band [IO.FileAttributes]::ReparsePoint) { 'JUNCTION' } elseif ($_.PSIsContainer) { 'dir' } else { 'file' }
  "  {0,-9} {1}" -f $k, $_.FullName.Replace($dst, '')
}
