# ripgrep skips .ref (gitignored) even when given an explicit file path, so the
# decompiled vanilla sources have to be searched with Select-String instead.
param(
    [string]$File = 'E:\objdev\.ref\mc\RenderType.java',
    [string]$Pat = 'LightmapTextureStateShard',
    [int]$Ctx = 6
)
$m = Select-String -Path $File -Pattern $Pat
foreach ($hit in $m) {
    Write-Output ("--- line " + $hit.LineNumber)
    Get-Content $File | Select-Object -Skip ([Math]::Max(0, $hit.LineNumber - 1 - $Ctx)) -First (2 * $Ctx + 1) |
        ForEach-Object { Write-Output $_ }
}
Write-Output ("hits: " + @($m).Count)
