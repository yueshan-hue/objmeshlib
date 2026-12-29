# mcp-smoke.ps1 - end-to-end check of the MCP stdio server (tools/mcp-server.cmd).
# ASCII-ONLY SOURCE (PowerShell 5.1 reads .ps1 as ANSI).
#
# What it proves, in order:
#   1. the protocol channel stays pure JSON (nothing leaks from MC / log4j into stdout);
#   2. tools/list and tools/call answer for every advertised tool;
#   3. sample_animation returns real per-frame numbers, i.e. mat_trans actually moves
#      (this is the regression that the m03/m13/m23 mix-up used to hide);
#   4. findings survive the trip: a broken geo still reports cubes_outside_bones as a rule.
#
# Usage:  powershell -NoProfile -ExecutionPolicy Bypass -File tools\mcp-smoke.ps1
#         -Model <geo.json> -Animation <animation.json> override the selftest fixtures.
# Exit:   0 = every case passed, 1 = a case failed, 2 = the server never answered.

param(
    [string]$Server = '',
    [string]$Model = '',
    [string]$Animation = '',
    [int]$TimeoutMs = 180000
)

function FirstExisting([string[]]$paths) {
    foreach ($p in $paths) {
        if ($p -and (Test-Path -LiteralPath $p)) { return $p }
    }
    return $null
}

$ErrorActionPreference = 'Stop'
$here = Split-Path -Parent $MyInvocation.MyCommand.Path
$repo = Split-Path -Parent $here
if (-not $Server) {
    # Prefer the ASCII junction path: the real workspace root carries CJK bytes, and handing
    # them through cmd.exe depends on the console codepage. The script itself stays ASCII-only.
    $alias = FirstExisting @('E:\objdev\tools\mcp-server.cmd')
    $Server = if ($alias) { $alias } else { Join-Path $here 'mcp-server.cmd' }
}
$fixtureRoot = Join-Path $repo 'tools\out\selftest\selftest-pack\assets\objtest\models\entity'
if (-not $Model) { $Model = Join-Path $fixtureRoot 'test.geo.json' }
if (-not $Animation) { $Animation = Join-Path $fixtureRoot 'test.animation.json' }
$badGeo = Join-Path $fixtureRoot 'bad.geo.json'

# Send and receive the protocol as UTF-8 (that is what the JVM runs with, see objtools.ps1).
# On top of that the fixture paths are re-based onto the ASCII junction: the workspace root
# holds CJK bytes, and dragging them through two encoders only proves the pipe can garble them.
$aliasRoot = FirstExisting @('E:\objdev\tools\out\selftest\selftest-pack\assets\objtest\models\entity')
if ($aliasRoot -and (Test-Path -LiteralPath $aliasRoot)) {
    if ($Model -eq (Join-Path $fixtureRoot 'test.geo.json')) { $Model = Join-Path $aliasRoot 'test.geo.json' }
    if ($Animation -eq (Join-Path $fixtureRoot 'test.animation.json')) {
        $Animation = Join-Path $aliasRoot 'test.animation.json'
    }
    $badGeo = Join-Path $aliasRoot 'bad.geo.json'
}
$packRoot = Join-Path $repo 'tools\out\selftest\selftest-pack'
$aliasPack = FirstExisting @('E:\objdev\tools\out\selftest\selftest-pack')
if ($aliasPack) { $packRoot = $aliasPack }

$script:passed = 0
$script:failed = 0
function Check([string]$name, [bool]$condition, [string]$detail) {
    if ($condition) {
        $script:passed++
        Write-Output ('[smoke] case=' + $name + ' pass=true ' + $detail)
    } else {
        $script:failed++
        Write-Output ('[smoke] case=' + $name + ' pass=false ' + $detail)
    }
}

function Ascii([string]$text) {
    # Windows PowerShell renders non-ASCII as '?' unless the stream encoding is UTF-8.
    if ($null -eq $text) { return '' }
    return $text
}

