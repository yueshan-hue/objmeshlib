param(
  [Parameter(Mandatory = $true, Position = 0, ValueFromRemainingArguments = $true)]
  [string[]] $Files
)
foreach ($f in $Files) {
    if (-not (Test-Path -LiteralPath $f)) { Write-Output ("MISSING " + $f); continue }
    $b = [System.IO.File]::ReadAllBytes($f)
    $bom = ($b.Length -ge 3 -and $b[0] -eq 0xEF -and $b[1] -eq 0xBB -and $b[2] -eq 0xBF)
    # 检测是否含非 ASCII（中文）字节
    $nonAscii = $false
    foreach ($x in $b) { if ($x -gt 127) { $nonAscii = $true; break } }
    Write-Output ("bom=" + $bom + " nonascii=" + $nonAscii + " len=" + $b.Length + "  " + $f)
}
