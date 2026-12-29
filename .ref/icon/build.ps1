# Regenerate ObjMeshLib mod icons from a 16x16 ASCII master.
#
# Master (the only file to edit for a visual change): .ref/icon/grid.txt
#   One char per pixel, 16 rows, 16 cols. Palette keys:
#     .  transparent (skipped; Bitmap starts fully transparent)
#     D  #1A3D2A  dark outline
#     L  #2F6B47  dark green  (right face of iso cube)
#     M  #4E9B68  mid green   (left face)
#     H  #8DD3A3  light green (top face)
#     O  #FB782C  NeoForge orange  (UV-origin cross on top-left vertex)
#     W  #F5F5F5  white            (bone pivot dot)
#
# Outputs (nearest-neighbour upscale, alpha preserved):
#   .ref/icon/objmeshlib-16.png                                        master 16x16
#   src/main/resources/assets/objmeshlib/textures/logo.png             128x128, ships in jar
#   docs/assets/logo-256.png                                           256x256, GitHub preview
#
# Rerun from repo root:
#   powershell -NoProfile -ExecutionPolicy Bypass -File .ref\icon\build.ps1
#
# Notes on implementation choices (do not "simplify"):
#   - Uses SetPixel fill loops for upscaling instead of Graphics.DrawImage.
#     GDI+ DrawImage interpolates alpha at edges even with NearestNeighbor,
#     which yields semi-transparent halos around the cube silhouette.
#   - '.' pixels are skipped (never SetPixel ARGB(0,0,0,0)); Bitmap is
#     allocated as Format32bppArgb whose default is already fully clear.
#   - ASCII only. Do NOT put non-ASCII literals in this file: powershell
#     -File reads the script as ANSI, so any Chinese path/comment gets
#     mojibake and the script would write outputs into wrong directories.
#   - Paths derive from $PSScriptRoot (no `../..`), so the script works
#     both from the real workspace path and from the E:\objdev junction.

Add-Type -AssemblyName System.Drawing

$scriptDir = $PSScriptRoot                          # ...\.\.ref\icon
$refDir    = Split-Path -Parent $scriptDir          # ...\.\.ref
$repoRoot  = Split-Path -Parent $refDir             # ...\ repo root

$gridPath = Join-Path $scriptDir 'grid.txt'
$out16    = Join-Path $scriptDir 'objmeshlib-16.png'
$out128   = Join-Path $repoRoot 'src\main\resources\assets\objmeshlib\textures\logo.png'
$out256   = Join-Path $repoRoot 'docs\assets\logo-256.png'

if (-not (Test-Path -LiteralPath $gridPath)) {
    throw "grid.txt not found at $gridPath"
}

# Color table (RGB; alpha applied at SetPixel time via FromArgb(255, r, g, b)).
$palette = @{
    'D' = [System.Drawing.Color]::FromArgb(255, 0x1A, 0x3D, 0x2A)
    'L' = [System.Drawing.Color]::FromArgb(255, 0x2F, 0x6B, 0x47)
    'M' = [System.Drawing.Color]::FromArgb(255, 0x4E, 0x9B, 0x68)
    'H' = [System.Drawing.Color]::FromArgb(255, 0x8D, 0xD3, 0xA3)
    'O' = [System.Drawing.Color]::FromArgb(255, 0xFB, 0x78, 0x2C)
    'W' = [System.Drawing.Color]::FromArgb(255, 0xF5, 0xF5, 0xF5)
}

$size = 16
$bmp = New-Object System.Drawing.Bitmap $size, $size, ([System.Drawing.Imaging.PixelFormat]::Format32bppArgb)

$lines = @(Get-Content -LiteralPath $gridPath -Encoding UTF8)
if ($lines.Count -lt $size) {
    $bmp.Dispose()
    throw "grid.txt must have at least $size rows, got $($lines.Count)"
}
# Strip UTF-8 BOM from first row if present.
if ($lines[0] -and ([int][char]$lines[0][0]) -eq 0xFEFF) {
    $lines[0] = $lines[0].Substring(1)
}

for ($y = 0; $y -lt $size; $y++) {
    $row = $lines[$y]
    if ($null -eq $row) { $row = '' }
    if ($row.Length -lt $size) {
        $bmp.Dispose()
        throw "grid.txt row $y has length $($row.Length), expected $size"
    }
    for ($x = 0; $x -lt $size; $x++) {
        $ch = [string]$row[$x]
        if ($ch -eq '.') { continue }
        if (-not $palette.ContainsKey($ch)) {
            $bmp.Dispose()
            throw "grid.txt unknown palette char '$ch' at ($x,$y)"
        }
        $bmp.SetPixel($x, $y, $palette[$ch])
    }
}

function Save-NearestNeighbor {
    param(
        [System.Drawing.Bitmap] $Src,
        [int] $Factor,
        [string] $Path
    )
    $w = $Src.Width  * $Factor
    $h = $Src.Height * $Factor
    $dst = New-Object System.Drawing.Bitmap $w, $h, ([System.Drawing.Imaging.PixelFormat]::Format32bppArgb)
    for ($sy = 0; $sy -lt $Src.Height; $sy++) {
        for ($sx = 0; $sx -lt $Src.Width; $sx++) {
            $c = $Src.GetPixel($sx, $sy)
            if ($c.A -eq 0) { continue }
            for ($dy = 0; $dy -lt $Factor; $dy++) {
                $by = $sy * $Factor + $dy
                for ($dx = 0; $dx -lt $Factor; $dx++) {
                    $dst.SetPixel($sx * $Factor + $dx, $by, $c)
                }
            }
        }
    }
    $dir = Split-Path -Parent $Path
    if (-not (Test-Path -LiteralPath $dir)) {
        New-Item -ItemType Directory -Force -Path $dir | Out-Null
    }
    $dst.Save($Path, [System.Drawing.Imaging.ImageFormat]::Png)
    $dst.Dispose()
}

# Master 16x16.
$dir16 = Split-Path -Parent $out16
if (-not (Test-Path -LiteralPath $dir16)) {
    New-Item -ItemType Directory -Force -Path $dir16 | Out-Null
}
$bmp.Save($out16, [System.Drawing.Imaging.ImageFormat]::Png)

# Upscaled targets.
Save-NearestNeighbor -Src $bmp -Factor 8  -Path $out128
Save-NearestNeighbor -Src $bmp -Factor 16 -Path $out256

$bmp.Dispose()

Write-Host "wrote $out16"
Write-Host "wrote $out128"
Write-Host "wrote $out256"
