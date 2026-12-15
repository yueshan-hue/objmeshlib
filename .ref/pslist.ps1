# List java processes on this machine, tagging dev game clients vs gradle daemons.
Get-CimInstance Win32_Process -Filter "Name='java.exe'" | ForEach-Object {
  $cl = $_.CommandLine
  if (-not $cl) { $cl = '' }
  $kind = if ($cl -match 'forgeclientdev') { 'GAME-CLIENT' }
          elseif ($cl -match 'GradleDaemon') { 'GRADLE-DAEMON' }
          elseif ($cl -match 'GradleWrapperMain') { 'GRADLE-WRAPPER' }
          else { 'OTHER' }
  '{0,-8} {1,-15} {2:HH:mm:ss}  {3}' -f $_.ProcessId, $kind, $_.CreationDate, ($cl.Substring(0, [Math]::Min(110, $cl.Length)))
}
