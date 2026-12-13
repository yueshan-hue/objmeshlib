# Compare preview screenshots pixel-wise. ASCII-only literals.
# Usage: shotdiff.ps1 <dir> <baseName> <name2> [<name3> ...] [-Rect x0,y0,x1,y1]
#   base is compared against every following name.
param(
  [Parameter(Mandatory = $true, Position = 0)]
  [string] $Dir,
  [Parameter(Mandatory = $true, Position = 1)]
  [string] $Base,
  [Parameter(Position = 2, ValueFromRemainingArguments = $true)]
  [string[]] $Others = @(),
  [string] $Rect = ''
)

Add-Type -AssemblyName System.Drawing

function Grab([string] $p) {
  # LockBits + one bulk copy. GetPixel() in PowerShell is 100x slower and this
  # runs on ~1M-pixel frames.
  $bmp = New-Object System.Drawing.Bitmap $p
  $rect = New-Object System.Drawing.Rectangle 0, 0, $bmp.Width, $bmp.Height
  $data = $bmp.LockBits($rect, [System.Drawing.Imaging.ImageLockMode]::ReadOnly, [System.Drawing.Imaging.PixelFormat]::Format32bppArgb)
  $stride = $data.Stride
  $buf = New-Object byte[] ($stride * $bmp.Height)
  [System.Runtime.InteropServices.Marshal]::Copy($data.Scan0, $buf, 0, $buf.Length)
  $bmp.UnlockBits($data)
  $size = $bmp.Size
  $bmp.Dispose()
  return [pscustomobject]@{ Pixels = $buf; Stride = $stride; Width = $size.Width; Height = $size.Height }
}

function Measure-FrameDiff($x, $y) {
  # NOT named "Diff": 'diff' is a built-in alias for Compare-Object and aliases
  # win command discovery over functions in Windows PowerShell.
  $w = [Math]::Min($x.Width, $y.Width)
  $h = [Math]::Min($x.Height, $y.Height)
  $x0 = 0; $y0 = 0
  if ($Rect) {
    # Restrict to the model's screen box: clouds / day cycle otherwise dominate.
    $r = $Rect.Split(',')
    $x0 = [int] $r[0]; $y0 = [int] $r[1]
    $w = [Math]::Min($w, [int] $r[2]); $h = [Math]::Min($h, [int] $r[3])
  }
  $count = 0
  $minX = $w; $maxX = -1; $minY = $h; $maxY = -1
  # Format32bppArgb is BGRA in memory on little-endian, so index 0/1/2 = B/G/R.
  $sumB = 0.0; $sumG = 0.0; $sumR = 0.0
  for ($j = $y0; $j -lt $h; $j += 2) {
    $rowA = $j * $x.Stride
    $rowB = $j * $y.Stride
    for ($i = $x0; $i -lt $w; $i += 2) {
      $oa = $rowA + $i * 4
      $ob = $rowB + $i * 4
      $d = [Math]::Abs($x.Pixels[$oa] - $y.Pixels[$ob]) + [Math]::Abs($x.Pixels[$oa + 1] - $y.Pixels[$ob + 1]) + [Math]::Abs($x.Pixels[$oa + 2] - $y.Pixels[$ob + 2])
      if ($d -gt 24) {
        $count++
        if ($i -lt $minX) { $minX = $i }
        if ($i -gt $maxX) { $maxX = $i }
        if ($j -lt $minY) { $minY = $j }
        if ($j -gt $maxY) { $maxY = $j }
        $sumB += ($y.Pixels[$ob] - $x.Pixels[$oa])
        $sumG += ($y.Pixels[$ob + 1] - $x.Pixels[$oa + 1])
        $sumR += ($y.Pixels[$ob + 2] - $x.Pixels[$oa + 2])
      }
    }
  }
  $samples = [Math]::Ceiling(($w - $x0) / 2) * [Math]::Ceiling(($h - $y0) / 2)
  [pscustomobject]@{
    Changed   = $count * 4
    Percent   = [Math]::Round(100.0 * $count / $samples, 3)
    BBox      = if ($maxX -lt 0) { '-' } else { "$minX,$minY-$maxX,$maxY" }
    MeanDelta = if ($count -eq 0) { '-' } else { ('R{0:+0.0;-0.0} G{1:+0.0;-0.0} B{2:+0.0;-0.0}' -f ($sumR / $count), ($sumG / $count), ($sumB / $count)) }
  }
}

$bp = Join-Path $Dir $Base
$b = Grab $bp
Write-Output ("base " + $Base + "  " + $b.Width + "x" + $b.Height)
Write-Output ("target              changed%  bbox                 meanDelta")
foreach ($o in $Others) {
  $r = Measure-FrameDiff $b (Grab (Join-Path $Dir $o))
  Write-Output ("{0,-19} {1,9}  {2,-20}  {3}" -f $o, $r.Percent, $r.BBox, $r.MeanDelta)
}
