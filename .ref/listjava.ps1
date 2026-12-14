$ps = Get-CimInstance Win32_Process -Filter "Name='java.exe' or Name='javaw.exe'"
foreach ($p in $ps) {
    $cl = $p.CommandLine
    if ($cl) {
        $short = $cl.Substring(0, [Math]::Min(180, $cl.Length))
        "{0}  {1}  {2}" -f $p.ProcessId, $p.Name, $short
    } else {
        "{0}  {1}  (no cmdline)" -f $p.ProcessId, $p.Name
    }
}
