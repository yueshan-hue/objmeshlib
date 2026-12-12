param([string]$Dir)
$ErrorActionPreference = 'Continue'
$files = Get-ChildItem -LiteralPath $Dir -Recurse -Filter *.bbmodel -File
$rows = New-Object System.Collections.Generic.List[object]
foreach ($f in $files) {
  try {
    $j = Get-Content -LiteralPath $f.FullName -Raw -Encoding UTF8 | ConvertFrom-Json
  } catch {
    $rows.Add([pscustomobject]@{ Name=$f.Name; Fmt='PARSE_FAIL'; Ele=0; Cube=0; Mesh=0; Grp=0; Anim=0; Kf=0; Tex=0; HasPath=0; Res=''; KB=[int]($f.Length/1KB) })
    continue
  }
  $ele = 0; $cube = 0; $mesh = 0
  if ($j.elements) {
    $arr = @($j.elements)
    $ele = $arr.Count
    foreach ($e in $arr) { if ($e.type -eq 'mesh') { $mesh++ } else { $cube++ } }
  }
  $grp = 0; if ($j.groups) { $grp = @($j.groups).Count }
  $anim = 0; $kf = 0
  if ($j.animations) {
    $al = @($j.animations)
    $anim = $al.Count
    foreach ($a in $al) {
      if ($a.animators) {
        foreach ($an in $a.animators.PSObject.Properties) { if ($an.Value.keyframes) { $kf += @($an.Value.keyframes).Count } }
      }
    }
  }
  $tex = 0; $hasPath = 0
  if ($j.textures) {
    $tl = @($j.textures)
    $tex = $tl.Count
    foreach ($t in $tl) { if ($t.path) { $hasPath++ } }
  }
  $rows.Add([pscustomobject]@{
    Name = $f.Name; Fmt = $j.meta.model_format; Ele = $ele; Cube = $cube; Mesh = $mesh
    Grp = $grp; Anim = $anim; Kf = $kf; Tex = $tex; HasPath = $hasPath
    Res = "$($j.resolution.width)x$($j.resolution.height)"; KB = [int]($f.Length/1KB)
  })
}
$rows | Sort-Object Name | Format-Table -AutoSize
"---- summary ----"
"files=$($rows.Count)"
"withAnimations=$(($rows | Where-Object { $_.Anim -gt 0 }).Count)"
"withBones=$(($rows | Where-Object { $_.Grp -gt 0 }).Count)"
"withPolyMesh=$(($rows | Where-Object { $_.Mesh -gt 0 }).Count)"
"withTexturePath=$(($rows | Where-Object { $_.HasPath -gt 0 }).Count)"
"embedOnly=$(($rows | Where-Object { $_.Tex -gt 0 -and $_.HasPath -eq 0 }).Count)"
"formats: " + (($rows | Group-Object Fmt | ForEach-Object { "$($_.Name)=$($_.Count)" }) -join ', ')
"resolutions: " + (($rows | Group-Object Res | ForEach-Object { "$($_.Name)=$($_.Count)" }) -join ', ')
