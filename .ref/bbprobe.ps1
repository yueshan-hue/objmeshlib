$ErrorActionPreference = 'SilentlyContinue'
$tcp = Test-NetConnection -ComputerName 127.0.0.1 -Port 3000 -InformationLevel Quiet
Write-Host ("port3000_open=" + $tcp)
try {
    $r = Invoke-WebRequest -Uri 'http://localhost:3000/bb-mcp' -Method GET -TimeoutSec 5 -UseBasicParsing
    Write-Host ("http_status=" + $r.StatusCode)
} catch {
    $resp = $_.Exception.Response
    if ($resp) { Write-Host ("http_status=" + [int]$resp.StatusCode) }
    else { Write-Host ("resp=" + $_.Exception.Message) }
}
