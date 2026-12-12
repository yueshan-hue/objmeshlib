# Prints pixel size of a screenshot so crop.ps1 regions can be computed reliably.
param([Parameter(Mandatory = $true)][string]$Image)
Add-Type -AssemblyName System.Drawing
$b = [System.Drawing.Bitmap]::FromFile($Image)
Write-Output "$($b.Width)x$($b.Height)"
$b.Dispose()
