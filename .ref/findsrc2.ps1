$jars = Get-ChildItem -Recurse -LiteralPath 'E:\gh2\caches\neoformruntime' -Filter '*.jar' | Where-Object { $_.Name -match 'sources' }
foreach ($j in $jars) { $j.FullName + '  ' + $j.Length }
if (-not $jars) { 'no sources jars' }
$dir = 'E:\gh2\caches\neoformruntime\intermediate_results'
Get-ChildItem -LiteralPath $dir | Select-Object -ExpandProperty FullName
