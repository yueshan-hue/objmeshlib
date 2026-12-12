$ErrorActionPreference = 'SilentlyContinue'
Add-Type -AssemblyName System.IO.Compression.FileSystem
$tmp = Join-Path $PSScriptRoot 'tmp'
New-Item -ItemType Directory -Path $tmp | Out-Null
Set-Content -Path (Join-Path $tmp 'H.java') -Value 'public class H {}' -Encoding ASCII

$js = @(
  'D:\HMCL-3.5.8\[JAVA21]次元科技10公测\jdk-21',
  'D:\HMCL-3.5.8\[JAVA21]次元科技10公测\[JAVA21]次元科技10公测\.minecraft\jdk-21',
  'C:\Users\' + $env:USERNAME + '\Desktop\zulu17.50.19-ca-jdk17.0.11-win_x64\祖鲁优化java',
  'C:\Users\' + $env:USERNAME + '\MSL\Java17'
)

foreach ($j in $js) {
  "=== $j ==="
  if (-not (Test-Path (Join-Path $j 'bin\javac.exe'))) { "  no javac"; continue }
  & (Join-Path $j 'bin\javac.exe') -version
  $ct = Join-Path $j 'lib\ct.sym'
  if (Test-Path $ct) {
    $z = [System.IO.Compression.ZipFile]::OpenRead($ct)
    $pre = ($z.Entries | ForEach-Object { ($_.FullName -split '/')[0] } | Sort-Object -Unique) -join ' '
    "  ct.sym entries={0} meta-index={1}" -f $z.Entries.Count, [bool]($z.Entries | Where-Object { $_.FullName -eq 'meta-index' })
    "  prefixes: $pre"
    $z.Dispose()
  } else { "  NO ct.sym" }
  $errf = Join-Path $tmp 'e.txt'
  $p = Start-Process -FilePath (Join-Path $j 'bin\javac.exe') -ArgumentList @('-J-Duser.language=en','--release','21','-d',$tmp,(Join-Path $tmp 'H.java')) -NoNewWindow -Wait -PassThru -RedirectStandardError $errf -RedirectStandardOutput (Join-Path $tmp 'o.txt')
  "  --release 21 exit=$($p.ExitCode)"
  Get-Content $errf | Select-Object -First 2
}
