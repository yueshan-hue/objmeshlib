# Lists zip entries matching a pattern so texture/shader paths can be confirmed without
# extracting anything. Vanilla textures live inside the merged client-resources artifact.
param(
    [string]$Jar = 'E:\objdev\build\moddev\artifacts\neoforge-21.1.265-client-extra-aka-minecraft-resources.jar',
    [string]$Pat = 'textures/misc/'
)
Add-Type -AssemblyName System.IO.Compression.FileSystem
$zip = [IO.Compression.ZipFile]::OpenRead($Jar)
foreach ($e in $zip.Entries) {
    if ($e.FullName -like "*$Pat*") {
        Write-Output "$($e.FullName)  $($e.Length)"
    }
}
$zip.Dispose()
