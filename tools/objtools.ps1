# objtools.ps1 - compile & run the offline headless asset inspector (tools/).
# ASCII-ONLY SOURCE: Windows PowerShell 5.1 reads .ps1 as ANSI, so any non-ASCII
# literal here would be mojibake. Chinese text lives in the Java sources / README.
#
# Why not gradle: runClient costs tens of seconds; this must be a second-level loop.
# The classpath is assembled from artifacts ModDevGradle already produced, and every
# fallback prints what it looked for, because "which jar provides net.minecraft" is
# the single most common way this harness breaks.
#
# Usage:  tools\objtools.ps1 parse <file> [...]
#         tools\objtools.ps1 audit <dir> [...]
#         tools\objtools.ps1 pair <model> <animation> --bone lid --at 0,0.5,1
#         tools\objtools.ps1 selftest
#         tools\objtools.ps1 mcp        # stdio JSON-RPC server (see mcp-server.cmd)
#         tools\objtools.ps1 prepare    # compile + write the java argfile, then exit
# Exit:   0 = clean, 1 = findings, 2 = usage/environment

param([Parameter(ValueFromRemainingArguments = $true)][string[]]$Rest)

$ErrorActionPreference = 'Stop'

# mcp / prepare must not put anything but protocol traffic (or nothing at all) on stdout,
# so every [ps] line is routed to stderr as soon as those modes are known.
$mode = ''
if ($Rest -and $Rest.Count -gt 0) { $mode = ($Rest[0] -replace '[^A-Za-z0-9]', '') }
$script:Machine = ($mode -eq 'mcp') -or ($mode -eq 'prepare')

function Say([string]$text) {
    if ($script:Machine) { [Console]::Error.WriteLine('[ps] ' + $text) } else { Write-Output ('[ps] ' + $text) }
}

function FirstExisting([string[]]$paths) {
    foreach ($p in $paths) {
        if ($p -and (Test-Path -LiteralPath $p)) { return $p }
    }
    return $null
}

# --- roots ---------------------------------------------------------------
$scriptRoot = Split-Path -Parent $MyInvocation.MyCommand.Path
$repo = Split-Path -Parent $scriptRoot
$repoReal = $repo

# javac reads @argfile with the platform charset, so a workspace path holding CJK
# characters corrupts every entry (it surfaces as "invalid filename" with ?? where the
# Chinese bytes were). E:\objdev is a junction onto this repo, so whenever it exists the
# whole toolchain is driven through it and every byte handed to javac stays ASCII.
$junction = FirstExisting @('E:\objdev')
if ($junction -and (Test-Path -LiteralPath (Join-Path $junction 'build.gradle'))) {
    $repo = $junction
}
if ($repo -match '[^\x20-\x7E]') { Say 'warn> repo path is non-ASCII and no E:\objdev junction; javac may reject the argfile' }
Say ('repo=' + $repo)

# The same trick is needed for the dependency cache: $env:USERPROFILE holds CJK bytes.
$gradleAlias = FirstExisting @('E:\gh2', $env:GRADLE_USER_HOME)
function ToAscii([string]$p) {
    if (-not $p) { return $p }
    # The classpath file was written by gradle with the real (CJK) workspace path, so
    # repo-internal artifacts must be re-based onto the junction as well.
    if ($p.StartsWith($repo, [System.StringComparison]::OrdinalIgnoreCase) -or
        $p.StartsWith($repoReal, [System.StringComparison]::OrdinalIgnoreCase)) {
        $base = if ($p.StartsWith($repo, [System.StringComparison]::OrdinalIgnoreCase)) { $repo } else { $repoReal }
        $candidate = $junction + $p.Substring($base.Length)
        if ($junction -and (Test-Path -LiteralPath $candidate)) { $p = $candidate }
    }
    if ($gradleAlias -and $env:USERPROFILE) {
        $gh = Join-Path $env:USERPROFILE '.gradle'
        if ($p.StartsWith($gh, [System.StringComparison]::OrdinalIgnoreCase)) {
            return $gradleAlias + $p.Substring($gh.Length)
        }
    }
    return $p
}

