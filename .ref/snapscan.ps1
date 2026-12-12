# Scans a screenshot for the probe's tint colors and reports where each one landed.
# Gives a machine-readable verdict on which probe cells actually rendered.
param(
    [Parameter(Mandatory = $true)][string]$Image,
    [int]$Tol = 40
)
Add-Type -AssemblyName System.Drawing
$bmp = New-Object System.Drawing.Bitmap $Image
$targets = [ordered]@{
    'greenWire' = @(0, 255, 160)
    'redQuad'   = @(255, 64, 64)
    'blueSolid' = @(80, 144, 255)
    'orgVan'    = @(255, 160, 48)
    'yelCut'    = @(255, 230, 64)
}
foreach ($k in $targets.Keys) { $targets[$k + 'Probe'] = $null }
$found = @{}
foreach ($k in @($targets.Keys)) {
    if ($null -eq $targets[$k]) { $targets.Remove($k); continue }
}
foreach ($k in $targets.Keys) {
    $found[$k] = [pscustomobject]@{ n = 0; minx = 999999; maxx = -1; miny = 999999; maxy = -1 }
}
for ($y = 0; $y -lt $bmp.Height; $y += 2) {
    for ($x = 0; $x -lt $bmp.Width; $x += 2) {
        $c = $bmp.GetPixel($x, $y)
        foreach ($k in $targets.Keys) {
            $t = $targets[$k]
            if ([Math]::Abs($c.R - $t[0]) -le $Tol -and [Math]::Abs($c.G - $t[1]) -le $Tol -and [Math]::Abs($c.B - $t[2]) -le $Tol) {
                $f = $found[$k]
                $f.n++
                if ($x -lt $f.minx) { $f.minx = $x }
                if ($x -gt $f.maxx) { $f.maxx = $x }
                if ($y -lt $f.miny) { $f.miny = $y }
                if ($y -gt $f.maxy) { $f.maxy = $y }
            }
        }
    }
}
$bmp.Dispose()
Write-Output ("image " + $bmp.Width)
foreach ($k in $found.Keys) {
    $f = $found[$k]
    if ($f.n -eq 0) {
        Write-Output ($k + " : ABSENT")
    } else {
        Write-Output ($k + " : px=" + $f.n + " x[" + $f.minx + ".." + $f.maxx + "] y[" + $f.miny + ".." + $f.maxy + "]")
    }
}
