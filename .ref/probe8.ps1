$ErrorActionPreference = 'SilentlyContinue'
$a = 'E:\objdev\build\tmp\neoformruntime\20261212-111722_transformSources\ats\accesstransformer.cfg'
$b = 'E:\objdev\build\tmp\neoformruntime\20261212-125613_transformSources\ats\accesstransformer.cfg'

foreach ($f in $a, $b) {
  $i = Get-Item -LiteralPath $f
  "=== $f ==="
  "  size={0}  lines={1}  mtime={2:MM-dd HH:mm}" -f $i.Length, (Get-Content -LiteralPath $f).Count, $i.LastWriteTime
}

$la = Get-Content -LiteralPath $a
$lb = Get-Content -LiteralPath $b
"`n=== lines in B that are NOT in A (first 30) ==="
Compare-Object $la $lb | Where-Object { $_.SideIndicator -eq '=>' } | Select-Object -First 30 | ForEach-Object { "  " + $_.InputObject }
"`n=== lines in A that are NOT in B (first 30) ==="
Compare-Object $la $lb | Where-Object { $_.SideIndicator -eq '<=' } | Select-Object -First 30 | ForEach-Object { "  " + $_.InputObject }
"`n=== total diff count: " + (Compare-Object $la $lb).Count

"`n=== console args of the 11:17 run ==="
Get-Content -LiteralPath 'E:\objdev\build\tmp\neoformruntime\20261212-111722_transformSources\console_output.txt' | Select-Object -First 30
