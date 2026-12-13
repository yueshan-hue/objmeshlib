$ErrorActionPreference = 'Stop'
$roots = @('E:\Temp\mi-verify\art', 'E:\surgery-instruments-1.21.1\bbmodel', 'E:\Temp\weapon-pack\art')
$loop = @{}
$chan = @{}
$interp = @{}
$atype = @{}
$rglobal = 0
$qinterp = 0
$animCount = 0
$fileWithAnim = 0
$boxuv = 0
$boxuvFiles = @{}
$faceRot = 0
$extraKeys = @{}
$kfExtra = @{}
$files = 0
foreach ($r in $roots) {
    if (-not (Test-Path $r)) { continue }
    foreach ($f in (Get-ChildItem -Recurse -Path $r -Include *.bbmodel, *.geo.json)) {
        $files++
        try { $j = [System.IO.File]::ReadAllText($f.FullName) | ConvertFrom-Json } catch { continue }
        $anims = @($j.animations)
        $had = $false
        foreach ($a in $anims) {
            if ($null -eq $a) { continue }
            $had = $true
            $animCount++
            $lv = [string]$a.loop
            if ($loop.ContainsKey($lv)) { $loop[$lv] = $loop[$lv] + 1 } else { $loop[$lv] = 1 }
            foreach ($p in $a.PSObject.Properties) {
                if ($p.Name -notin @('uuid','name','loop','override','length','snapping','selected','group_name','scope','anim_time_update','blend_weight','start_delay','loop_delay','animators')) {
                    if ($extraKeys.ContainsKey($p.Name)) { $extraKeys[$p.Name] = $extraKeys[$p.Name] + 1 } else { $extraKeys[$p.Name] = 1 }
                }
            }
            if ($null -eq $a.animators) { continue }
            foreach ($k in $a.animators.PSObject.Properties) {
                $v = $k.Value
                $t = [string]$v.type
                if ($atype.ContainsKey($t)) { $atype[$t] = $atype[$t] + 1 } else { $atype[$t] = 1 }
                if ([bool]$v.rotation_global) { $rglobal++ }
                if ([bool]$v.quaternion_interpolation) { $qinterp++ }
                foreach ($kf in @($v.keyframes)) {
                    if ($null -eq $kf -or $null -eq $kf.channel) { continue }
                    $c = [string]$kf.channel
                    if ($chan.ContainsKey($c)) { $chan[$c] = $chan[$c] + 1 } else { $chan[$c] = 1 }
                    $i = [string]$kf.interpolation
                    if ($interp.ContainsKey($i)) { $interp[$i] = $interp[$i] + 1 } else { $interp[$i] = 1 }
                    foreach ($p in $kf.PSObject.Properties) {
                        if ($p.Name -notin @('channel','data_points','uuid','time','color','interpolation')) {
                            if ($kfExtra.ContainsKey($p.Name)) { $kfExtra[$p.Name] = $kfExtra[$p.Name] + 1 } else { $kfExtra[$p.Name] = 1 }
                        }
                    }
                    if ($i -eq 'bezier') {
                        Write-Output ("BEZIER sample {0} kf={1}" -f $f.Name, ($kf | ConvertTo-Json -Compress -Depth 8))
                    }
                }
            }
        }
        if ($had) { $fileWithAnim++ }
        foreach ($e in @($j.elements)) {
            if ($null -eq $e) { continue }
            if ($e.box_uv -eq $true) {
                $boxuv++
                if (-not $boxuvFiles.ContainsKey($f.Name)) { $boxuvFiles[$f.Name] = 0 }
                $boxuvFiles[$f.Name] = $boxuvFiles[$f.Name] + 1
            }
            if ($null -ne $e.faces) {
                foreach ($fp in $e.faces.PSObject.Properties) {
                    $r0 = $fp.Value.rotation
                    if ($null -ne $r0 -and [string]$r0 -ne '0') { $faceRot++ }
                }
            }
        }
    }
}
Write-Output ("scanned files: {0}, files with anims: {1}, anims: {2}" -f $files, $fileWithAnim, $animCount)
Write-Output ("loop values: " + (($loop.GetEnumerator() | ForEach-Object { "$($_.Key)=$($_.Value)" }) -join ' '))
Write-Output ("animator types: " + (($atype.GetEnumerator() | ForEach-Object { "$($_.Key)=$($_.Value)" }) -join ' '))
Write-Output ("channels: " + (($chan.GetEnumerator() | ForEach-Object { "$($_.Key)=$($_.Value)" }) -join ' '))
Write-Output ("interpolations: " + (($interp.GetEnumerator() | ForEach-Object { "$($_.Key)=$($_.Value)" }) -join ' '))
Write-Output ("rotation_global true: $rglobal, quaternion_interpolation true: $qinterp")
Write-Output ("anim extra keys: " + (($extraKeys.GetEnumerator() | ForEach-Object { "$($_.Key)=$($_.Value)" }) -join ' '))
Write-Output ("keyframe extra keys: " + (($kfExtra.GetEnumerator() | ForEach-Object { "$($_.Key)=$($_.Value)" }) -join ' '))
Write-Output ("box_uv cubes: $boxuv in $($boxuvFiles.Count) files")
$boxuvFiles.GetEnumerator() | Select-Object -First 12 | ForEach-Object { Write-Output ("  boxuv {0} -> {1}" -f $_.Key, $_.Value) }
Write-Output ("faces with rotation != 0: $faceRot")
