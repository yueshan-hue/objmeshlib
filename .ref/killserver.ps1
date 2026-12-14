$procs = Get-CimInstance Win32_Process -Filter "Name='java.exe'" | Where-Object { $_.CommandLine -like '*DedicatedServer*' }
foreach ($p in $procs) {
    Stop-Process -Id $p.ProcessId -Force
    "killed " + $p.ProcessId
}
if (-not $procs) { 'no server process found' }
# also stop gradle daemon running runServer
$g = Get-CimInstance Win32_Process -Filter "Name='java.exe'" | Where-Object { $_.CommandLine -like '*GradleDaemon*' -and $_.CommandLine -like '*runServer*' }
foreach ($p in $g) { Stop-Process -Id $p.ProcessId -Force; 'killed gradle ' + $p.ProcessId }
