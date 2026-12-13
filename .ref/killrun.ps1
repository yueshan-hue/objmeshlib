param([switch]$DryRun)
$targets = Get-CimInstance Win32_Process -Filter "Name='java.exe'" | Where-Object {
    $_.CommandLine -match 'objdev' -or
    $_.CommandLine -match 'fml\.modFolders=objmeshlib' -or
    ($_.CommandLine -match 'net\.minecraft\.client' -and $_.CommandLine -match 'forgeclientdev')
}
if (-not $targets) { Write-Host "no matching java processes"; exit 0 }
foreach ($p in $targets) {
    $head = $p.CommandLine
    if ($head.Length -gt 140) { $head = $head.Substring(0,140) }
    Write-Host ("PID {0}  {1}" -f $p.ProcessId, $head)
    if (-not $DryRun) { Stop-Process -Id $p.ProcessId -Force -ErrorAction SilentlyContinue }
}
