$ErrorActionPreference = 'Continue'
$root = (Get-Location).Path

function Slice([string]$text, [string]$marker, [int]$len) {
  $i = $text.IndexOf($marker)
  if ($i -lt 0) { return "<missing: $marker>" }
  $end = [Math]::Min($text.Length, $i + $len)
  return $text.Substring($i, $end - $i)
}

$dir = Get-ChildItem -LiteralPath 'E:\' -Directory | Where-Object { $_.Name -like '*未上色的*' } | Select-Object -First 1
$base = $dir.FullName
Write-Output "BASE_OK"

$files = Get-ChildItem -LiteralPath $base -Recurse -File -Filter '*.bbmodel' -ErrorAction SilentlyContinue
Write-Output "FILES=$($files.Count)"

# 找一个 groups 非空 + 有 cube 的文件
foreach ($f in $files) {
  $t = [System.IO.File]::ReadAllText($f.FullName)
  $hasGroups = $t -match '"groups":\s*\[\s*\{'
  $hasCube = $t -match '"type":\s*"cube"'
  $hasChildren = $t -match '"children":'
  if ($hasGroups -and $hasChildren) {
    Write-Output "=== PICK(no cube needed) $($f.Name) len=$($t.Length)"
  }
  if ($hasGroups -and $hasCube -and $hasChildren) {
    Write-Output "=== PICK(best) file=$($f.Name) size=$($t.Length)"
    Write-Output ('TOPKEYS: ' + (($t | Select-String -Pattern '"([a-z_]+)":' -AllMatches).Matches | ForEach-Object { $_.Groups[1].Value } | Select-Object -First 40) -join ',')
    Write-Output '--- outliner ---'
    Write-Output (Slice $t '"outliner":' 1400)
    Write-Output '--- groups ---'
    Write-Output (Slice $t '"groups":' 1400)
    Write-Output '--- cube element ---'
    Write-Output (Slice $t '"type":"cube"' 700)
    Write-Output '--- textures ---'
    Write-Output (Slice $t '"textures":' 900)
    Write-Output '--- bones ---'
    Write-Output (Slice $t '"bones":' 500)
    break
  }
}
