$ErrorActionPreference = 'Stop'
$jar = 'E:\gh2\caches\neoformruntime\intermediate_results\sourcesAndCompiledWithNeoForge_5a41f568c25f6ca76da4fc810e1aaa02654a9284_output.jar'
$out = Join-Path $PSScriptRoot 'srcjar'
Add-Type -AssemblyName System.IO.Compression.FileSystem
$zip = [System.IO.Compression.ZipFile]::OpenRead($jar)
$want = @(
  'net/minecraft/client/gui/Gui.java',
  'net/minecraft/client/gui/components/ChatComponent.java',
  'net/minecraft/client/gui/components/AbstractWidget.java',
  'net/minecraft/client/gui/Font.java'
)
foreach ($e in $zip.Entries) {
  if ($want -contains $e.FullName) {
    $dest = Join-Path $out ([System.IO.Path]::GetFileName($e.FullName))
    [System.IO.Compression.ZipFileExtensions]::ExtractToFile($e, $dest, $true)
    Write-Output ("extracted " + $e.FullName)
  }
}
$zip.Dispose()