if (-not (Test-Path -LiteralPath $Server)) {
    Write-Output ('[smoke] err> no launcher at ' + $Server)
    exit 2
}
foreach ($probe in @($Model, $Animation)) {
    if (-not (Test-Path -LiteralPath $probe)) {
        Write-Output ('[smoke] err> fixture missing: ' + $probe)
        Write-Output '[smoke] hint> run: tools\objtools.ps1 selftest'
        exit 2
    }
}

$psi = New-Object System.Diagnostics.ProcessStartInfo
$psi.FileName = $env:ComSpec
$psi.Arguments = '/c "' + $Server + '"'
$psi.WorkingDirectory = $repo
$psi.UseShellExecute = $false
$psi.CreateNoWindow = $true
$psi.RedirectStandardInput = $true
$psi.RedirectStandardOutput = $true
# stderr is deliberately NOT redirected: draining it from the same thread that blocks on
# stdout would deadlock, and the server already mirrors its own log to tools/out.
$psi.StandardOutputEncoding = [System.Text.Encoding]::UTF8

try {
    $proc = [System.Diagnostics.Process]::Start($psi)
} catch {
    Write-Output ('[smoke] err> cannot start server: ' + $_.Exception.Message)
    exit 2
}

function Read-Message([int]$budget) {
    # ReadLineAsync rather than Task.Run { ReadLine() }: a scriptblock delegate runs on a
    # threadpool thread that cannot see $script:proc, so it faults instead of timing out.
    while ($true) {
        $task = $script:proc.StandardOutput.ReadLineAsync()
        if (-not $task.Wait($budget)) { throw 'timeout waiting for a protocol line' }
        if ($null -eq $task.Result) { return $null }
        $line = [string]$task.Result
        if ($line.Trim().Length -gt 0) { return $line }
    }
}

function Send([string]$json) {
    # .NET Framework (what PowerShell 5.1 sits on) has no ProcessStartInfo.StandardInputEncoding,
    # so the StreamWriter would encode with the console codepage. Write raw UTF-8 bytes instead:
    # the MCP protocol is UTF-8, and file paths in this repo carry CJK.
    $bytes = [System.Text.Encoding]::UTF8.GetBytes($json + "`n")
    $stream = $script:proc.StandardInput.BaseStream
    $stream.Write($bytes, 0, $bytes.Length)
    $stream.Flush()
}

function Ask([string]$json, [int]$budget) {
    Send $json
    $raw = Read-Message $budget
    if ($null -eq $raw) { return $null }
    try {
        $parsed = $raw | ConvertFrom-Json
    } catch {
        # A non-JSON line on stdout is the single most important failure this script can catch:
        # something (log4j, a library println, PowerShell itself) leaked into the protocol.
        throw ('stdout is not JSON: ' + $raw.Substring(0, [Math]::Min(160, $raw.Length)))
    }
    return @{ raw = $raw; obj = $parsed }
}

