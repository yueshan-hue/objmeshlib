$ErrorActionPreference = 'Stop'

# Locate a working JDK 21 (D:\ javac has a broken lib/ct.sym -> every --release fails)
$target = $null
Get-ChildItem -LiteralPath 'D:\HMCL-3.5.8' -Recurse -Depth 6 -Filter 'javac.exe' -File | ForEach-Object {
  $h = Split-Path -Parent (Split-Path -Parent $_.FullName)
  if ($h.EndsWith('jdk-21')) { $target = $h }
}
"source jdk: $target"
if (-not $target) { throw 'no jdk-21 found' }

$link = 'E:\jdk21'
if (Test-Path $link) { "junction already exists: $link" } else {
  New-Item -ItemType Junction -Path $link -Target $target | Out-Null
  "junction created: $link -> $target"
}

# sanity check through the ASCII path
& "$link\bin\javac.exe" -version
$here = Split-Path -Parent $MyInvocation.MyCommand.Path
$tmp = Join-Path $here 'tmp'
New-Item -ItemType Directory -Path $tmp | Out-Null
Set-Content -LiteralPath (Join-Path $tmp 'H.java') -Value 'public class H {}' -Encoding ASCII
& "$link\bin\javac.exe" -J-Duser.language=en --release 21 -d $tmp (Join-Path $tmp 'H.java')
"release21 exit=$LASTEXITCODE"
& "$link\bin\java.exe" -version
