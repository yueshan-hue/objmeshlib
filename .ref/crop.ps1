# Crops and upscales a region of a screenshot so small geometry is judgeable.
param(
    [string]$Image,
    [int]$X = 0,
    [int]$Y = 0,
    [int]$W = 200,
    [int]$H = 200,
    [int]$Zoom = 4,
    [string]$Out
)
Add-Type -AssemblyName System.Drawing
$pw = [int]($W * $Zoom)
$ph = [int]($H * $Zoom)
$src = [System.Drawing.Image]::FromFile($Image)
$rect = New-Object System.Drawing.Rectangle -ArgumentList $X, $Y, $W, $H
$bmp = New-Object System.Drawing.Bitmap -ArgumentList $pw, $ph
$g = [System.Drawing.Graphics]::FromImage($bmp)
$g.InterpolationMode = [System.Drawing.Drawing2D.InterpolationMode]::NearestNeighbor
$dest = New-Object System.Drawing.Rectangle -ArgumentList 0, 0, $pw, $ph
$g.DrawImage($src, $dest, $rect, [System.Drawing.GraphicsUnit]::Pixel)
$g.Dispose()
$bmp.Save($Out, [System.Drawing.Imaging.ImageFormat]::Png)
$bmp.Dispose()
$src.Dispose()
Write-Output "saved $Out (${pw}x${ph})"
