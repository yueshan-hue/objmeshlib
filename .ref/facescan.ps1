param([string]$Root = 'E:\未上色的模型')
$files = Get-ChildItem -Path $Root -Recurse -Include *.bbmodel -ErrorAction SilentlyContinue
$n = 0; $faceRot = 0; $rotVals = @{}; $uvAlign = 0
foreach ($f in $files) {
  $n++
  try { $t = Get-Content -Raw -LiteralPath $f.FullName } catch { continue }
  foreach ($m in [regex]::Matches($t, '"rotation":\s*(\d+)\s*,\s*"texture"')) {
    $faceRot++
    $v = $m.Groups[1].Value
    if ($rotVals.ContainsKey($v)) { $rotVals[$v]++ } else { $rotVals[$v] = 1 }
  }
}
Write-Output ("bbmodel files=" + $n + " face-rotation-occurrences=" + $faceRot)
Write-Output ("values: " + (($rotVals.GetEnumerator() | ForEach-Object { "$($_.Key)x$($_.Value)" }) -join ' '))
