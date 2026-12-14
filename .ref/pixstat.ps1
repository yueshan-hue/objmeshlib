param(
  [Alias('Png')]
  [string] $Src,
  [int] $X = 0,
  [int] $Y = 0,
  [int] $W = 0,
  [int] $H = 0
)
Add-Type -AssemblyName System.Drawing
$img = New-Object System.Drawing.Bitmap $Src
if ($W -le 0) { $W = $img.Width }
if ($H -le 0) { $H = $img.Height }
$pink = 0; $green = 0; $white = 0; $sky = 0; $other = 0
for ($j = 0; $j -lt $H; $j++) {
  for ($i = 0; $i -lt $W; $i++) {
    $c = $img.GetPixel($X + $i, $Y + $j)
    $r = $c.R; $g = $c.G; $b = $c.B
    if ($r -gt 120 -and $r -gt $g + 40 -and $b -gt $g + 10) { $pink++ }
    elseif ($g -gt 90 -and $g -gt $r + 25 -and $g -gt $b + 25) { $green++ }
    elseif ($r -gt 200 -and $g -gt 200 -and $b -gt 200) { $white++ }
    elseif ($b -gt $r -and $b -gt 150) { $sky++ }
    else { $other++ }
  }
}
"region ${W}x${H} @($X,$Y): pink=$pink green=$green white=$white sky=$sky other=$other"
$img.Dispose()