$srcDir = Join-Path $repo 'tools\src'
$work = Join-Path $repo 'tools\out'
$workClass = Join-Path $work 'classes'
New-Item -ItemType Directory -Force -Path $workClass | Out-Null

# --- jdk -----------------------------------------------------------------
$jdkCandidates = @('E:\jdk21', $env:JAVA_HOME)
$jdk = $null
foreach ($c in $jdkCandidates) {
    if ($c -and (Test-Path -LiteralPath (Join-Path $c 'bin\javac.exe'))) { $jdk = $c; break }
}
if (-not $jdk) {
    $cmd = Get-Command javac.exe -ErrorAction SilentlyContinue
    if ($cmd) { $jdk = Split-Path -Parent (Split-Path -Parent $cmd.Source) }
}
if (-not $jdk) { Say 'err> javac not found (looked at E:\jdk21, JAVA_HOME, PATH)'; exit 2 }
$javac = Join-Path $jdk 'bin\javac.exe'
$java = Join-Path $jdk 'bin\java.exe'
Say ('javac=' + $javac)

# --- classpath -----------------------------------------------------------
$cp = New-Object System.Collections.Generic.List[string]
$cpFile = Join-Path $repo 'build\moddev\clientLegacyClasspath.txt'
$fromFile = 0
if (Test-Path -LiteralPath $cpFile) {
    foreach ($entry in ([System.IO.File]::ReadAllText($cpFile) -split '[;\r\n]+')) {
        $trimmed = ToAscii $entry.Trim()
        if ($trimmed -and (Test-Path -LiteralPath $trimmed)) { $cp.Add($trimmed); $fromFile++ }
    }
    Say ('classpath from clientLegacyClasspath.txt=' + $fromFile)
} else {
    Say 'warn> no build\moddev\clientLegacyClasspath.txt (run the gradle sync once)'
}

# The legacy classpath file only lists third-party libraries. Two more pieces have to be
# appended by hand: the Minecraft+NeoForge classes under build\moddev\artifacts (the
# "-merged" jar carries net.minecraft, the plain neoforge jar carries net.neoforged.fml,
# and the library references FML classes through patched MC code, so both are needed),
# and the library's own compiled classes under build\classes.
$artifactDir = Join-Path $repo 'build\moddev\artifacts'
$artifactJars = @()
if (Test-Path -LiteralPath $artifactDir) {
    $artifactJars = @(Get-ChildItem -LiteralPath $artifactDir -Filter 'neoforge-*.jar' -ErrorAction SilentlyContinue |
        Where-Object { $_.Name -notmatch 'sources|javadoc' } |
        Sort-Object @{ Expression = { if ($_.Name -match 'merged') { 0 } elseif ($_.Name -match 'client-extra') { 2 } else { 1 } }; Descending = $false })
}
if ($artifactJars.Count -eq 0) { Say 'err> no neoforge artifact jar under build\moddev\artifacts'; exit 2 }
foreach ($jar in $artifactJars) {
    $cp.Add((ToAscii $jar.FullName))
    Say ('artifact=' + $jar.Name)
}

$libClasses = Join-Path $repo 'build\classes\java\main'
$libResources = Join-Path $repo 'build\resources\main'
if (Test-Path -LiteralPath $libClasses) {
    $cp.Add($libClasses)
    Say ('lib_classes=' + $libClasses)
} else {
    Say 'err> build\classes\java\main missing; run: gradlew compileJava'
    exit 2
}
if (Test-Path -LiteralPath $libResources) { $cp.Add($libResources) }

# org.jetbrains.annotations is not on the legacy list but our sources import it.
# Paths are built from env vars only: a literal user profile would embed CJK bytes
# in this ASCII-only script and break under PowerShell 5.1's ANSI reading.
$gradleHomes = @($env:GRADLE_USER_HOME, (Join-Path $env:USERPROFILE '.gradle'))
$annotations = $null
foreach ($gh in $gradleHomes) {
    if (-not $gh) { continue }
    $probeRoot = Join-Path $gh 'caches\modules-2\files-2.1\org.jetbrains\annotations'
    if (-not (Test-Path -LiteralPath $probeRoot)) { continue }
    $found = Get-ChildItem -LiteralPath $probeRoot -Recurse -Filter 'annotations-*.jar' -ErrorAction SilentlyContinue |
        Where-Object { $_.Name -notmatch 'sources|javadoc' } | Sort-Object Name -Descending | Select-Object -First 1
    if ($found) { $annotations = $found.FullName; break }
}
if ($annotations) { $cp.Add((ToAscii $annotations)) } else { Say 'warn> org.jetbrains annotations jar not found; compile may fail' }

