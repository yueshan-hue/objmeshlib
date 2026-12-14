param([string] $Target)
$b = [System.IO.File]::ReadAllBytes($Target)
if ($b.Length -gt 2 -and $b[0] -eq 0xEF -and $b[1] -eq 0xBB -and $b[2] -eq 0xBF) {
    $txt = [System.IO.File]::ReadAllText($Target)
    [System.IO.File]::WriteAllText($Target, $txt, (New-Object System.Text.UTF8Encoding($false)))
    'BOM stripped'
} else {
    'no BOM'
}
