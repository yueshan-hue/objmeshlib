param([string]$Path = 'E:\objdev\examples\aaa\run\saves\AaaTest.stale1\level.dat')
$bytes = [System.IO.File]::ReadAllBytes($Path)
if ($bytes[0] -eq 0x1f -and $bytes[1] -eq 0x8b) {
    $ms = New-Object System.IO.MemoryStream(, $bytes)
    $gz = New-Object System.IO.Compression.GZipStream($ms, [System.IO.Compression.CompressionMode]::Decompress)
    $out = New-Object System.IO.MemoryStream
    $gz.CopyTo($out)
    $gz.Close(); $ms.Close()
    $data = $out.ToArray()
} else { $data = $bytes }
Write-Output ("decoded bytes: " + $data.Length)
$sb = New-Object System.Text.StringBuilder
$cur = ''
foreach ($b in $data) {
    if ($b -ge 32 -and $b -lt 127) { [void]$sb.Append([char]$b) }
    else {
        if ($sb.Length -ge 3) { $cur += ($sb.ToString() + ' | ') }
        [void]$sb.Clear()
    }
}
if ($sb.Length -ge 3) { $cur += $sb.ToString() }
$out2 = Join-Path $PSScriptRoot 'levelname.txt'
Set-Content -Path $out2 -Value $cur -Encoding UTF8
Write-Output ("saved: " + $out2)
$idx = $cur.IndexOf('LevelName')
if ($idx -ge 0) { Write-Output ('LevelName~ ' + $cur.Substring($idx, [Math]::Min(160, $cur.Length - $idx))) } else { Write-Output 'LevelName NOT FOUND' }
