$ErrorActionPreference = 'Stop'
$src = 'E:\未上色的模型\终末地武器\单手剑\热熔切割器\wpn_sword_0012.png'
$dst = Join-Path $PWD '.ref\tmp\wpn_tex.png'
$src2 = 'E:\未上色的模型\终末地武器\单手剑\热熔切割器\preview.png'
$dst2 = Join-Path $PWD '.ref\tmp\wpn_preview.png'
New-Item -ItemType Directory -Force -Path (Join-Path $PWD '.ref\tmp') | Out-Null
Copy-Item -LiteralPath $src -Destination $dst -Force
Copy-Item -LiteralPath $src2 -Destination $dst2 -Force
Write-Host ('copied: ' + (Test-Path $dst) + ' / ' + (Test-Path $dst2))
