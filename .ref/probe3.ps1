$ErrorActionPreference = 'SilentlyContinue'

"=== build/moddev/artifacts ==="
Get-ChildItem -LiteralPath 'E:\objdev\build\moddev\artifacts' -File |
  ForEach-Object { "{0,12:N0} KB  {1:yyyy-MM-dd HH:mm}  {2}" -f ($_.Length/1KB), $_.LastWriteTime, $_.Name }

"`n=== build/moddev tree (dirs, depth 2) ==="
Get-ChildItem -LiteralPath 'E:\objdev\build\moddev' -Directory -Recurse -Depth 1 | ForEach-Object { "  " + $_.FullName.Replace('E:\objdev\','') }

"`n=== caches\neoformruntime (depth 2) ==="
$nr = 'E:\gh\caches\neoformruntime'
Get-ChildItem -LiteralPath $nr -Directory | ForEach-Object {
  "  " + $_.Name
  Get-ChildItem -LiteralPath $_.FullName -Directory | ForEach-Object { "      " + $_.Name + "   " + $_.LastWriteTime.ToString('MM-dd HH:mm') }
}

"`n=== any dir/file named *recompile* ==="
Get-ChildItem -LiteralPath $nr -Recurse -Depth 4 | Where-Object { $_.Name -match 'recompile' } | Select-Object -First 20 |
  ForEach-Object { "{0,10} {1:MM-dd HH:mm} {2}" -f $_.Length, $_.LastWriteTime, $_.FullName.Replace($nr,'') }
