# Compile + run the headless bbmodel ANIMATION probe. ASCII-only literals.
param(
  [Parameter(Mandatory = $true, Position = 0)]
  [string] $File,
  [Parameter(Position = 1)]
  [string] $Clip = '',
  [Parameter(Position = 2)]
  [string] $Times = '0,0.5,1',
  [Parameter(Position = 3)]
  [string] $Extra = ''
)

$cpFile = 'E:\objdev\.ref\tmp\cp.txt'
$out = 'E:\objdev\.ref\tmp\probe'
$src = 'E:\objdev\.ref\probe\AnimProbe.java'
New-Item -ItemType Directory -Force -Path $out | Out-Null

$cp = ([System.IO.File]::ReadAllText($cpFile, [System.Text.Encoding]::UTF8)).Trim()

$argfile = 'E:\objdev\.ref\tmp\aprobe-javac.txt'
$lines = @(
  '-encoding UTF-8',
  '-proc:none',
  ('-d "' + $out.Replace('\', '/') + '"'),
  ('-cp "' + $cp.Replace('\', '/') + '"'),
  ('"' + $src.Replace('\', '/') + '"')
)
[System.IO.File]::WriteAllLines($argfile, $lines, (New-Object System.Text.UTF8Encoding($false)))

& 'E:\jdk21\bin\javac.exe' ('@' + $argfile) 2>&1 | ForEach-Object { "$_" }
if ($LASTEXITCODE -ne 0) { Write-Output 'JAVAC FAILED'; exit 1 }
Write-Output 'javac ok'

$env:JAVA_TOOL_OPTIONS = ''
$log = 'E:\objdev\.ref\tmp\aprobe-last.txt'
$errFile = 'E:\objdev\.ref\tmp\aprobe-err.txt'
$fullCp = 'E:\objdev\.ref\tmp\probe;' + $cp
$jargs = @('-cp', ('"' + $fullCp + '"'), 'AnimProbe', ('"' + $File + '"'), ('"' + $Clip + '"'), ('"' + $Times + '"'))
if ($Extra) { $jargs += ('"' + $Extra + '"') }
$psi = Start-Process -FilePath 'E:\jdk21\bin\java.exe' -ArgumentList $jargs -NoNewWindow -Wait -PassThru `
  -RedirectStandardOutput $log -RedirectStandardError $errFile
Get-Content $log -Encoding UTF8
Get-Content $errFile -Encoding UTF8
exit $psi.ExitCode
