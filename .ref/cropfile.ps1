param(
  [string] $Src = 'E:\objdev\examples\aaa\run\screenshots\aaa_view.png',
  [string] $Dst = 'E:\objdev\.ref\aaa_crop.png',
  [int] $X = 0,
  [int] $Y = 0,
  [int] $W = 0,
  [int] $H = 0
)
Add-Type -AssemblyName System.Drawing
$img = [System.Drawing.Image]::FromFile($Src)
"src size: $($img.Width)x$($img.Height)"
if ($W -le 0) { $W = [Math]::Min(900, $img.Width) }
if ($H -le 0) { $H = [Math]::Min(600, $img.Height) }
if ($X -le 0) { $X = [int](($img.Width - $W) / 2) }
if ($Y -le 0) { $Y = [int](($img.Height - $H) / 2) }
$bmp = New-Object System.Drawing.Bitmap $W, $H
$g = [System.Drawing.Graphics]::FromImage($bmp)
$g.DrawImage($img, (New-Object System.Drawing.Rectangle 0, 0, $W, $H), (New-Object System.Drawing.Rectangle $X, $Y, $W, $H), [System.Drawing.GraphicsUnit]::Pixel)
$g.Dispose()
$img.Dispose()
$bmp.Save($Dst, [System.Drawing.Imaging.ImageFormat]::Png)
$bmp.Dispose()
"crop -> $Dst"
