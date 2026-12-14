param([int]$Pid2 = 38984)
$p = Get-Process -Id $Pid2 -ErrorAction SilentlyContinue
if (-not $p) { Write-Output 'gone'; exit }
$c1 = $p.TotalProcessorTime.TotalSeconds
Start-Sleep -Seconds 4
$p.Refresh()
$c2 = $p.TotalProcessorTime.TotalSeconds
Write-Output ("pid={0} cpuA={1:N1} cpuB={2:N2} delta={3:N2}s ws={4}MB" -f $Pid2, $c1, $c2, ($c2 - $c1), [math]::Round($p.WorkingSet64 / 1MB))
