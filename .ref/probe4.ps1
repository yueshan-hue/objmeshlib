$ErrorActionPreference = 'SilentlyContinue'
$ir = 'E:\gh\caches\neoformruntime\intermediate_results'

foreach ($h in '51d8452028ee3df945c248a48da3267111f21bae','6b077a9b1be31a771b08209fae778fad70fe76eb') {
  "=== recompile_$h.txt components ==="
  $j = Get-Content -LiteralPath (Join-Path $ir "recompile_$h.txt") -Raw | ConvertFrom-Json
  $j.components.PSObject.Properties | ForEach-Object {
    "  {0,-22} {1}   <- {2}" -f $_.Name, $_.Value.value, $_.Value.annotation
  }
}

"`n=== all intermediate_results (sorted by time) ==="
Get-ChildItem -LiteralPath $ir -File | Sort-Object LastWriteTime |
  ForEach-Object { "{0:MM-dd HH:mm} {1,12:N0} KB  {2}" -f $_.LastWriteTime, ($_.Length/1KB), $_.Name }
