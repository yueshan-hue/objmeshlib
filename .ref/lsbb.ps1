$ErrorActionPreference = 'SilentlyContinue'
$dir = 'E:\未上色的模型\终末地武器\单手剑\热熔切割器'
Get-ChildItem -Recurse $dir -File | ForEach-Object {
    $rel = $_.FullName.Substring($dir.Length + 1)
    Write-Host ($rel + '  [' + $_.Length + ']')
}
