$ErrorActionPreference = 'SilentlyContinue'
$dirs = @('E:\Temp\mi-verify\art\blockbench\animated', 'E:\surgery-instruments-1.21.1\bbmodel')
foreach ($d in $dirs) {
  if (-not (Test-Path $d)) { continue }
  foreach ($f in (Get-ChildItem -Path $d -Include *.bbmodel -Recurse)) {
    $j = Get-Content -Raw -LiteralPath $f.FullName | ConvertFrom-Json
    if ($null -eq $j.animations) { continue }
    foreach ($an in $j.animations) {
      $animators = $an.animators
      if ($null -eq $animators) { continue }
      $shape = if ($animators -is [System.Array]) { 'array' } else { 'object' }
      $maxT = 0; $kfTotal = 0; $chan = @{}; $interp = @{}; $extra = @{}
      if ($shape -eq 'array') {
        foreach ($a in $animators) {
          foreach ($cn in @('position','rotation','scale')) {
            $arr = $a.keyframes.$cn
            if ($null -eq $arr) { continue }
            $chan[$cn] = 1 + $chan[$cn]
            foreach ($k in $arr) {
              $kfTotal++; if ($k.time -gt $maxT) { $maxT = $k.time }
              $iv = $k.interpolation; if (-not $iv) { $iv = 'none' }
              $interp[$iv] = 1 + $interp[$iv]
              foreach ($p in $k.PSObject.Properties.Name) { $extra[$p] = 1 + $extra[$p] }
            }
          }
        }
      } else {
        foreach ($p in $animators.PSObject.Properties) {
          $a = $p.Value
          $arr = $a.keyframes
          if ($null -eq $arr) { continue }
          foreach ($k in $arr) {
            $kfTotal++; if ($k.time -gt $maxT) { $maxT = $k.time }
            $c = $k.channel; if (-not $c) { $c = '?' }
            $chan[$c] = 1 + $chan[$c]
            $iv = $k.interpolation; if (-not $iv) { $iv = 'none' }
            $interp[$iv] = 1 + $interp[$iv]
            foreach ($q in $k.PSObject.Properties.Name) { $extra[$q] = 1 + $extra[$q] }
          }
        }
      }
      $fmt = ($f.BaseName + ' | ' + $an.name + ' shape=' + $shape + ' len=' + $an.length + ' maxT=' + $maxT + ' kf=' + $kfTotal)
      $ch = ($chan.GetEnumerator() | Sort-Object Name | ForEach-Object { "$($_.Key):$($_.Value)" }) -join ' '
      $it = ($interp.GetEnumerator() | Sort-Object Name | ForEach-Object { "$($_.Key):$($_.Value)" }) -join ' '
      $ex = ($extra.GetEnumerator() | Sort-Object Name | ForEach-Object { "$($_.Key):$($_.Value)" }) -join ' '
      Write-Output $fmt
      Write-Output ('    chan=' + $ch + ' | interp=' + $it)
      Write-Output ('    kfKeys=' + $ex)
    }
  }
}
