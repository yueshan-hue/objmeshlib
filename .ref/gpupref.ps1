$key = 'HKCU:\Software\Microsoft\DirectX\UserGpuPreferences'
if (Test-Path $key) {
    $names = (Get-Item $key).GetValueNames()
    foreach ($n in $names) {
        $v = (Get-Item $key).GetValue($n)
        if ($n -like '*java*' -or $n -like '*jdk*') {
            '{0} = {1}' -f $n, $v
        }
    }
    'total entries: ' + $names.Count
} else {
    'no UserGpuPreferences key'
}
'--- GPU per adapter ---'
Get-CimInstance Win32_VideoController | ForEach-Object { $_.Name + ' | PNP: ' + $_.PNPDeviceID }
