$ErrorActionPreference = 'SilentlyContinue'

"=== does the other project exist? ==="
Get-ChildItem -LiteralPath 'E:\' -Directory | ForEach-Object { "  " + $_.Name }
$d = Get-ChildItem -LiteralPath 'E:\' -Directory | Where-Object { Test-Path -LiteralPath (Join-Path $_.FullName 'src\main\resources\META-INF\accesstransformer.cfg') }
foreach ($x in $d) {
  $f = Join-Path $x.FullName 'src\main\resources\META-INF\accesstransformer.cfg'
  "  AT cfg: $f  ($((Get-Item -LiteralPath $f).Length) bytes, $((Get-Item -LiteralPath $f).LastWriteTime))"
  Get-Content -LiteralPath $f | Select-Object -First 6 | ForEach-Object { "      " + $_ }
}

"`n=== workspace build/ + .gradle/ mentions of accesstransformer ==="
$roots = @('E:\objdev\build', 'E:\objdev\.gradle', 'E:\objdev\runs')
foreach ($r in $roots) {
  if (-not (Test-Path -LiteralPath $r)) { "  (no $r)"; continue }
  Get-ChildItem -LiteralPath $r -Recurse -File | Where-Object { $_.Extension -in '.txt','.json','.properties','.cfg','.log','.gradle' } |
    Select-String -Pattern 'accesstransformer' -List |
    ForEach-Object { "  " + $_.Path }
}

"`n=== workspace top-level dirs w/ times ==="
Get-ChildItem -LiteralPath 'E:\objdev' -Force | ForEach-Object { "{0:MM-dd HH:mm}  {1}" -f $_.LastWriteTime, $_.Name }

"`n=== build listing ==="
Get-ChildItem -LiteralPath 'E:\objdev\build' -Force | ForEach-Object { "{0:MM-dd HH:mm}  {1}" -f $_.LastWriteTime, $_.Name }
