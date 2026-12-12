$ErrorActionPreference = 'SilentlyContinue'
$env:JAVA_TOOL_OPTIONS = ''

$roots = @(
  'C:\Program Files\Java',
  'C:\Program Files\Eclipse Adoptium',
  'C:\Program Files\BellSoft',
  'C:\Program Files\Zulu',
  'C:\Program Files\Microsoft',
  'C:\Program Files\Amazon Corretto',
  'C:\Program Files\Android',
  'D:\',
  'C:\Users\' + $env:USERNAME + '\.gradle\jdks',
  'C:\Users\' + $env:USERNAME + '\.jdks'
)

$jdkHomes = New-Object System.Collections.Generic.List[string]
foreach ($r in $roots) {
  if (-not (Test-Path $r)) { continue }
  if (Test-Path (Join-Path $r 'bin\javac.exe')) { $jdkHomes.Add($r) }
  Get-ChildItem -Path $r -Directory | ForEach-Object {
    if (Test-Path (Join-Path $_.FullName 'bin\javac.exe')) { $jdkHomes.Add($_.FullName) }
  }
}

"=== candidate JDKs ==="
$jdkHomes | Sort-Object -Unique | ForEach-Object { $_ }

"`n=== per-jdk probe ==="
foreach ($j in ($jdkHomes | Sort-Object -Unique)) {
  $javac = Join-Path $j 'bin\javac.exe'
  $ver = & $javac -version 2>&1 | Out-String
  $ver = $ver.Trim()
  $ctsym = Join-Path $j 'lib\ct.sym'
  if (Test-Path $ctsym) {
    $len = (Get-Item $ctsym).Length
    $b = [System.IO.File]::ReadAllBytes($ctsym)[0..3]
    $magic = ($b | ForEach-Object { $_.ToString('x2') }) -join ' '
    $ctinfo = "$len bytes / magic $magic"
  } else {
    $ctinfo = 'NO ct.sym'
  }
  $tmp = Join-Path $PSScriptRoot ('tmp\p' + [Guid]::NewGuid().ToString('N').Substring(0,8))
  New-Item -ItemType Directory -Path $tmp | Out-Null
  Set-Content -Path (Join-Path $tmp 'H.java') -Value 'public class H { public static void main(String[] a){ System.out.println(H.class.getName()); } }' -Encoding ASCII
  & $javac --release 21 -d $tmp (Join-Path $tmp 'H.java') 2>&1 | Out-Null
  $rel21 = if ($LASTEXITCODE -eq 0) { 'OK' } else { 'FAIL' }
  Remove-Item -Recurse -Force $tmp
  "{0,-70} | {1,-22} | --release21={2,-4} | {3}" -f $j, $ver, $rel21, $ctinfo
}

"`n=== env ==="
"JAVA_HOME = $env:JAVA_HOME"
"PATH java entries:"
($env:PATH -split ';') | Where-Object { $_ -match 'java|jdk|jre|bin$' } | Select-Object -First 12
