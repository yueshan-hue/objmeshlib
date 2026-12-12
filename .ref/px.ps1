# Reports the exact pixels of a PNG so we can tell whether white.png is really
# opaque white (a transparent fallback texture makes every cutout pixel discard).
param([string]$Image)
Add-Type -AssemblyName System.Drawing
$bmp = New-Object System.Drawing.Bitmap($Image)
$out = @()
$out += "size   = $($bmp.Width)x$($bmp.Height)"
$out += "pixel  = $($bmp.PixelFormat)"
for ($y = 0; $y -lt [Math]::Min(2, $bmp.Height); $y++) {
    for ($x = 0; $x -lt [Math]::Min(2, $bmp.Width); $x++) {
        $c = $bmp.GetPixel($x, $y)
        $out += ("  ({0},{1}) A={2} R={3} G={4} B={5}" -f $x, $y, $c.A, $c.R, $c.G, $c.B)
    }
}
$bmp.Dispose()
$dir = Split-Path -Parent $PSScriptRoot
[IO.File]::WriteAllLines((Join-Path $dir '.ref\tmp\whitepx.txt'), $out)
$out
