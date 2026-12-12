param([string]$File, [int]$Len = 1400)
$ErrorActionPreference = 'Continue'
$txt = [System.IO.File]::ReadAllText($File)
"FILE: $File  chars=$($txt.Length)"
foreach ($needle in @('"type": "mesh"', '"type":"mesh"', '"type": "cube"', '"type":"cube"')) {
  $idx = $txt.IndexOf($needle)
  "needle [$needle] -> $idx"
  if ($idx -gt 0) {
    $start = [Math]::Max(0, $idx - 400)
    $end = [Math]::Min($txt.Length, $idx + $Len)
    '--- context ---'
    $txt.Substring($start, $end - $start)
    '--- end ---'
    break
  }
}
$j = Get-Content -LiteralPath $File -Raw -Encoding UTF8 | ConvertFrom-Json
"`ntop keys: " + (($j.PSObject.Properties.Name) -join ', ')
"meta=$($j.meta.model_format)/v$($j.meta.format_version) resolution=$($j.resolution.width)x$($j.resolution.height)"
if ($j.groups) { "groups=" + @($j.groups).Count } else { "groups=0" }
if ($j.textures) { $t = @($j.textures)[0]; "tex0 name=$($t.name) ns='$($t.namespace)' folder='$($t.folder)' path='$($t.path)' internal=$($t.internal) saved=$($t.saved) w=$($t.width) h=$($t.height)" }
