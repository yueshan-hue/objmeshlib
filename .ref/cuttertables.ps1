$ErrorActionPreference = 'Stop'
$full = Join-Path (Get-Location).Path 'src\main\java\net\objmeshlib\internal\obj\ObjParser.java'
$raw = [System.IO.File]::ReadAllText($full, [System.Text.Encoding]::UTF8)
$nl = "`n"
if ($raw.Contains("`r`n")) { $nl = "`r`n" }
$lines = $raw -split "`r?`n"
Write-Output "EOL_CRLF=$($nl -eq "`r`n")"
Write-Output "TOTAL=$($lines.Count)"
# 校验边界（1 基行号 -> 0 基数组下标）
Write-Output "L456=$($lines[455])"
Write-Output "L457=$($lines[456])"
Write-Output "L458=$($lines[457])"
Write-Output "L501=$($lines[500])"
Write-Output "L637=$($lines[636])"
Write-Output "L638=$($lines[637])"
Write-Output "L639=$($lines[638])"
if ($lines[457] -notmatch 'computeBounds' -or $lines[500] -notmatch 'final class VertexTable' -or $lines[638] -notmatch '^\}') {
  Write-Output 'ABORT: boundary check failed'
  exit 1
}
$out = @()
$out += $lines[0..456]
$out += $lines[638..($lines.Count - 1)]
$enc = New-Object System.Text.UTF8Encoding($false)
$out -join $nl | Out-Null
[System.IO.File]::WriteAllText($full, (($out -join $nl) + $nl), (New-Object System.Text.UTF8Encoding($false)))
Write-Output "NEW_TOTAL=$($out.Count)"