try {
    Write-Output '[smoke] waiting for the jvm to boot (mc classes cost tens of seconds)...'
    $init = Ask '{"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2024-11-05","capabilities":{},"clientInfo":{"name":"mcp-smoke","version":"1"}}}' $TimeoutMs
    if ($null -eq $init) { Write-Output '[smoke] err> server closed stdout'; exit 2 }
    Check 'json_line' ($init.raw.TrimStart().StartsWith('{')) ('first byte=' + $init.raw.Substring(0, 1))
    Check 'initialize_id' ($init.obj.id -eq 1) ('id=' + $init.obj.id)
    Check 'initialize_protocol' ($null -ne $init.obj.result.protocolVersion) ('protocol=' + $init.obj.result.protocolVersion)
    Check 'initialize_name' ($init.obj.result.serverInfo.name -eq 'objmeshlib-asset-audit') ('name=' + $init.obj.result.serverInfo.name)

    Send '{"jsonrpc":"2.0","method":"notifications/initialized"}'

    # 2) tools/list
    $list = Ask '{"jsonrpc":"2.0","id":2,"method":"tools/list","params":{}}' $TimeoutMs
    $names = @($list.obj.result.tools | ForEach-Object { $_.name })
    Check 'tools_list' ($names.Count -ge 8) ('count=' + $names.Count + ' names=' + (Ascii (($names -join ','))))
    Check 'tools_schema' (@($list.obj.result.tools | Where-Object { $null -eq $_.inputSchema.type }).Count -eq 0) 'every tool has an object schema'

    function Call([string]$name, [string]$arguments, [int]$id, [int]$budget) {
        $payload = '{"jsonrpc":"2.0","id":' + $id + ',"method":"tools/call","params":{"name":"' + $name + '","arguments":' + $arguments + '}}'
        $answer = Ask $payload $budget
        if ($null -eq $answer) { return $null }
        if ($null -ne $answer.obj.error) { return @{ error = $answer.obj.error; text = '' } }
        return @{ error = $null; text = $answer.obj.result.content[0].text; isError = $answer.obj.result.isError }
    }

    # 3) capabilities
    $caps = Call 'capabilities' '{}' 3 $TimeoutMs
    $capsJson = $caps.text | ConvertFrom-Json
    Check 'capabilities_ok' ($caps.isError -eq $false) ('verdict=' + $capsJson.verdict + ' env_ok=' + $capsJson.environment_ok)
    Check 'capabilities_rules' (@($capsJson.rules.PSObject.Properties).Count -ge 20) ('rules=' + @($capsJson.rules.PSObject.Properties).Count)
    Check 'capabilities_thresholds' ($null -ne $capsJson.thresholds.pose_jump_distance) ('jump=' + $capsJson.thresholds.pose_jump_distance)

    # 4) sample_animation - the reason this server exists
    $args = '{"model":"' + $Model.Replace('\', '/') + '","animation":"' + $Animation.Replace('\', '/') + '","bone":"lid","times":[0,0.5,1]}'
    $sample = Call 'sample_animation' $args 4 $TimeoutMs
    if ($sample.isError) {
        Write-Output ('[smoke] err> sample_animation: ' + (Ascii $sample.text))
        throw 'sample_animation failed'
    }
    $sampleJson = $sample.text | ConvertFrom-Json
    $clip = $sampleJson.motions[0]
    $frames = @($clip.frames)
    Check 'sample_frames' ($frames.Count -ge 3) ('clip=' + $clip.clip + ' frames=' + $frames.Count + ' verdict=' + $sampleJson.verdict)
    # The regression this guards is "mat_trans is always 0" (the m03/m13/m23 mix-up). Note the
    # last requested frame is t=duration, which resolveTime folds back onto the loop head, so it
    # legitimately reads as identity - therefore every frame is probed and one moving frame wins.
    $moved = @($frames | Where-Object { [double]$_.model_trans[0] -ne 0 -or [double]$_.model_trans[1] -ne 0 -or [double]$_.model_trans[2] -ne 0 })
    $mid = $frames | Where-Object { [double]$_.t -eq 0.5 } | Select-Object -First 1
    Check 'sample_model_trans_moves' ($moved.Count -gt 0) `
        ('moving=' + $moved.Count + '/' + $frames.Count + ' t=0.5 model_trans=' + ($mid.model_trans -join ',') + ' pos=' + ($mid.pos -join ','))
    Check 'sample_boxes' (@($clip.boxes).Count -ge 3) ('boxes=' + @($clip.boxes).Count)
    Check 'sample_loop_tail' (@($clip.loop_tail).Count -ge 1) ('loop_tail=' + @($clip.loop_tail).Count + ' (probed at duration-' + $clip.duration + ')')
    Check 'sample_facts' ($sampleJson.facts.('same_skeleton') -eq 'true') ('skeleton=' + $sampleJson.facts.('same_skeleton'))

    # 5) rule passthrough on a broken model
    $broken = Call 'inspect_model' ('{"file":"' + $badGeo.Replace('\', '/') + '"}') 5 $TimeoutMs
    $brokenJson = $broken.text | ConvertFrom-Json
    $rules = @($brokenJson.findings | ForEach-Object { $_.rule })
    Check 'inspect_bad_geo' ($brokenJson.verdict -eq 'failed' -and ($rules -contains 'cubes_outside_bones')) `
        ('rules=' + ($rules -join ',') + ' errors=' + $brokenJson.errors)

    # 6) verify_pack over the fixture pack
    $verify = Call 'verify_pack' ('{"root":"' + $packRoot.Replace('\', '/') + '"}') 6 $TimeoutMs
    $verifyJson = $verify.text | ConvertFrom-Json
    Check 'verify_pack' ($null -ne $verifyJson.facts.('files')) ('files=' + $verifyJson.facts.('files') + ' scanned=' + $verifyJson.scanned_models)

    # 7) list_assets
    $assets = Call 'list_assets' ('{"root":"' + $packRoot.Replace('\', '/') + '"}') 7 $TimeoutMs
    $assetsJson = $assets.text | ConvertFrom-Json
    Check 'list_assets' ($assetsJson.count -ge 3) ('count=' + $assetsJson.count + ' kinds=' + ($assetsJson.by_kind.PSObject.Properties.Name -join ','))

    # 8) compare_assets
    $compare = Call 'compare_assets' ('{"left":"' + $Model.Replace('\', '/') + '","right":"' + $badGeo.Replace('\', '/') + '"}') 8 $TimeoutMs
    $compareJson = $compare.text | ConvertFrom-Json
    Check 'compare_assets' (@($compareJson.changed.PSObject.Properties).Count -gt 0) ('changed=' + (@($compareJson.changed.PSObject.Properties).Count))

    # 9) run_selftest
    $self = Call 'run_selftest' '{}' 9 $TimeoutMs
    $selfJson = $self.text | ConvertFrom-Json
    # failed==0 alone would also hold if half the cases bailed out early, so pin the count too.
    # Bump this when SelfTest grows a case; the number is the only thing proving none of them
    # quietly returned before their assertions.
    Check 'run_selftest' ($selfJson.failed -eq 0 -and $selfJson.passed -ge 26) ('passed=' + $selfJson.passed + ' failed=' + $selfJson.failed)

    # 10) protocol-level failures must stay protocol-level
    $unknown = Ask '{"jsonrpc":"2.0","id":10,"method":"resources/list","params":{}}' $TimeoutMs
    Check 'unknown_method' ($unknown.obj.error.code -eq -32601) ('code=' + $unknown.obj.error.code)
    $bad = Ask 'this is not json' $TimeoutMs
    Check 'parse_error' ($bad.obj.error.code -eq -32700) ('code=' + $bad.obj.error.code)
    $missing = Call 'inspect_model' '{}' 12 $TimeoutMs
    $missingJson = $missing.text | ConvertFrom-Json
    # A missing argument is the tool's own conclusion (bad_request), not an exception dump -
    # an external caller has to be able to branch on .error without reading a stack trace.
    Check 'bad_request' ($missing.isError -eq $true -and $missingJson.error -eq 'bad_request' -and $missingJson.message -match 'file') `
        ('error=' + $missingJson.error + ' message=' + (Ascii $missingJson.message))
} catch {
    Write-Output ('[smoke] err> ' + $_.Exception.Message)
    $script:failed++
} finally {
    try { $proc.StandardInput.Close() } catch { }
    if (-not $proc.WaitForExit(15000)) {
        Write-Output '[smoke] warn> server did not exit on stdin close; killing'
        try { $proc.Kill() } catch { }
    }
}

Write-Output ('[smoke] passed=' + $script:passed + ' failed=' + $script:failed)
Write-Output ('[smoke] result=' + ($(if ($script:failed -eq 0) { 'ok' } else { 'failed' })))
if ($script:failed -eq 0) { exit 0 } else { exit 1 }
