# Pull the exception blocks out of the runClient log (both the console log and debug.log).
param(
  [string] $Log = 'E:\objdev\runs\logs\latest.log',
  [string] $Out = 'E:\objdev\.ref\tmp\crash.txt'
)

$lines = @(Get-Content -LiteralPath $Log -Encoding UTF8)
$blocks = @()
for ($i = 0; $i -lt $lines.Count; $i++) {
  $l = $lines[$i]
  if ($l -match 'ERROR|Exception|Caused by|at net\.objmeshlib|Unrecognized|Couldn.t place|ModelPreview') {
    $blocks += ('{0}: {1}' -f ($i + 1), $l)
  }
}

Set-Content -LiteralPath $Out -Value $blocks -Encoding UTF8
Write-Output ('lines=' + $lines.Count + ' flagged=' + $blocks.Count)
