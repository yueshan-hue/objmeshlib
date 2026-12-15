$ErrorActionPreference = 'Stop'

function LoadJson([string]$p) {
  $raw = [System.IO.File]::ReadAllText($p, [System.Text.Encoding]::UTF8)
  return ($raw | ConvertFrom-Json)
}

function F3($v) {
  $s = ''
  for ($k = 0; $k -lt 3; $k++) {
    if ($k -gt 0) { $s += ',' }
    $s += ('{0:0.###}' -f [double]$v[$k])
  }
  return '(' + $s + ')'
}

$listFile = Join-Path $PSScriptRoot 'geopair.paths.txt'
$paths = New-Object System.Collections.Generic.List[string]
foreach ($ln in (Get-Content -LiteralPath $listFile -Encoding UTF8)) {
  if ($ln.Trim().Length -gt 0) { $paths.Add($ln) | Out-Null }
}

for ($i = 0; $i -lt $paths.Count; $i += 2) {
  $bbPath = $paths[$i].Trim()
  $geoPath = $paths[$i + 1].Trim()
  Write-Output '=============================================='
  Write-Output ('pair : ' + [System.IO.Path]::GetFileNameWithoutExtension($bbPath) + '  ' + [System.IO.Path]::GetFileName($bbPath) + '/' + [System.IO.Path]::GetFileName($geoPath))
  if (-not (Test-Path -LiteralPath $bbPath) -or -not (Test-Path -LiteralPath $geoPath)) { Write-Output 'MISSING, skipped'; continue }

  $bbDoc = LoadJson $bbPath
  $geoDoc = LoadJson $geoPath

  $bbList = New-Object System.Collections.Generic.List[object]
  foreach ($e in $bbDoc.elements) {
    if ($null -eq $e.from -or $null -eq $e.to) { continue }
    $bbList.Add(@([double]$e.from[0], [double]$e.from[1], [double]$e.from[2], [double]$e.to[0], [double]$e.to[1], [double]$e.to[2])) | Out-Null
  }

  $geoList = New-Object System.Collections.Generic.List[object]
  foreach ($gd in $geoDoc.'minecraft:geometry') {
    foreach ($bone in $gd.bones) {
      if ($null -eq $bone.cubes) { continue }
      foreach ($cc in $bone.cubes) {
        $geoList.Add(@([double]$cc.origin[0], [double]$cc.origin[1], [double]$cc.origin[2], [double]$cc.size[0], [double]$cc.size[1], [double]$cc.size[2])) | Out-Null
      }
    }
  }

  Write-Output ('bb.cubes=' + $bbList.Count + '  geo.cubes=' + $geoList.Count)
  if ($bbList.Count -eq 0 -or $geoList.Count -eq 0) { continue }

  $mn = @(1e9, 1e9, 1e9); $mx = @(-1e9, -1e9, -1e9)
  foreach ($e in $bbList) {
    for ($k = 0; $k -lt 3; $k++) {
      if ($e[$k] -lt $mn[$k]) { $mn[$k] = $e[$k] }
      if ($e[$k + 3] -gt $mx[$k]) { $mx[$k] = $e[$k + 3] }
    }
  }
  Write-Output ('bb  bounds min=' + (F3 $mn) + ' max=' + (F3 $mx))

  $gn = @(1e9, 1e9, 1e9); $gx = @(-1e9, -1e9, -1e9)
  foreach ($e in $geoList) {
    for ($k = 0; $k -lt 3; $k++) {
      if ($e[$k] -lt $gn[$k]) { $gn[$k] = $e[$k] }
      if (($e[$k] + $e[$k + 3]) -gt $gx[$k]) { $gx[$k] = $e[$k] + $e[$k + 3] }
    }
  }
  Write-Output ('geo bounds min=' + (F3 $gn) + ' max=' + (F3 $gx))

  $asis = 0; $mirX = 0; $mirZ = 0; $mirXZ = 0; $none = 0
  foreach ($e in $geoList) {
    $ox = $e[0]; $oy = $e[1]; $oz = $e[2]
    $xe = $ox + $e[3]; $ye = $oy + $e[4]; $ze = $oz + $e[5]
    $h0 = $false; $h1 = $false; $h2 = $false; $h3 = $false
    foreach ($b in $bbList) {
      $dy = ([math]::Abs($b[1] - $oy) -lt 1e-3) -and ([math]::Abs($b[4] - $ye) -lt 1e-3)
      $dz = ([math]::Abs($b[2] - $oz) -lt 1e-3) -and ([math]::Abs($b[5] - $ze) -lt 1e-3)
      $dx = ([math]::Abs($b[0] - $ox) -lt 1e-3) -and ([math]::Abs($b[3] - $xe) -lt 1e-3)
      $dxm = ([math]::Abs($b[0] + $xe) -lt 1e-3) -and ([math]::Abs($b[3] + $ox) -lt 1e-3)
      $dzm = ([math]::Abs($b[2] + $ze) -lt 1e-3) -and ([math]::Abs($b[5] + $oz) -lt 1e-3)
      if ($dx -and $dy -and $dz) { $h0 = $true }
      if ($dxm -and $dy -and $dz) { $h1 = $true }
      if ($dx -and $dy -and $dzm) { $h2 = $true }
      if ($dxm -and $dy -and $dzm) { $h3 = $true }
    }
    if ($h0) { $asis++ }
    if ($h1) { $mirX++ }
    if ($h2) { $mirZ++ }
    if ($h3) { $mirXZ++ }
    if (-not ($h0 -or $h1 -or $h2 -or $h3)) { $none++ }
  }
  $n = $geoList.Count
  Write-Output ('as-is      : ' + $asis + '/' + $n)
  Write-Output ('mirror-X   : ' + $mirX + '/' + $n)
  Write-Output ('mirror-Z   : ' + $mirZ + '/' + $n)
  Write-Output ('mirror-XZ  : ' + $mirXZ + '/' + $n)
  Write-Output ('unmatched  : ' + $none + '/' + $n)

  $g0 = $geoList[0]; $b0 = $bbList[0]
  Write-Output ('geo[0] origin=' + (F3 @($g0[0], $g0[1], $g0[2])) + ' size=' + (F3 @($g0[3], $g0[4], $g0[5])))
  Write-Output ('bb[0]  from  =' + (F3 @($b0[0], $b0[1], $b0[2])) + ' to  =' + (F3 @($b0[3], $b0[4], $b0[5])))
}
