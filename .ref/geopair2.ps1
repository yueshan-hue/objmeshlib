$ErrorActionPreference = 'Stop'

function LoadJson([string]$p) {
  $raw = [System.IO.File]::ReadAllText($p, [System.Text.Encoding]::UTF8)
  return ($raw | ConvertFrom-Json)
}

$listFile = Join-Path $PSScriptRoot 'geopair.paths.txt'
$paths = New-Object System.Collections.Generic.List[string]
foreach ($ln in (Get-Content -LiteralPath $listFile -Encoding UTF8)) {
  if ($ln.Trim().Length -gt 0) { $paths.Add($ln) | Out-Null }
}

$seen = New-Object System.Collections.Generic.HashSet[string]
for ($i = 0; $i -lt $paths.Count; $i += 2) {
  $bbPath = $paths[$i].Trim()
  $geoPath = $paths[$i + 1].Trim()
  if ($seen.Contains($bbPath)) { continue }
  $seen.Add($bbPath) | Out-Null
  if (-not (Test-Path -LiteralPath $bbPath)) { continue }

  Write-Output '=============================================='
  Write-Output ('file : ' + [System.IO.Path]::GetFileNameWithoutExtension($bbPath))

  $bbDoc = LoadJson $bbPath
  Write-Output ('bb  top keys: ' + (($bbDoc.PSObject.Properties.Name) -join ' '))
  Write-Output ('bb  meta.format = ' + $bbDoc.meta.format)
  Write-Output ('bb  meta.created = ' + $bbDoc.meta.created)
  Write-Output ('bb  settings    = ' + (($bbDoc.settings | ConvertTo-Json -Compress -Depth 4)))

  foreach ($prop in $bbDoc.PSObject.Properties) {
    if ($prop.Name -match '(?i)gecko|bedrock|filepath|model_type|project') {
      Write-Output ('bb  extra ' + $prop.Name + ' = ' + ($prop.Value | ConvertTo-Json -Compress -Depth 4))
    }
  }

  $geoDoc = LoadJson $geoPath
  Write-Output ('geo format_version = ' + $geoDoc.format_version)
  foreach ($gd in $geoDoc.'minecraft:geometry') {
    Write-Output ('geo description = ' + ($gd.description | ConvertTo-Json -Compress -Depth 4))
    $nc = 0
    foreach ($bone in $gd.bones) { if ($bone.cubes) { $nc += @($bone.cubes).Count } }
    Write-Output ('geo bones=' + @($gd.bones).Count + ' cubes=' + $nc)
    foreach ($p2 in $gd.PSObject.Properties) {
      if ($p2.Name -match '(?i)gecko|java|modded') { Write-Output ('geo extra ' + $p2.Name + ' = ' + ($p2.Value | ConvertTo-Json -Compress -Depth 4)) }
    }
  }

  $g0 = $geoDoc.'minecraft:geometry'[0].bones[0]
  Write-Output ('geo bone[0] name=' + $g0.name + ' pivot=' + ($g0.pivot | ConvertTo-Json -Compress) + ' rotation=' + ($g0.rotation | ConvertTo-Json -Compress) + ' parent=' + $g0.parent)
  $b0 = $bbDoc.elements[0]
  Write-Output ('bb  elem[0] name=' + $b0.name + ' origin=' + ($b0.origin | ConvertTo-Json -Compress) + ' rotation=' + ($b0.rotation | ConvertTo-Json -Compress))

  # match bone pivots against bb group origins if groups exist
  if ($bbDoc.groups) {
    foreach ($grp in $bbDoc.groups) {
      Write-Output ('bb  group ' + $grp.name + ' origin=' + ($grp.origin | ConvertTo-Json -Compress) + ' rotation=' + ($grp.rotation | ConvertTo-Json -Compress))
    }
  }
  foreach ($bone in $geoDoc.'minecraft:geometry'[0].bones) {
    Write-Output ('geo bone ' + $bone.name + ' pivot=' + ($bone.pivot | ConvertTo-Json -Compress) + ' rot=' + ($bone.rotation | ConvertTo-Json -Compress) + ' parent=' + $bone.parent)
  }
}
