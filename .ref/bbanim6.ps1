$ErrorActionPreference = 'SilentlyContinue'
$found = 0
foreach ($f in (Get-ChildItem -Path $env:BBROOT -Filter *.bbmodel -Recurse)) {
  if ($found -ge 3) { break }
  $t = Get-Content -Raw -LiteralPath $f.FullName
  if ($t -notmatch 'catmullrom|bezier') { continue }
  $j = $t | ConvertFrom-Json
  if ($null -eq $j.animations) { continue }
  foreach ($an in $j.animations) {
    $a = $an.animators
    if ($null -eq $a) { continue }
    $shape = if ($a -is [System.Array]) { 'array' } else { 'object' }
    $hasCR = ($a | ConvertTo-Json -Depth 12 -Compress) -match 'catmullrom|bezier'
    if (-not $hasCR) { continue }
    $found++
    Write-Output ('=== ' + $f.FullName)
    Write-Output ('    anim=' + $an.name + ' shape=' + $shape + ' loop=' + $an.loop + ' length=' + $an.length)
    $sample = $null
    if ($shape -eq 'array') { foreach ($x in $a) { if ($x.keyframes) { $sample = $x; break } } }
    else { foreach ($p in $a.PSObject.Properties) { if ($p.Value.keyframes) { $sample = $p.Value; break } } }
    if ($null -eq $sample) { continue }
    $s = $sample | ConvertTo-Json -Depth 12 -Compress
    if ($s.Length -gt 1400) { $s = $s.Substring(0, 1400) }
    Write-Output ('    ' + $s)
    break
  }
}
Write-Output ('found=' + $found)
