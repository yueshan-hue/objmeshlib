Add-Type -AssemblyName System.Drawing
$repo = Split-Path -Parent (Split-Path -Parent $PSScriptRoot)
$targets = @(
    (Join-Path $PSScriptRoot 'objmeshlib-16.png'),
    (Join-Path $repo 'src\main\resources\assets\objmeshlib\textures\logo.png'),
    (Join-Path $repo 'docs\assets\logo-256.png')
)
$log = Join-Path $PSScriptRoot 'verify.out'
$rows = @()
foreach ($t in $targets) {
    if (-not (Test-Path -LiteralPath $t)) {
        $rows += "MISSING  $t"
        continue
    }
    $fs = [System.IO.File]::Open($t, 'Open', 'Read', 'ReadWrite')
    try {
        $img = [System.Drawing.Image]::FromStream($fs)
        $rows += ("OK  {0,-14}  {1}x{2}  {3} bytes" -f (Split-Path $t -Leaf), $img.Width, $img.Height, (Get-Item -LiteralPath $t).Length)
        $img.Dispose()
    } finally {
        $fs.Dispose()
    }
}
$rows | Set-Content -LiteralPath $log -Encoding ASCII
Write-Host ($rows -join "`n")
