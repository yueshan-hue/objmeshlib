param(
  [Parameter(Mandatory = $true)][string] $A,
  [Parameter(Mandatory = $true)][string] $B,
  [int] $Tol = 8
)
# Frame diff: count pixels whose RGB differ by more than $Tol in any channel.
Add-Type -AssemblyName System.Drawing
$ia = New-Object System.Drawing.Bitmap $A
$ib = New-Object System.Drawing.Bitmap $B
if ($ia.Width -ne $ib.Width -or $ia.Height -ne $ib.Height) {
  Write-Output ("size mismatch: {0}x{1} vs {2}x{3}" -f $ia.Width, $ia.Height, $ib.Width, $ib.Height)
  exit 1
}
$w = $ia.Width; $h = $ia.Height
$ra = New-Object System.Drawing.Rectangle 0, 0, $w, $h
$da = $ia.LockBits($ra, [System.Drawing.Imaging.ImageLockMode]::ReadOnly, [System.Drawing.Imaging.PixelFormat]::Format32bppArgb)
$db = $ib.LockBits($ra, [System.Drawing.Imaging.ImageLockMode]::ReadOnly, [System.Drawing.Imaging.PixelFormat]::Format32bppArgb)
$ba = New-Object byte[] ($da.Stride * $h)
$bb = New-Object byte[] ($db.Stride * $h)
[System.Runtime.InteropServices.Marshal]::Copy($da.Scan0, $ba, 0, $ba.Length)
[System.Runtime.InteropServices.Marshal]::Copy($db.Scan0, $bb, 0, $bb.Length)
$ia.UnlockBits($da); $ib.UnlockBits($db)
$sa = $da.Stride; $sb = $db.Stride
$diff = 0
for ($j = 0; $j -lt $h; $j++) {
  $rowA = $j * $sa; $rowB = $j * $sb
  for ($i = 0; $i -lt $w; $i++) {
    $oA = $rowA + $i * 4; $oB = $rowB + $i * 4
    if ([math]::Abs($ba[$oA] - $bb[$oB]) -gt $Tol -or
        [math]::Abs($ba[$oA + 1] - $bb[$oB + 1]) -gt $Tol -or
        [math]::Abs($ba[$oA + 2] - $bb[$oB + 2]) -gt $Tol) { $diff++ }
  }
}
$pct = [math]::Round(100.0 * $diff / ($w * $h), 3)
Write-Output ("diff={0}/{1} ({2}%) tol={3} A={4} B={5}" -f $diff, ($w * $h), $pct, $Tol, (Split-Path $A -Leaf), (Split-Path $B -Leaf))
$ia.Dispose(); $ib.Dispose()
