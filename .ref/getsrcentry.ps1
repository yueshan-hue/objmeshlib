# Pulls a single .java file out of the NeoForge-decompiled MC sources jar so we can
# read the real implementation instead of guessing at API semantics.
param([string]$Class = 'BufferBuilder.java', [string]$Out)
$ErrorActionPreference = 'Continue'
$jars = Get-ChildItem -LiteralPath 'E:\gh2\caches\neoformruntime\intermediate_results' -Recurse -Filter '*sources*.jar' |
    Sort-Object Length -Descending
if (-not $jars) { Write-Output 'NO_SOURCES_JAR'; exit 1 }
$jar = $jars[0].FullName
Write-Output "jar = $jar ($([int]($jars[0].Length/1MB)) MB)"
Add-Type -AssemblyName System.IO.Compression.FileSystem
$zip = [IO.Compression.ZipFile]::OpenRead($jar)
$hit = $zip.Entries | Where-Object { $_.Name -eq $Class } | Select-Object -First 1
if (-not $hit) {
    Write-Output "NOT_FOUND=$Class"
    $zip.Entries | Where-Object { $_.Name -like '*Buffer*' } | Select-Object -First 15 -ExpandProperty FullName
} else {
    Write-Output "entry = $($hit.FullName)"
    if ($Out) {
        $sr = New-Object IO.StreamReader ($hit.Open())
        $text = $sr.ReadToEnd()
        $sr.Close()
        [IO.File]::WriteAllText($Out, $text, (New-Object Text.UTF8Encoding $true))
        Write-Output "saved $Out ($($text.Length) chars)"
    }
}
$zip.Dispose()
