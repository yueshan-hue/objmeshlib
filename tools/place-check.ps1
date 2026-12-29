# place-check.ps1 - drive the offline PlacementStore round-trip probe (tools/src/.../PlacementStoreChecks.java).
# ASCII-ONLY SOURCE: PowerShell 5.1 reads .ps1 as ANSI.
#
# Why reuse tools/out/mcp-args.txt: objtools.ps1 is the only place that knows how the
# ModDevGradle classpath is assembled (MC artifact jars + build/classes/java/main + the
# annotations jar, all re-based onto the ASCII junction). Rebuilding that by hand is what
# broke the earlier javac quick loop, so this script only swaps the main class.
$ErrorActionPreference = 'Stop'

$repo = 'E:\objdev'
$tools = Join-Path $repo 'tools'
$out = Join-Path $tools 'out'
$log = Join-Path $out 'last-placement-check.log'

& (Join-Path $tools 'objtools.ps1') prepare
if ($LASTEXITCODE -ne 0) { Write-Output ('err> prepare exit=' + $LASTEXITCODE); exit 2 }

$java = (Get-Content -LiteralPath (Join-Path $out 'mcp-java.txt') -Raw).Trim()
$lines = [System.IO.File]::ReadAllLines((Join-Path $out 'mcp-args.txt'))
$argfileLines = New-Object System.Collections.Generic.List[string]
$swapped = $false
foreach ($line in $lines) {
    if ($line -match 'net\.objmeshlib\.tools\.ToolsMain') {
        $argfileLines.Add('"net.objmeshlib.internal.client.preview.PlacementStoreChecks"')
        $swapped = $true
        continue
    }
    # Everything after the main class belongs to the old launch (the literal "mcp").
    if ($swapped) { continue }
    $argfileLines.Add($line)
}
if (-not $swapped) { Write-Output 'err> ToolsMain line missing from mcp-args.txt'; exit 2 }
$argfileLines.Add('"E:/objdev/tools/out/placement-check"')

$argfile = Join-Path $out 'placement-args.txt'
[System.IO.File]::WriteAllLines($argfile, $argfileLines, [System.Text.Encoding]::ASCII)

$proc = Start-Process -FilePath $java -ArgumentList ('@' + $argfile) -NoNewWindow -Wait -PassThru `
    -RedirectStandardOutput $log -RedirectStandardError ($log + '.err')
Write-Output ('exit=' + $proc.ExitCode + ' log=' + $log)
exit $proc.ExitCode
