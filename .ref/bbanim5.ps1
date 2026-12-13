$ErrorActionPreference = 'SilentlyContinue'
$targets = @('surgical_bed', 'medical_generator', 'diagnostic_terminal')
foreach ($f in (Get-ChildItem -Path 'E:\Temp\mi-verify\art\blockbench\animated' -Filter *.bbmodel)) {
  if ($targets -notcontains $f.BaseName) { continue }
  $j = Get-Content -Raw -LiteralPath $f.FullName | ConvertFrom-Json
  $g = @{}; foreach ($x in $j.groups) { $g[$x.uuid] = 'group:' + $x.name }
  $e = @{}; foreach ($x in $j.elements) { $e[$x.uuid] = 'element:' + $x.name }
  Write-Output ('=== ' + $f.BaseName + ' groups=' + $j.groups.Count + ' elements=' + $j.elements.Count)
  foreach ($an in $j.animations) {
    Write-Output ('  anim ' + $an.name + ' loop=' + $an.loop + ' length=' + $an.length + ' override=' + $an.override + ' min_time=' + $an.min_time + ' uuid=' + $an.uuid)
    $a = $an.animators
    if ($a -is [System.Array]) {
      foreach ($x in $a) { Write-Output ('    [array] uuid=' + $x.uuid + ' -> ' + $g[$x.uuid] + $e[$x.uuid] + ' keys=' + (($x.keyframes.PSObject.Properties.Name) -join ',')) }
    } else {
      foreach ($p in $a.PSObject.Properties) {
        $u = $p.Name
        $kind = $g[$u]; if (-not $kind) { $kind = $e[$u] }
        $cn = @{}
        if ($p.Value.keyframes) { foreach ($k in $p.Value.keyframes) { $cn[$k.channel] = 1 + $cn[$k.channel] } }
        Write-Output ('    ' + $u + ' -> ' + $kind + ' name=' + $p.Value.name + ' type=' + $p.Value.type + ' chan=' + (($cn.GetEnumerator() | ForEach-Object { "$($_.Key):$($_.Value)" }) -join ',') + ' animKeys=' + (($p.Value.PSObject.Properties.Name) -join ','))
      }
    }
  }
}
