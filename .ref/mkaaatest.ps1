Add-Type -AssemblyName System.Drawing
$dir = Join-Path (Split-Path $PSScriptRoot -Parent) 'examples\aaa\src\main\resources\assets\aaa\textures\block'
New-Item -ItemType Directory -Force -Path $dir | Out-Null

function New-Tex([string]$name, [int]$r, [int]$g, [int]$b) {
    $bmp = New-Object System.Drawing.Bitmap 16,16
    for ($y=0; $y -lt 16; $y++) {
        for ($x=0; $x -lt 16; $x++) {
            $edge = ($x -eq 0 -or $y -eq 0 -or $x -eq 15 -or $y -eq 15)
            $diag = ([Math]::Abs($x-$y) -le 1) -or (($x + $y) -ge 14 -and ($x + $y) -le 17)
            if ($edge) { $c = [System.Drawing.Color]::FromArgb(255, 20, 20, 25) }
            elseif ($diag) { $c = [System.Drawing.Color]::FromArgb(255, ([int]($r*0.6)), ([int]($g*0.6)), ([int]($b*0.6))) }
            else { $c = [System.Drawing.Color]::FromArgb(255, $r, $g, $b) }
            $bmp.SetPixel($x, $y, $c)
        }
    }
    $out = Join-Path $dir ($name + '.png')
    $bmp.Save($out, [System.Drawing.Imaging.ImageFormat]::Png)
    $bmp.Dispose()
    $out
}

New-Tex 'foo_tex' 226 96 138
New-Tex 'bar_tex' 92 178 86
