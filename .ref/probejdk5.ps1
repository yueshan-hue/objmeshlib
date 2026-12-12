$ErrorActionPreference = 'SilentlyContinue'
Add-Type -AssemblyName System.IO.Compression.FileSystem
$here = Split-Path -Parent $MyInvocation.MyCommand.Path
$tmp = Join-Path $here 'tmp'
New-Item -ItemType Directory -Path $tmp | Out-Null
Set-Content -LiteralPath (Join-Path $tmp 'H.java') -Value 'public class H {}' -Encoding ASCII

# enumerate javac.exe without typing any non-ASCII literal
$javacs = New-Object System.Collections.Generic.List[object]
$scan = @(
  (Join-Path $env:USERPROFILE 'Desktop'),
  (Join-Path $env:USERPROFILE 'MSL'),
  (Join-Path $env:USERPROFILE '.gradle\jdks'),
  'D:\HMCL-3.5.8'
)
foreach ($s in $scan) {
  if (-not (Test-Path -LiteralPath $s)) { continue }
  Get-ChildItem -LiteralPath $s -Recurse -Depth 6 -Filter 'javac.exe' -File | ForEach-Object { $javacs.Add($_) }
}

foreach ($f in $javacs) {
  $home2 = Split-Path -Parent (Split-Path -Parent $f.FullName)
  "`n=== $home2 ==="
  & $f.FullName -version
  $ct = Join-Path $home2 'lib\ct.sym'
  if (Test-Path -LiteralPath $ct) {
    "  ct.sym size=$((Get-Item -LiteralPath $ct).Length)"
    $z = [System.IO.Compression.ZipFile]::OpenRead($ct)
    $pre = ($z.Entries | ForEach-Object { ($_.FullName -split ' ')[0] } | ForEach-Object { ($_ -split '/')[0] } | Sort-Object -Unique) -join ' '
    "  prefixes: $pre"
    $z.Dispose()
  } else { "  NO ct.sym" }
  $errf = Join-Path $tmp 'e.txt'
  $p = Start-Process -FilePath $f.FullName -ArgumentList @('-J-Duser.language=en','--release','21','-d',$tmp,(Join-Path $tmp 'H.java')) -NoNewWindow -Wait -PassThru -RedirectStandardError $errf -RedirectStandardOutput (Join-Path $tmp 'o.txt')
  "  --release 21 exit=$($p.ExitCode)"
  Get-Content -LiteralPath $errf | Select-Object -First 1
}
