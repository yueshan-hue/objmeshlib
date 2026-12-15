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

foreach ($a in $bbDoc.animations) {
  $bones = @($a.animators.PSObject.Properties.Name)
  Write-Output ('bb anim "' + $a.name + '" loop=' + $a.loop + ' len=' + $a.length + ' animators=' + ($bones -join ','))
}

$idle = $null
foreach ($a in $bbDoc.animations) { if ($a.name -match 'idle|Idle') { $idle = $a; break } }
if ($null -eq $idle) { $idle = $bbDoc.animations[0] }
Write-Output '--- BB animator raw (left_arm / right_arm) ---'
foreach ($n in @('left_arm', 'right_arm', 'body')) {
  if ($idle.animators.PSObject.Properties.Name -contains $n) {
    $j = ($idle.animators.$n | ConvertTo-Json -Compress -Depth 10)
    if ($j.Length -gt 900) { $j = $j.Substring(0, 900) + ' ...' }
    Write-Output ('bb   ' + $n + ' : ' + $j)
  }
}

$bed = $anDoc.animations.'animation.allied_engineer.idle'
Write-Output '--- Bedrock/Gecko anim raw ---'
Write-Output ('geo anim keys: ' + (($bed.PSObject.Properties.Name) -join ' '))
Write-Output ('geo anim bones: ' + (($bed.bones.PSObject.Properties.Name) -join ' '))
foreach ($n in @('left_arm', 'right_arm', 'body')) {
  if ($bed.bones.PSObject.Properties.Name -contains $n) {
    $j = ($bed.bones.$n | ConvertTo-Json -Compress -Depth 10)
    if ($j.Length -gt 900) { $j = $j.Substring(0, 900) + ' ...' }
    Write-Output ('geo  ' + $n + ' : ' + $j)
  }
}
