$ErrorActionPreference = 'SilentlyContinue'

"=== build/tmp/neoformruntime ==="
Get-ChildItem -LiteralPath 'E:\objdev\build\tmp\neoformruntime' -Directory |
  ForEach-Object { "{0:MM-dd HH:mm}  {1}" -f $_.LastWriteTime, $_.Name }

foreach ($d in (Get-ChildItem -LiteralPath 'E:\objdev\build\tmp\neoformruntime' -Directory)) {
  "`n--- $($d.Name) ---"
  Get-ChildItem -LiteralPath $d.FullName -File | ForEach-Object { "    {0,10} {1}" -f $_.Length, $_.Name }
  $co = Join-Path $d.FullName 'console_output.txt'
  if (Test-Path -LiteralPath $co) {
    "    >> accesstransformer lines:"
    Get-Content -LiteralPath $co | Select-String -Pattern 'accesstransformer' | Select-Object -First 6 |
      ForEach-Object { "       " + $_.Line.Substring(0, [Math]::Min(200, $_.Line.Length)) }
  }
  $pr = Join-Path $d.FullName 'problems.json'
  if (Test-Path -LiteralPath $pr) {
    "    >> problems.json (first 1200 chars):"
    (Get-Content -LiteralPath $pr -Raw).Substring(0, 1200)
  }
}

"`n=== stray AT files anywhere under project (incl. ignored dirs) ==="
Get-ChildItem -LiteralPath 'E:\objdev' -Recurse -File -Filter 'accesstransformer*' | ForEach-Object { "  " + $_.FullName }
