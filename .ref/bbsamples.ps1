# Survey the bbmodel sample library: count, size, and pick candidates for the first preview.
param(
  [string] $Root = 'E:\未上色的模型',
  [string] $Out = 'E:\objdev\.ref\tmp\bbsamples.txt'
)

New-Item -ItemType Directory -Force -Path (Split-Path $Out) | Out-Null

$all = @(Get-ChildItem -LiteralPath $Root -Recurse -Filter '*.bbmodel' -File)

$result = @()
$result += 'root: ' + $Root
$result += 'count: ' + $all.Count
$result += 'total MB: ' + [Math]::Round((($all | Measure-Object Length -Sum).Sum / 1MB), 2)
$result += ''
$result += '=== top level dirs ==='
foreach ($d in @(Get-ChildItem -LiteralPath $Root -Directory)) {
  $n = @(Get-ChildItem -LiteralPath $d.FullName -Recurse -Filter '*.bbmodel' -File).Count
  $result += ('{0,4}  {1}' -f $n, $d.Name)
}
$result += ''
$result += '=== 20 smallest files ==='
foreach ($f in @($all | Sort-Object Length | Select-Object -First 20)) {
  $result += ('{0,9}  {1}' -f $f.Length, $f.FullName)
}
$result += ''
$result += '=== names matching 四二式 / 肃阵 ==='
foreach ($f in @($all | Where-Object { $_.Name -match '四二式|肃阵' })) {
  $result += ('{0,9}  {1}' -f $f.Length, $f.FullName)
}

$result | Set-Content -LiteralPath $Out -Encoding UTF8
Write-Output ('count=' + $all.Count)
