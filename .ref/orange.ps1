# Finds the bounding rectangle of the preview's orange AABB in a screenshot, so the
# apparent size can be turned into a distance estimate without eyeballing pixels.
param([string]$Image)
Add-Type -AssemblyName System.Drawing
$bmp = New-Object System.Drawing.Bitmap -ArgumentList $Image
$minX = $bmp.Width; $maxX = -1; $minY = $bmp.Height; $maxY = -1; $n = 0
for ($y = 0; $y -lt $bmp.Height; $y++) {
    for ($x = 0; $x -lt $bmp.Width; $x++) {
        $c = $bmp.GetPixel($x, $y)
        # orange (1.0, 0.65, 0.15) -> roughly (255, 166, 38)
        if ($c.R -gt 200 -and $c.G -gt 110 -and $c.G -lt 210 -and $c.B -lt 110) {
            if ($x -lt $minX) { $minX = $x }
            if ($x -gt $maxX) { $maxX = $x }
            if ($y -lt $minY) { $minY = $y }
            if ($y -gt $maxY) { $maxY = $y }
            $n++
        }
    }
}
$bmp.Dispose()
if ($n -eq 0) { Write-Output 'no orange pixels'; exit }
Write-Output "pixels=$n"
Write-Output "x $minX..$maxX  w=$($maxX - $minX + 1)"
Write-Output "y $minY..$maxY  h=$($maxY - $minY + 1)"
Write-Output "aspect h/w = $([Math]::Round(($maxY - $minY + 1) / [double]($maxX - $minX + 1), 3))"
