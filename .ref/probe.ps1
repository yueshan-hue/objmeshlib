# Compile + run the headless bbmodel probe. ASCII-only literals; the sample path comes in as an argument.
param(
  [Parameter(Mandatory = $true, Position = 0)]
  [string] $File,
  [Parameter(Position = 1, ValueFromRemainingArguments = $true)]
  [string[]] $Opts = @()
)

$cpFile = 'E:\objdev\.ref\tmp\cp.txt'
$out = 'E:\objdev\.ref\tmp\probe'
$src = 'E:\objdev\.ref\probe\BbProbe.java'
New-Item -ItemType Directory -Force -Path $out | Out-Null

$cp = ([System.IO.File]::ReadAllText($cpFile, [System.Text.Encoding]::UTF8)).Trim()
$nonAscii = ($cp.ToCharArray() | Where-Object { [int]$_ -gt 127 }).Count
Write-Output ('classpath chars=' + $cp.Length + ' nonAscii=' + $nonAscii)

$argfile = 'E:\objdev\.ref\tmp\probe-javac.txt'
$lines = @(
  '-encoding UTF-8',
  '-proc:none',
  ('-d "' + $out.Replace('\', '/') + '"'),
  ('-cp "' + $cp.Replace('\', '/') + '"'),
  ('"' + $src.Replace('\', '/') + '"')
)
[System.IO.File]::WriteAllLines($argfile, $lines, (New-Object System.Text.UTF8Encoding($false)))

& 'E:\jdk21\bin\javac.exe' ('@' + $argfile)
if ($LASTEXITCODE -ne 0) { Write-Output 'JAVAC FAILED'; exit 1 }
Write-Output 'javac ok'

$env:JAVA_TOOL_OPTIONS = ''
$log = 'E:\objdev\.ref\tmp\probe-last.txt'
$report = @(& 'E:\jdk21\bin\java.exe' '-Dstdout.encoding=UTF-8' '-Dfile.encoding=UTF-8' '-cp' ($out + ';' + $cp) 'BbProbe' $File @Opts 2>&1)
$report | ForEach-Object { Write-Output $_ }
[System.IO.File]::WriteAllLines($log, $report, (New-Object System.Text.UTF8Encoding($true)))
exit $LASTEXITCODE
