param([string]$Jar = 'E:\objdev\build\libs\objmeshlib-1.2.0.jar')
Add-Type -AssemblyName System.IO.Compression.FileSystem
$zip = [System.IO.Compression.ZipFile]::OpenRead($Jar)
Write-Output ("entries=" + $zip.Entries.Count)
$assets = $zip.Entries | Where-Object { $_.FullName -like 'assets/*' }
Write-Output '--- assets ---'
foreach ($a in $assets) { Write-Output ("  " + $a.FullName + "  " + $a.Length) }
Write-Output '--- non-class, non-asset top-level ---'
foreach ($e in $zip.Entries) {
    if ($e.FullName -notlike '*.class' -and $e.FullName -notlike 'assets/*') {
        Write-Output ("  " + $e.FullName)
    }
}
Write-Output '--- packages with class count ---'
$zip.Entries | Where-Object { $_.FullName -like '*.class' } | ForEach-Object {
    $d = $_.FullName; $i = $d.LastIndexOf('/'); if ($i -gt 0) { $d.Substring(0, $i) } else { '(root)' }
} | Group-Object | Sort-Object Name | ForEach-Object { Write-Output ("  {0,-52} {1}" -f $_.Name, $_.Count) }
$zip.Dispose()
