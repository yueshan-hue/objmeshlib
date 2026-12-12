$ErrorActionPreference = 'SilentlyContinue'

"=== D:\ root (JAVA_HOME) ==="
Get-ChildItem 'D:\' | ForEach-Object { "{0,12}  {1}" -f $_.Length, $_.Name }

"`n=== key files ==="
foreach ($f in 'D:\release','D:\lib\modules','D:\lib\ct.sym','D:\conf\security\java.security','D:\bin\java.exe','D:\include\jni.h') {
  if (Test-Path $f) { "{0,-42} {1,12}" -f $f, (Get-Item $f).Length } else { "{0,-42} MISSING" -f $f }
}

"`n=== D:\release content ==="
Get-Content 'D:\release'

"`n=== ct.sym zip entries (first 20) ==="
Add-Type -AssemblyName System.IO.Compression.FileSystem
try {
  $z = [System.IO.Compression.ZipFile]::OpenRead('D:\lib\ct.sym')
  "entry count = {0}" -f $z.Entries.Count
  $z.Entries | Select-Object -First 20 | ForEach-Object { "  " + $_.FullName }
  "`n--- entries mentioning /21/ ---"
  ($z.Entries | Where-Object { $_.FullName -match '/21/' } | Select-Object -First 8 | ForEach-Object { "  " + $_.FullName })
  "count /21/ = " + ($z.Entries | Where-Object { $_.FullName -match '/21/' }).Count
  $z.Dispose()
} catch { "ZIP OPEN FAILED: " + $_.Exception.Message }

"`n=== javac --release 21 (english stderr) ==="
$tmp = Join-Path $PSScriptRoot 'tmp'
New-Item -ItemType Directory -Path $tmp | Out-Null
Set-Content -Path (Join-Path $tmp 'H.java') -Value 'public class H {}' -Encoding ASCII
$out = & 'D:\bin\javac.exe' -J-Duser.language=en --release 21 -d $tmp (Join-Path $tmp 'H.java') 2>&1 | Out-String
"exit=$LASTEXITCODE"
$out

"`n=== javac --help | release related ==="
& 'D:\bin\javac.exe' -J-Duser.language=en --release 99 -d $tmp (Join-Path $tmp 'H.java') 2>&1 | Out-String

"`n=== B:\ and other roots ==="
foreach ($r in 'B:\','C:\','E:\','D:\') {
  "--- $r ---"
  Get-ChildItem $r -Directory | Select-Object -First 30 | ForEach-Object { "  " + $_.Name }
}
