$ErrorActionPreference = 'SilentlyContinue'
$found = @()
Get-ChildItem -LiteralPath 'D:\HMCL-3.5.8' -Recurse -Depth 6 -Filter 'javac.exe' -File | ForEach-Object {
  $found += (Split-Path -Parent (Split-Path -Parent $_.FullName))
}
foreach ($h in ($found | Sort-Object -Unique)) {
  $bytes = (Get-ChildItem -LiteralPath $h -Recurse -File | Measure-Object -Property Length -Sum).Sum
  "{0,12:N0} KB  {1}" -f ($bytes / 1KB), $h
}
"`nE: free space (GB):"
(Get-PSDrive E).Free / 1GB
