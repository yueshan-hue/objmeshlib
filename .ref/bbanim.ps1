param([Parameter(Mandatory=$true)][string] $Path)
$ErrorActionPreference = 'Stop'
$raw = Get-Content -LiteralPath $Path -Raw -Encoding UTF8
$j = $raw | ConvertFrom-Json
Write-Output ("model_format=" + $j.meta.model_format + " fv=" + $j.meta.format_version)
$groups = @($j.groups)
$elements = @($j.elements)
Write-Output ("groups=" + $groups.Count + " elements=" + $elements.Count)
foreach ($g in $groups) {
    $t = @($g.rotation_order, $g.euler_order) -join '/'
    Write-Output ("  group name=" + $g.name + " uuid=" + $g.uuid + " origin=[" + ($g.origin -join ',') + "] rot=[" + ($g.rotation -join ',') + "] tr=[" + ($g.translate -join ',') + "] scale=[" + ($g.scale -join ',') + "] order=" + $t + " mode=" + $g.mode)
}
foreach ($e in $elements) {
    Write-Output ("  element type=" + $e.type + " name=" + $e.name + " uuid=" + $e.uuid + " origin=[" + ($e.origin -join ',') + "] rot=[" + ($e.rotation -join ',') + "] tr=[" + ($e.translate -join ',') + "]")
}
$anims = @($j.animations)
Write-Output ("animations=" + $anims.Count)
foreach ($a in $anims) {
    Write-Output ("  anim name=" + $a.name + " uuid=" + $a.uuid + " loop=" + $a.loop + " length=" + $a.length + " speed=" + $a.speed + " time_update=" + $a.anim_time_update)
    $animators = $a.animators
    if ($null -eq $animators) { continue }
    if ($animators -is [System.Array]) {
        Write-Output ("    animators is ARRAY count=" + $animators.Count)
        foreach ($t in $animators) {
            Write-Output ("      target uuid=" + $t.uuid + " name=" + $t.name + " type=" + $t.type)
            foreach ($kf in @($t.keyframes)) {
                Write-Output ("        kf ch=" + $kf.channel + " t=" + $kf.time + " interp=" + $kf.interpolation + " uniform=" + $kf.uniform + " points=" + (@($kf.data_points).Count))
            }
        }
    } else {
        foreach ($p in $animators.PSObject.Properties) {
            $t = $p.Value
            Write-Output ("      target key=" + $p.Name + " name=" + $t.name + " type=" + $t.type)
            foreach ($kf in @($t.keyframes)) {
                $dp = @($kf.data_points)
                $vals = ($dp | ForEach-Object { "x=" + $_.x + ",y=" + $_.y + ",z=" + $_.z }) -join ' | '
                Write-Output ("        kf ch=" + $kf.channel + " t=" + $kf.time + " interp=" + $kf.interpolation + " uniform=" + $kf.uniform + " " + $vals)
            }
        }
    }
}
