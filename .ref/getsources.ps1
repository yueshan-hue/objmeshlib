# Extracts a handful of MC/NeoForge source files out of the local deobfuscated
# sources jars so API signatures can be read verbatim instead of guessed.
# Paths are derived at runtime (no literal non-ASCII in this script) because
# PowerShell 5.1 reads .ps1 as ANSI and mangles CJK literals.
param(
    [string[]]$Names = @('NativeImage.java', 'SimpleTexture.java', 'TextureManager.java', 'AbstractTexture.java')
)
$root = $PSScriptRoot | Split-Path -Parent
$outDir = Join-Path $PSScriptRoot 'mc'
if (-not (Test-Path $outDir)) { New-Item -ItemType Directory -Path $outDir -Force | Out-Null }

$jars = @()
$jars += Get-ChildItem -File (Join-Path $root 'build\moddev\artifacts') -Filter '*-sources.jar' -ErrorAction SilentlyContinue
$jars += Get-ChildItem -Recurse -File "$env:USERPROFILE\.gradle\caches\neoformruntime\intermediate_results" -Filter 'sourcesAndCompiledWithNeoForge*_output.jar' -ErrorAction SilentlyContinue |
    Sort-Object LastWriteTime -Descending | Select-Object -First 2
Add-Type -AssemblyName System.IO.Compression.FileSystem
foreach ($jar in $jars) {
    $zip = [System.IO.Compression.ZipFile]::OpenRead($jar.FullName)
    try {
        foreach ($name in $Names) {
            $entry = $zip.Entries | Where-Object { $_.Name -eq $name } | Select-Object -First 1
            if ($null -eq $entry) { continue }
            $dest = Join-Path $outDir $name
            if (Test-Path $dest) { Write-Output ("skip  " + $name + " (already present)"); continue }
            [System.IO.Compression.ZipFileExtensions]::ExtractToFile($entry, $dest, $true)
            Write-Output ("ok    " + $name + "  <-  " + $entry.FullName + "  (" + [math]::Round($entry.Length / 1KB, 1) + "KB)")
        }
    } finally {
        $zip.Dispose()
    }
}
