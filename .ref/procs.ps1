Get-CimInstance Win32_Process -Filter "Name='java.exe'" | ForEach-Object {
    $cl = $_.CommandLine
    if ($null -ne $cl -and $cl.Length -gt 300) { $cl = $cl.Substring(0, 300) }
    '{0} | start={1} | {2}' -f $_.ProcessId, $_.CreationDate, $cl
    '---'
}
