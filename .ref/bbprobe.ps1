param([string]$File)
$ErrorActionPreference = 'Continue'
$j = Get-Content -LiteralPath $File -Raw -Encoding UTF8 | ConvertFrom-Json
"FILE: $File"
"top keys: " + (($j.PSObject.Properties.Name) -join ', ')
"meta.format_version=$($j.meta.format_version) meta.model_format=$($j.meta.model_format) meta.box_uv=$($j.meta.box_uv)"
"resolution=$($j.resolution.width)x$($j.resolution.height) name=$($j.name) geometry_name=$($j.geometry_name) mod_id=$($j.mod_id)"
$ge = 0; if ($j.elements) { $ge = @($j.elements).Count }
$gg = 0; if ($j.groups) { $gg = @($j.groups).Count }
"elements=$ge groups=$gg"
if ($j.animations) {
  $al = @($j.animations)
  "animations=$($al.Count)"
  $n = 0
  foreach ($a in $al) {
    if ($n -ge 3) { break }
    $akCount = 0
    if ($a.animators) {
      foreach ($an in $a.animators.PSObject.Properties) {
        if ($an.Value.keyframes) { $akCount += @($an.Value.keyframes).Count }
      }
    }
    "  [$n] name='$($a.name)' loop='$($a.loop)' length='$($a.length)' animators=$(if($a.animators){@($a.animators.PSObject.Properties).Count}else{0}) keyframes=$akCount"
    $n++
  }
} else { "animations=0" }
if ($j.textures) {
  $i = 0
  foreach ($t in $j.textures) {
    if ($i -ge 4) { break }
    $src = ''
    if ($t.source) { $src = ("$($t.source)").Substring(0, 22) }
    "  tex[$i] name='$($t.name)' ns='$($t.namespace)' folder='$($t.folder)' path='$($t.path)' ${src}x$($t.width) internal=$($t.internal) saved=$($t.saved) srcHead='$src'"
    $i++
  }
} else { "textures=0" }
if ($j.groups) {
  $i = 0
  foreach ($g in $j.groups) {
    if ($i -ge 4) { break }
    "  grp[$i] name='$($g.name)' origin=[$($g.origin -join ',')] rot=[$($g.rotation -join ',')] vis=$($g.visibility)"
    $i++
  }
}
if ($j.elements) {
  $i = 0
  foreach ($e in $j.elements) {
    if ($i -ge 2) { break }
    "  el[$i] name='$($e.name)' type=$($e.type) from=[$($e.from -join ',')] to=[$($e.to -join ',')] origin=[$($e.origin -join ',')]"
    if ($e.faces) {
      foreach ($fk in $e.faces.PSObject.Properties) {
        "      $($fk.Name) uv=[$($fk.Value.uv -join ',')] tex=$($fk.Value.texture)"
      }
    }
    $i++
  }
}
