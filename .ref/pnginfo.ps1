# Dumps PNG chunk names + IHDR fields. GDI+ (System.Drawing) stamps an iCCP profile
# that libpng rejects ("known incorrect sRGB profile"), which is worth ruling out for
# the fallback white texture before blaming the render layer.
param([string]$Image)
$b = [IO.File]::ReadAllBytes($Image)
$sig = -join (0..7 | ForEach-Object { [char]$b[$_] })
Write-Output "signature = $sig"
$i = 8
while ($i + 8 -le $b.Length) {
    $len = [uint32]($b[$i] * 16777216 + $b[$i + 1] * 65536 + $b[$i + 2] * 256 + $b[$i + 3])
    $name = [Text.Encoding]::ASCII.GetString($b, $i + 4, 4)
    $line = "chunk $name  len=$len"
    if ($name -eq 'IHDR') {
        $w = [uint32]($b[$i + 8] * 16777216 + $b[$i + 9] * 65536 + $b[$i + 10] * 256 + $b[$i + 11])
        $h = [uint32]($b[$i + 12] * 16777216 + $b[$i + 13] * 65536 + $b[$i + 14] * 256 + $b[$i + 15])
        $line += "  ${w}x${h} bitdepth=$($b[$i + 16]) colortype=$($b[$i + 17]) interlace=$($b[$i + 24])"
    }
    Write-Output $line
    $i += 12 + $len
    if ($len -gt 10000000) { Write-Output 'broken chunk stream'; break }
}
