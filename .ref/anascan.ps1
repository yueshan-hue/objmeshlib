$root = 'E:\Temp\mi-verify\art\blockbench\animated'

function Arr($x) { if ($null -eq $x) { @() } else { @($x) } }
function Prop($obj, $name) {
    if ($null -eq $obj) { return $null }
    return $obj.PSObject.Properties[$name].Value
}
function Count-Groups($nodes) {
    $n = 0
    foreach ($x in (Arr $nodes)) {
        if ($x -is [System.Management.Automation.PSCustomObject]) {
            $n++
            $n += Count-Groups (Prop $x 'children')
        }
    }
    return $n
}

Get-ChildItem $root -Filter *.bbmodel | Sort-Object Name | ForEach-Object {
    $p = $_.FullName
    try { $j = Get-Content $p -Raw -Encoding UTF8 | ConvertFrom-Json }
    catch { Write-Output ("== {0} PARSE FAIL {1}" -f $_.Name, $_.Exception.Message); return }
    $meta = Prop $j 'meta'
    $fmt = if ($meta) { Prop $meta 'model_format' } else { $null }
    $elems = Arr (Prop $j 'elements')
    $outl = Arr (Prop $j 'outliner')
    $tex = Arr (Prop $j 'textures')
    $internal = 0
    foreach ($t in $tex) {
        if ($t -and -not (Prop $t 'namespace') -and -not (Prop $t 'path')) { $internal++ }
    }
    Write-Output ("== {0} {1}KB fmt={2} elements={3} groups={4} tex={5} internal={6}" -f `
        $_.Name, [math]::Round($_.Length / 1KB), $fmt, $elems.Count, (Count-Groups $outl), $tex.Count, $internal)
    foreach ($a in (Arr (Prop $j 'animations'))) {
        if (-not $a) { continue }
        $animators = Prop $a 'animators'
        $vals = @()
        if ($animators -is [System.Array]) { $vals = Arr $animators }
        elseif ($animators) { $vals = @($animators.PSObject.Properties | ForEach-Object { $_.Value }) }
        $kfs = 0; $mx = 0.0; $chans = @{}
        foreach ($v in $vals) {
            if (-not $v) { continue }
            foreach ($kf in (Arr (Prop $v 'keyframes'))) {
                if (-not $kf) { continue }
                $k = $kf
                if (Prop $kf 'kf') { $k = Prop $kf 'kf' }
                $kfs++
                $t = 0.0
                try { $t = [double](Prop $k 'time') } catch { }
                if ($t -gt $mx) { $mx = $t }
                $c = Prop $k 'channel'
                if (-not $c) { $c = '?' }
                $chans[$c] = 1 + [int]$chans[$c]
            }
        }
        $ch = ($chans.GetEnumerator() | ForEach-Object { '{0}={1}' -f $_.Key, $_.Value }) -join ' '
        Write-Output ("   anim: {0} len={1} loop={2} animators={3} kfs={4} maxT={5} {6}" -f `
            (Prop $a 'name'), (Prop $a 'length'), (Prop $a 'loop'), $vals.Count, $kfs, [math]::Round($mx, 2), $ch)
    }
}
