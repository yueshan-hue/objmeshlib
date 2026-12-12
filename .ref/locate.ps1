$ErrorActionPreference = 'SilentlyContinue'
# 不写中文字面量，避免 PS 5.1 按 GBK 读取脚本导致路径乱码
$root = (Get-Location).Path
Write-Output "ROOT=$root"

# 1) 从 neoforge sources jar 里取 RenderLevelStageEvent.java
$src = Join-Path $root 'build\moddev\artifacts\neoforge-21.1.265-sources.jar'
$out = Join-Path $root '.ref\srcjar'
if (Test-Path -LiteralPath $out) { Remove-Item -LiteralPath $out -Recurse -Force }
New-Item -ItemType Directory -Path $out -Force | Out-Null
Add-Type -AssemblyName System.IO.Compression.FileSystem
$zip = [System.IO.Compression.ZipFile]::OpenRead($src)
Write-Output "SOURCE_ENTRIES=$($zip.Entries.Count)"
$want = @(
  'net/neoforged/neoforge/client/event/RenderLevelStageEvent.java',
  'net/neoforged/neoforge/client/event/RenderGuiEvent.java',
  'net/neoforged/neoforge/event/RegisterCommandsEvent.java',
  'net/neoforged/neoforge/client/gui/GuiGraphics.java'
)
foreach ($e in $zip.Entries) {
  if ($want -contains $e.FullName) {
    $dest = Join-Path $out ([System.IO.Path]::GetFileName($e.FullName))
    [System.IO.Compression.ZipFileExtensions]::ExtractToFile($e, $dest, $true)
    Write-Output "EXTRACTED=$dest"
  }
}
$zip.Dispose()

# 2) 找 Minecraft 源码（LevelRenderer / Minecraft / RenderBuffers）
$candidates = @(
  (Join-Path $root 'build\moddev\sources'),
  (Join-Path $root 'build\sources'),
  (Join-Path $HOME '.gradle\caches\modules-2\files-2.1\net.neoforged')
)
foreach ($c in $candidates) {
  if (Test-Path -LiteralPath $c) {
    Write-Output "CHECK=$c"
    Get-ChildItem -LiteralPath $c -Recurse -Depth 3 -Filter '*sources*.jar' | Select-Object -First 20 FullName, Length | Out-String -Width 220
  }
}

# 3) 乱码孪生目录里的 .ref/mc 是否还在
$twin = Get-ChildItem -LiteralPath 'E:\' -Directory | Where-Object { $_.Name -like '1.21.1obj*' -and $_.FullName -ne $root }
foreach ($t in $twin) {
  Write-Output "TWIN=$($t.FullName)"
  Get-ChildItem -LiteralPath $t.FullName -Force -Directory | Select-Object -ExpandProperty Name | Out-String
  $ref = Join-Path $t.FullName '.ref'
  if (Test-Path -LiteralPath $ref) {
    Get-ChildItem -LiteralPath $ref -Force | Select-Object Mode, Length, Name | Out-String -Width 160
  }
}
