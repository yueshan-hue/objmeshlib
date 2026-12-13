$key = 'HKCU:\Software\Microsoft\DirectX\UserGpuPreferences'
if (-not (Test-Path $key)) {
    New-Item -Path $key -Force | Out-Null
}
foreach ($exe in @('E:\jdk21\bin\java.exe', 'E:\jdk21\bin\javaw.exe')) {
    New-ItemProperty -Path $key -Name $exe -Value 'GpuPreference=2;' -Force | Out-Null
    'set: ' + $exe + ' = GpuPreference=2;'
}
'--- verify ---'
foreach ($exe in @('E:\jdk21\bin\java.exe', 'E:\jdk21\bin\javaw.exe')) {
    $v = (Get-Item $key).GetValue($exe)
    '{0} -> {1}' -f $exe, $v
}
