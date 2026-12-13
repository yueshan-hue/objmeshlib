Add-Type -AssemblyName System.Drawing
Add-Type -AssemblyName System.Windows.Forms
$bounds = [System.Windows.Forms.SystemInformation]::VirtualScreen
$bmp = New-Object System.Drawing.Bitmap($bounds.Width, $bounds.Height)
$g = [System.Drawing.Graphics]::FromImage($bmp)
$g.CopyFromScreen($bounds.X, $bounds.Y, 0, 0, $bmp.Size)
$out = Join-Path $PSScriptRoot ('desktop-' + (Get-Date -Format 'HHmmss') + '.png')
$bmp.Save($out)
$g.Dispose()
$bmp.Dispose()
'saved: ' + $out
