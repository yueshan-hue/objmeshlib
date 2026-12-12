$ErrorActionPreference = 'SilentlyContinue'
$ir = 'E:\gh\caches\neoformruntime\intermediate_results'
$good = '44c810b1935e40536beb8e35a66ece17d1693acf'   # 12-12 11:17 -> recompile OK
$bad  = '04784c7f49792df0d85c8cf7f6c701b4e1dfc859'   # 12-06 18:22 -> recompile 2 errors

$pg = Get-Content -LiteralPath (Join-Path $ir "transformSources_$good.txt") -Raw | ConvertFrom-Json
$pb = Get-Content -LiteralPath (Join-Path $ir "transformSources_$bad.txt") -Raw | ConvertFrom-Json

"=== transformSources GOOD components ==="
$pg.components.PSObject.Properties | ForEach-Object { "  {0,-26} {1}   <- {2}" -f $_.Name, $_.Value.value, $_.Value.annotation }
"`n=== transformSources BAD components ==="
$pb.components.PSObject.Properties | ForEach-Object { "  {0,-26} {1}   <- {2}" -f $_.Name, $_.Value.value, $_.Value.annotation }

"`n=== upstream: patch / applyNeoforgePatches ids ==="
foreach ($p in $pg.components.PSObject.Properties) {
  if ($p.Value.annotation -match 'patch|inject') { "  GOOD " + $p.Value.annotation }
}
foreach ($p in $pb.components.PSObject.Properties) {
  if ($p.Value.annotation -match 'patch|inject') { "  BAD  " + $p.Value.annotation }
}
