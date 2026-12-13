$ErrorActionPreference = 'Stop'
$src = 'E:\Temp\mi-verify\art\blockbench\animated\medical_diagnostic_pod.bbmodel'
$txt = [System.IO.File]::ReadAllText($src)
$j = $txt | ConvertFrom-Json
foreach ($a in $j.animations) {
    Write-Output ("--- anim {0}  loop={1} length={2} anim_time_update=[{3}] blend=[{4}]" -f $a.name, $a.loop, $a.length, $a.anim_time_update, $a.blend_weight)
    if ($null -eq $a.animators) { Write-Output "   (no animators key)"; continue }
    foreach ($k in $a.animators.PSObject.Properties) {
        Write-Output ("   animator {0} -> {1}" -f $k.Name, ($k.Value | ConvertTo-Json -Compress -Depth 8))
    }
}
Write-Output "=== exported animation jsons under mi-verify ==="
Get-ChildItem -Recurse -Path 'E:\Temp\mi-verify\src' -Filter *.json -ErrorAction SilentlyContinue |
    Where-Object { $_.FullName -match 'nimation' } |
    Select-Object -First 30 FullName |
    ForEach-Object { Write-Output $_.FullName }
