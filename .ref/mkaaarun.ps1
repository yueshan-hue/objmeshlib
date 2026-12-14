$src = 'E:\objdev\examples\objmeshlib-consumer\run\saves\New World'
$dstRoot = 'E:\objdev\examples\aaa\run'
$dst = Join-Path $dstRoot 'saves\AaaTest'
if (-not (Test-Path -LiteralPath $src)) { 'no consumer save found'; exit 1 }
$size = (Get-ChildItem -Recurse -File -LiteralPath $src | Measure-Object Length -Sum).Sum / 1MB
'save size MB: ' + [Math]::Round($size, 1)
New-Item -ItemType Directory -Force -Path (Join-Path $dstRoot 'saves') | Out-Null
if (Test-Path -LiteralPath $dst) { Remove-Item -Recurse -Force -LiteralPath $dst }
robocopy $src $dst /E /NFL /NDL /NJH /NJS | Out-Null
'copied to ' + $dst
$opt = 'E:\objdev\examples\objmeshlib-consumer\run\options.txt'
if (Test-Path -LiteralPath $opt) {
    Copy-Item -LiteralPath $opt -Destination (Join-Path $dstRoot 'options.txt') -Force
    'options copied'
}
Get-ChildItem -LiteralPath $dst | Select-Object -ExpandProperty Name
