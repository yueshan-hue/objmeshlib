# Dump the top-level shape of a .bbmodel so we can splice an animations[] entry in.
param(
  [Parameter(Position = 0, Mandatory = $true)][string] $Path,
  [Parameter(Position = 1)][string] $Clip = ''
)
$raw = [IO.File]::ReadAllText($Path, [Text.Encoding]::UTF8)
$j = $raw | ConvertFrom-Json
"top-level keys: " + (($j.PSObject.Properties.Name) -join ', ')
"animations present: " + [bool]($j.PSObject.Properties.Name -contains 'animations')
if ($j.animations) { "animations count: " + $j.animations.Count }
""
"groups:"
foreach ($g in $j.groups) {
  "  name=$($g.name) uuid=$($g.uuid) origin=$($g.origin -join ',') rot=$($g.rotation -join ',') children=$($g.children.Count)"
}
if ($Clip) {
  ""
  "clip '$Clip' detail:"
  $a = $j.animations | Where-Object { $_.name -eq $Clip }
  $a | ConvertTo-Json -Depth 12
}
