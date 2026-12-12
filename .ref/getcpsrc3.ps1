$ErrorActionPreference = 'SilentlyContinue'
$root = (Get-Location).Path
$twin = Get-ChildItem -LiteralPath 'E:\' -Directory | Where-Object { $_.Name -like '1.21.1obj*' -and $_.FullName -ne $root } | Select-Object -First 1
$mc = Join-Path $twin.FullName '.ref\mc'
$dst = Join-Path $root '.ref\mc'
$names = @('BufferUploader.java', 'PoseStack.java', 'RenderSystem.java', 'MeshData.java', 'VirtualBuffer.java', 'VertexBuffer.java')
$found = Get-ChildItem -LiteralPath $mc -Recurse -File | Where-Object { $names -contains $_.Name }
foreach ($f in $found) {
  $rel = $f.FullName.Substring($mc.Length).TrimStart('\')
  Write-Output "SRC=$rel"
  $target = Join-Path $dst ($f.Name)
  Copy-Item -LiteralPath $f.FullName -Destination $target -Force
  Write-Output "COPIED=$($f.Name) $($f.Length)"
}
