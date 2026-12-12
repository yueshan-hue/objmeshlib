# Read the last runClient log and report what objmeshlib actually did. ASCII-only literals.
param(
  [string] $Log = 'E:\objdev\runs\logs\latest.log',
  [string] $Out = 'E:\objdev\.ref\tmp\runlog.txt'
)

New-Item -ItemType Directory -Force -Path (Split-Path $Out) | Out-Null

$lines = @(Get-Content -LiteralPath $Log -Encoding UTF8)
$hits = @()
$head = @()
for ($i = 0; $i -lt $lines.Count; $i++) {
  $l = $lines[$i]
  if ($l -match 'objmeshlib|objpreview|ObjMesh|ReloadListener|RegisterCommands') {
    $hits += ('{0}: {1}' -f ($i + 1), $l)
  }
  if ($l -match 'Backend library|LWJGL|Mod list|Loading.*mods|Found mod|mod file') {
    $head += ('{0}: {1}' -f ($i + 1), $l)
  }
}

$result = @()
$result += '=== log lines: ' + $lines.Count + ' ==='
$result += '=== objmeshlib hits (' + $hits.Count + ') ==='
$result += $hits
$result += '=== loading-ish (' + $head.Count + ') ==='
$result += ($head | Select-Object -First 20)
$result += '=== tail 30 ==='
$result += $lines | Select-Object -Last 30

$result | Set-Content -LiteralPath $Out -Encoding UTF8
Write-Output ('hits=' + $hits.Count + ' total=' + $lines.Count)