$stillRaw = @($cp | Where-Object { $_ -match '[^\x20-\x7E]' })
if ($stillRaw.Count -gt 0) {
    Say ('warn> ' + $stillRaw.Count + ' classpath entries are still non-ASCII, first=' + $stillRaw[0])
}
$cpJoined = ($cp -join ';')

# Run a native command keeping both streams as raw bytes. PowerShell 5.1 turns a native
# command's stderr into rendered error records (banner, category, mangled CJK), which destroys
# exactly the diagnostic text this harness exists to produce. Redirect to files and read them
# back with the encoding the child process actually used.
function Invoke-Raw([string]$exe, [string[]]$argv, [string]$outFile, [string]$errFile, [System.Text.Encoding]$encoding) {
    $line = ($argv | ForEach-Object {
        if ($_ -match '[\s"]') { '"' + $_.Replace('"', '\"') + '"' } else { [string]$_ }
    }) -join ' '
    $proc = Start-Process -FilePath $exe -ArgumentList $line -NoNewWindow -Wait -PassThru `
        -RedirectStandardOutput $outFile -RedirectStandardError $errFile
    $out = @()
    $err = @()
    if (Test-Path -LiteralPath $outFile) { $out = @([System.IO.File]::ReadAllLines($outFile, $encoding)) }
    if (Test-Path -LiteralPath $errFile) { $err = @([System.IO.File]::ReadAllLines($errFile, $encoding)) }
    return @{ code = $proc.ExitCode; out = $out; err = $err }
}

# --- compile when stale --------------------------------------------------
$sources = Get-ChildItem -LiteralPath $srcDir -Recurse -Filter '*.java' | ForEach-Object { $_.FullName }
if (-not $sources) { Say ('err> no java sources under ' + $srcDir); exit 2 }
$stamp = Join-Path $work 'compile.stamp'
$needCompile = -not (Test-Path -LiteralPath $stamp)
if (-not $needCompile) {
    $stampTime = (Get-Item -LiteralPath $stamp).LastWriteTime
    foreach ($s in $sources) {
        if ((Get-Item -LiteralPath $s).LastWriteTime -gt $stampTime) { $needCompile = $true; break }
    }
}
if ($needCompile) {
    $argfile = Join-Path $work ('javac-args-' + $PID + '.txt')
    # One pair of capture files per process: Start-Process holds an exclusive handle on them,
    # so a fixed name makes two concurrent runs (an MCP server booting while a shell command
    # compiles) fail with 'being used by another process' instead of compiling twice.
    $javacOut = Join-Path $work ('javac-out-' + $PID + '.log')
    $javacErr = Join-Path $work ('javac-err-' + $PID + '.log')
    $lines = New-Object System.Collections.Generic.List[string]
    $lines.Add('-encoding'); $lines.Add('UTF-8')
    $lines.Add('-nowarn')
    $lines.Add('-d'); $lines.Add(('"' + $workClass.Replace('\', '/') + '"'))
    $lines.Add('-cp'); $lines.Add(('"' + $cpJoined.Replace('\', '/') + '"'))
    foreach ($s in $sources) { $lines.Add(('"' + $s.Replace('\', '/') + '"')) }
    # ASCII content only (paths are ASCII when the junction exists); Default keeps
    # javac's own view of the platform charset for the fallback case.
    [System.IO.File]::WriteAllLines($argfile, $lines, [System.Text.Encoding]::ASCII)
    Say 'compiling...'
    # javac writes its diagnostics in the console charset (GBK on a zh-CN box), so the redirected
    # file must be read back with [Text.Encoding]::Default rather than UTF-8.
    $compile = Invoke-Raw $javac @('@' + $argfile) $javacOut $javacErr ([System.Text.Encoding]::Default)
    foreach ($l in $compile.out) { Say ('[javac] ' + $l) }
    foreach ($l in $compile.err) { Say ('[javac] ' + $l) }
    if ($compile.code -ne 0) { Say ('err> javac exit=' + $compile.code); exit 2 }
    Set-Content -LiteralPath $stamp -Value (Get-Date -Format 'o') -Encoding ASCII
    Say 'compile ok'
} else {
    Say 'classes up to date'
}

# --- run -----------------------------------------------------------------
$cmdName = $mode
if (-not $cmdName) { $cmdName = 'help' }
$log = Join-Path $work ('last-' + $cmdName + '.log')
$javaArgs = @('-XX:TieredStopAtLevel=1', '-Xmx512m',
    '-Dfile.encoding=UTF-8', '-Dstdout.encoding=UTF-8', '-Dstderr.encoding=UTF-8',
    ('-Dobjtools.work=' + $work.Replace('\', '/')),
    '-cp', ($cpJoined + ';' + $workClass),
    'net.objmeshlib.tools.ToolsMain')
$tail = @()
if ($Rest -and $Rest.Count -gt 1) { $tail = @($Rest[1..($Rest.Count - 1)]) }
if ($cmdName -eq 'prepare') {
    # The argfile must drive the server, not replay the word "prepare" that got us here.
    $javaArgs += @('mcp')
    $javaArgs += $tail
} elseif ($Rest) {
    $javaArgs += $Rest
}

try {
    [Console]::OutputEncoding = [System.Text.Encoding]::UTF8
} catch { }

if ($cmdName -eq 'prepare') {
    # The .cmd launcher cannot carry a 14 KB -cp string (cmd.exe caps a line at 8191 chars),
    # and it must not wrap the JVM in PowerShell, because that would put a text renderer
    # between the MCP client and the protocol channel. So this mode only compiles and hands
    # over an argfile: java @file keeps the pipe byte-exact.
    $argfile = Join-Path $work 'mcp-args.txt'
    $lines = New-Object System.Collections.Generic.List[string]
    foreach ($a in $javaArgs) {
        $value = $a.Replace('\', '/')
        if ($value -match '[\s"]') { $value = '"' + $value.Replace('"', '\"') + '"' }
        $lines.Add($value)
    }
    [System.IO.File]::WriteAllLines($argfile, $lines, [System.Text.Encoding]::ASCII)
    Set-Content -LiteralPath (Join-Path $work 'mcp-java.txt') -Value $java -Encoding ASCII
    Say ('prepared=' + $argfile)
    Say ('java=' + $java)
    exit 0
}

if ($cmdName -eq 'mcp') {
    # Long-lived server. The JVM must own the child ends of stdin/stdout, so no capture and no
    # tee here: piping native stdout through ForEach-Object would swallow the protocol channel.
    # Session diagnostics are mirrored by the Java side into tools\out\mcp-session.log.
    Say ('java mcp log=' + (Join-Path $work 'mcp-session.log'))
    & $java @javaArgs
    exit $LASTEXITCODE
}

Say ('java ' + $cmdName)
# The tool itself is started with -Dstdout.encoding=UTF-8, so its log is UTF-8; that file is the
# artifact people diff between runs, which is why it is kept verbatim.
$stdoutFile = Join-Path $work ('last-' + $cmdName + '.out.log')
$stderrFile = Join-Path $work ('last-' + $cmdName + '.err.log')
$run = Invoke-Raw $java $javaArgs $stdoutFile $stderrFile ([System.Text.Encoding]::UTF8)
$code = $run.code
$outLines = $run.out
$errLines = $run.err
foreach ($l in $outLines) { Write-Output $l }
if ($errLines.Count -gt 0) {
    Write-Output '[ps] --- stderr ---'
    foreach ($l in $errLines) { Write-Output ('[err] ' + $l) }
}
Set-Content -LiteralPath $log -Value ($outLines + $errLines) -Encoding UTF8
Say ('exit=' + $code + ' log=' + $log)
exit $code
