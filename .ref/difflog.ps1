$ErrorActionPreference = 'SilentlyContinue'
$ir = 'E:\gh\caches\neoformruntime\intermediate_results'
$a = Join-Path $ir 'recompile_51d8452028ee3df945c248a48da3267111f21bae.txt'   # 12-12 11:18 SUCCESS
$b = Join-Path $ir 'recompile_6b077a9b1be31a771b08209fae778fad70fe76eb.txt'   # 12-12 12:40 FAILED

"lines A=" + (Get-Content -LiteralPath $a).Count + "  B=" + (Get-Content -LiteralPath $b).Count

$la = Get-Content -LiteralPath $a
$lb = Get-Content -LiteralPath $b

"`n=== first 12 lines of A ==="
$la | Select-Object -First 12
"`n=== first 12 lines of B ==="
$lb | Select-Object -First 12

"`n=== DIFF A -> B ==="
Compare-Object $la $lb | ForEach-Object {
  "{0} {1}" -f $_.SideIndicator, ($_.InputObject.Substring(0, [Math]::Min(220, $_.InputObject.Length)))
}
