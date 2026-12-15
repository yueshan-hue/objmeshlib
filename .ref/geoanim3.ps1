$ErrorActionPreference = 'Stop'

function LoadJson([string]$p) {
  $raw = [System.IO.File]::ReadAllText($p, [System.Text.Encoding]::UTF8)
  return ($raw | ConvertFrom-Json)
}

$lines = [System.IO.File]::ReadAllLines((Join-Path $PSScriptRoot 'geopair.paths.txt'), [System.Text.Encoding]::UTF8)
$bbPath = $lines[0].Trim()
$geoPath = $lines[1].Trim()
$animPath = (Split-Path $geoPath -Parent) + '\allied_engineer.animation.json'

$bbDoc = LoadJson $bbPath
$anDoc = LoadJson $animPath

$uuidName = @{}
foreach ($g in $bbDoc.groups) { $uuidName[[string]$g.uuid] = [string]$g.name }
foreach ($e in $bbDoc.elements) { if ($e.uuid) { $uuidName[[string]$e.uuid] = [string]$e.name } }

$idle = $null
foreach ($a in $bbDoc.animations) { if ($a.name -match 'idle') { $idle = $a; break } }
if ($null -eq $idle) { $idle = $bbDoc.animations[0] }
Write-Output ('bb anim name=' + $idle.name + ' length=' + $idle.length + ' loop=' + $idle.loop)

$bed = $anDoc.animations.'animation.allied_engineer.idle'
Write-Output ('geo anim animation_length=' + $bed.animation_length + ' loop=' + $bed.loop)

foreach ($an in $idle.animators.PSObject.Properties) {
  $uuid = $an.Name
  $nm = $uuidName[$uuid]
  if (-not $nm) { $nm = '?' + $uuid }
  Write-Output ('--- bb animator ' + $nm + '  keys=' + (($an.Value.PSObject.Properties.Name) -join ','))
  $j = ($an.Value | ConvertTo-Json -Compress -Depth 10)
  if ($j.Length -gt 700) { $j = $j.Substring(0, 700) + ' ...' }
  Write-Output ('    ' + $j)
  if ($bed.bones.PSObject.Properties.Name -contains $nm) {
    $k = ($bed.bones.$nm | ConvertTo-Json -Compress -Depth 10)
    if ($k.Length -gt 700) { $k = $k.Substring(0, 700) + ' ...' }
    Write-Output ('    geo same-name: ' + $k)
  } else {
    Write-Output '    geo same-name: (absent)'
  }
}
