$p = 'E:\未上色的模型\ra3苏联\01_建筑\RA3_Soviet_Reactor_Textured_Final7\RA3_Soviet_Reactor_Textured_Final7.bbmodel'
$j = Get-Content -Raw -LiteralPath $p | ConvertFrom-Json
$withBox = 0; $withUv = 0; $withOffset = 0
foreach ($e in $j.elements) {
  if ($e.PSObject.Properties.Name -contains 'box_uv') { $withBox++ }
  if ($null -ne $e.uv_offset) { $withOffset++ }
  $f = $e.faces
  if ($null -ne $f) {
    foreach ($d in @('north','south','east','west','up','down')) {
      $x = $f.$d
      if ($null -ne $x -and $null -ne $x.uv) { $withUv++; break }
    }
  }
}
Write-Output ("elements=" + $j.elements.Count + " elemHasBoxUvField=" + $withBox + " hasUvOffset=" + $withOffset + " hasFaceUv=" + $withUv)
Write-Output '--- first 2 cubes raw ---'
$k = 0
foreach ($e in $j.elements) {
  $k++
  if ($k -gt 2) { break }
  $s = $e | ConvertTo-Json -Depth 6 -Compress
  if ($s.Length -gt 900) { $s = $s.Substring(0, 900) }
  Write-Output $s
}
