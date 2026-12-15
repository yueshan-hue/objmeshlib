# Probe whether the Blockbench MCP endpoint is reachable and whether Blockbench runs.
$ErrorActionPreference = 'SilentlyContinue'

Write-Output '--- port 3000 listeners ---'
$conns = Get-NetTCPConnection -LocalPort 3000 -State Listen
if ($null -eq $conns) { Write-Output '(none)' } else {
  foreach ($c in $conns) { Write-Output ("listen {0}:{1} pid={2}" -f $c.LocalAddress, $c.LocalPort, $c.OwningProcess) }
}

Write-Output '--- tcp test 127.0.0.1:3000 ---'
$tcp = Test-NetConnection -ComputerName 127.0.0.1 -Port 3000 -InformationLevel Quiet
Write-Output ("reachable={0}" -f $tcp)

Write-Output '--- blockbench-ish processes ---'
$procs = Get-Process | Where-Object { $_.ProcessName -match 'block' }
if ($null -eq $procs) { Write-Output '(none)' } else {
  foreach ($p in $procs) { Write-Output ("{0} pid={1} path={2}" -f $p.ProcessName, $p.Id, $p.Path) }
}

Write-Output '--- user mcp.json blockbench entry ---'
$mcp = Join-Path $HOME '.qoder\mcp.json'
if (Test-Path $mcp) {
  $raw = Get-Content -Raw -Encoding UTF8 $mcp
  try {
    $obj = $raw | ConvertFrom-Json
    foreach ($name in $obj.mcpServers.PSObject.Properties.Name) {
      $s = $obj.mcpServers.$name
      Write-Output ("server={0} url={1} type={2} disabled={3}" -f $name, $s.url, $s.type, $s.disabled)
    }
  } catch { Write-Output 'parse-failed' }
} else { Write-Output '(no user mcp.json)' }

Write-Output '--- installed blockbench plugins ---'
$plugdirs = @(
  (Join-Path $APPDATA 'Blockbench\plugins'),
  (Join-Path $env:APPDATA 'Blockbench\plugins')
)
foreach ($d in $plugdirs) {
  if (Test-Path $d) {
    Write-Output ("dir={0}" -f $d)
    Get-ChildItem $d -File | ForEach-Object { Write-Output ("  {0}  {1} bytes" -f $_.Name, $_.Length) }
  }
}
Write-Output '--- done ---'
