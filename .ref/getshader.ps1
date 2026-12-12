# Locates the vanilla client jar and dumps the entity cutout shader sources, so the
# alpha-discard rule can be read directly instead of guessed. Shader JSON/GLSL live in
# the assets jar (not the sources jar), hence a separate helper from getsrcentry.ps1.
param([string]$Root = 'E:\objdev\build\moddev\artifacts', [string]$Out = 'E:\objdev\.ref\mc')
Add-Type -AssemblyName System.IO.Compression.FileSystem
$pat = 'shaders/core/rendertype_entity'
$jars = Get-ChildItem -Path $Root -Recurse -Filter '*.jar' -ErrorAction SilentlyContinue |
    Where-Object { $_.Length -gt 1000000 }
foreach ($j in $jars) {
    try { $zip = [IO.Compression.ZipFile]::OpenRead($j.FullName) } catch { continue }
    $hits = @($zip.Entries | Where-Object { $_.FullName -like "*$pat*" })
    if ($hits.Count -gt 0) {
        Write-Output "jar $($j.FullName)  hits=$($hits.Count)"
        foreach ($e in $hits) {
            $dest = Join-Path $Out ([IO.Path]::GetFileName($e.FullName))
            [IO.Compression.ZipFileExtensions]::ExtractToFile($e, $dest, $true)
            Write-Output "  extracted $($e.FullName) -> $dest"
        }
    }
    $zip.Dispose()
}
