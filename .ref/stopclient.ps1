$targets = Get-CimInstance Win32_Process -Filter "Name='java.exe'" | Where-Object {
    $_.CommandLine -and ($_.CommandLine -like '*forgeclientdev*' -or $_.CommandLine -like '*net.objmeshlib*runClient*' -or ($_.CommandLine -like '*GradleWorkerMain*' -and $_.CommandLine -like '*objdev*'))
}
if (-not $targets) {
    # fall back: the client is the java whose cmdline contains --launchTarget forgeclientdev
    $targets = Get-CimInstance Win32_Process -Filter "Name='java.exe'" | Where-Object { $_.CommandLine -like '*launchTarget*forgeclientdev*' }
}
foreach ($p in $targets) {
    'killing PID ' + $p.ProcessId
    Stop-Process -Id $p.ProcessId -Force -ErrorAction SilentlyContinue
}
if (-not $targets) { 'no matching client process' }
