$ErrorActionPreference = 'SilentlyContinue'
$root = (Get-Location).Path
$twin = Get-ChildItem -LiteralPath 'E:\' -Directory | Where-Object { $_.Name -like '1.21.1obj*' -and $_.FullName -ne $root } | Select-Object -First 1
$mc = Join-Path $twin.FullName '.ref\mc'
$dst = Join-Path $root '.ref\mc'
New-Item -ItemType Directory -Path $dst -Force | Out-Null
$names = @('RenderType.java', 'MultiBufferSource.java', 'ShaderInstance.java', 'Camera.java', 'GameRenderer.java', 'DebugRenderers.java', 'EntityRenderDispatcher.java', 'VertexConsumer.java')
$found = Get-ChildItem -LiteralPath $mc -Recurse -File | Where-Object { $names -contains $_.Name }
foreach ($f in $found) {
  Copy-Item -LiteralPath $f.FullName -Destination (Join-Path $dst $f.Name) -Force
  Write-Output "COPIED=$($f.Name) $($f.Length)"
}
