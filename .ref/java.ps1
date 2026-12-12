# Lists java processes with enough of their command line to tell the dev client
# apart from the Gradle daemon / language server before killing it.
param([switch]$Kill)
$ps = Get-CimInstance Win32_Process -Filter "Name='java.exe' or Name='javaw.exe'"
foreach ($p in $ps) {
    $cl = $p.CommandLine
    if ($null -eq $cl) { $cl = '' }
    $tag = if ($cl -match 'assetIndex|bootstraplauncher|NeoForgeDev') { 'CLIENT?' } elseif ($cl -match 'GradleDaemon') { 'daemon' } else { 'other' }
    Write-Output ("pid=" + $p.ProcessId + " " + $tag + " len=" + $cl.Length)
    if ($tag -eq 'CLIENT?') {
        Write-Output ("  " + $cl.Substring(0, [Math]::Min(160, $cl.Length)))
        if ($Kill) {
            Stop-Process -Id $p.ProcessId -Force
            Write-Output "  killed"
        }
    }
}
