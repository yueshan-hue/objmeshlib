$ErrorActionPreference = 'Stop'
$src = $null
Get-ChildItem -LiteralPath 'D:\HMCL-3.5.8' -Recurse -Depth 6 -Filter 'javac.exe' -File | ForEach-Object {
  $h = Split-Path -Parent (Split-Path -Parent $_.FullName)
  if (-not $src) { $src = $h }
}
"source: $src"
$dst = 'E:\jdk21'
if (Test-Path -LiteralPath (Join-Path $dst 'bin\javac.exe')) {
  "already copied"
} else {
  # robocopy takes raw Win32 paths, so brackets in the source are fine
  & robocopy $src $dst /E /NFL /NDL /NJH /NJS /NP | Out-Null
  "robocopy exit=$LASTEXITCODE (0-7 = ok)"
}
& "$dst\bin\javac.exe" -version
& "$dst\bin\java.exe" -version
$here = Split-Path -Parent $MyInvocation.MyCommand.Path
$tmp = Join-Path $here 'tmp'
Set-Content -LiteralPath (Join-Path $tmp 'H.java') -Value 'public class H {}' -Encoding ASCII
& "$dst\bin\javac.exe" -J-Duser.language=en --release 21 -d $tmp (Join-Path $tmp 'H.java')
"release21 exit=$LASTEXITCODE"
