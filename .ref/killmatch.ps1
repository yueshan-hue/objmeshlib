param([string] $Match = 'aaa')
$ps = Get-CimInstance Win32_Process -Filter "Name='java.exe' or Name='javaw.exe'"
foreach ($p in $ps) {
    $cl = $p.CommandLine
    if ($cl -and $cl -like ('*' + $Match + '*') -and ($cl -like '*RunMain*' -or $cl -like '*net.minecraft.client*' -or $cl -like '*GradleWrapperMain*' -or $cl -like '*gradle-wrapper*')) {
        Stop-Process -Id $p.ProcessId -Force
        'killed ' + $p.ProcessId
    }
}
'scan done'
