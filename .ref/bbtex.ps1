# Dumps the textures[] block of a .bbmodel with the base64 payload truncated, so
# the real field names/shapes can be confirmed without flooding the console.
# The model path arrives as a parameter: this script file must stay ASCII-only
# because PowerShell 5.1 reads .ps1 as ANSI and would mangle CJK literals.
param([Parameter(Mandatory = $true)][string]$Path)

$raw = Get-Content -LiteralPath $Path -Raw -Encoding UTF8
$json = $raw | ConvertFrom-Json

Write-Output ("file            : " + $Path)
Write-Output ("bytes           : " + $raw.Length)
Write-Output ("meta.format     : " + $json.meta.model_format + "  v" + $json.meta.format_version)
Write-Output ("resolution      : " + $json.resolution.width + "x" + $json.resolution.height)
Write-Output ("elements        : " + @($json.elements).Count + "   groups: " + @($json.groups).Count + "   outliner: " + @($json.outliner).Count)

$textures = @($json.textures)
Write-Output ("textures        : " + $textures.Count)
$i = 0
foreach ($t in $textures) {
    Write-Output ("--- [" + $i + "] keys: " + (($t.PSObject.Properties.Name | Sort-Object) -join ","))
    foreach ($p in ($t.PSObject.Properties | Sort-Object Name)) {
        $v = $p.Value
        if ($v -is [string] -and $v.Length -gt 70) { $v = $v.Substring(0, 70) + "...(len " + $p.Value.Length + ")" }
        if ($null -eq $v) { $v = "(null)" }
        Write-Output ("      " + $p.Name + " = " + $v)
    }
    $i++
    if ($i -ge 3) { Write-Output "... (only the first 3 shown)"; break }
}
