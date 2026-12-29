# In-game evidence driver for /objpreview place persistence.
#
# Why a PowerShell driver instead of an in-world probe: the examples/aaa harness can no
# longer be (re)built offline on this machine -- ModDevGradle's createMinecraftArtifacts
# outputs were wiped and the neoform external tool jars (installertools 4.0.12,
# AutoRenamingTool 2.0.17, jst-cli-bundle 2.0.10) are in no local cache and the maven host
# is unreachable. The library's own dev client still builds offline, and its preview web
# API (/api/cmd) dispatches through the very same PreviewCommands.executeForWeb entry that
# the chat command, the O-key screen and the new panel buttons use, so driving it from
# outside is an equally strong witness.
#
# Two independent processes with a clean shutdown in between (window close -> vanilla
# "Saving worlds"), which is stronger than disconnect-and-rejoin:
#   -Mode record : show -> place block/free x3 -> group -> movegroup -> snapshot
#   -Mode verify : reload the same save, compare ids/coords/groups, check the store tree on
#                  disk, then retag / movegroup / unplace
#
# Usage (run each mode through *> so the transcript is captured):
#   powershell -NoProfile -File .ref\placedrv.ps1 -Mode record
#   powershell -NoProfile -File .ref\placedrv.ps1 -Mode verify
param(
  [string] $Mode = 'record',
  [string] $World = 'preview',
  [int] $BootSec = 540,
  [int] $LoadSec = 120,
  [int] $ExitSec = 240
)

$ErrorActionPreference = 'Stop'
$root = 'E:\objdev'
$game = Join-Path $root 'runs'
$kit = Join-Path $game 'place-kit'
$evd = Join-Path $root '.ref\tmp\place-evidence'
$web = Join-Path $game 'config\objmeshlib_preview_web.json'
$clientLog = Join-Path $evd "$Mode-client.log"
$driverLog = Join-Path $evd "$Mode-driver.log"
$evidence = Join-Path $evd "evidence-$Mode.json"
$recordFile = Join-Path $evd 'evidence-record.json'
$storeRoot = Join-Path $game "saves\$World\data\objmeshlib"
$groupA = 'kit_gate'
$groupB = 'kit_gate2'
$shiftX = 3
$shiftY = 0
$shiftZ = 2

if ($Mode -ne 'record' -and $Mode -ne 'verify') { throw 'Mode must be record or verify' }
New-Item -ItemType Directory -Force -Path $evd | Out-Null
Set-Content -LiteralPath $driverLog -Value ("[place][" + $Mode + "] run started " + (Get-Date).ToString('s')) -Encoding UTF8

# Anything that blows up still has to leave a trace in the transcript.
trap {
  $where = 'unknown line'
  if ($_.InvocationInfo) { $where = 'line ' + $_.InvocationInfo.ScriptLineNumber + ': ' + $_.InvocationInfo.Line.Trim() }
  Add-Content -LiteralPath $driverLog -Value ("[place][driver] TRAP " + $_.Exception.Message + " @ " + $where) -Encoding UTF8
  Write-Host ("TRAP " + $_.Exception.Message + " @ " + $where)
  # never leave a client holding the save lock after an abort
  try {
    $stuck = Get-Process java -ErrorAction SilentlyContinue | Where-Object { $_.MainWindowTitle -like '*Minecraft*' } | Select-Object -First 1
    if ($stuck) { [void] $stuck.CloseMainWindow() }
  } catch { Add-Content -LiteralPath $driverLog -Value ('[place][driver] cleanup failed: ' + $_.Exception.Message) -Encoding UTF8 }
  break
}

$script:port = 0
$script:token = ''
# PS 5.1 on this box throws "ArgumentException: Parameter type mismatch" for @(Generic.List[object]),
# while @(ArrayList) is fine -- so every accumulated log collection here is an ArrayList.
$script:cmds = New-Object System.Collections.ArrayList
$script:problems = New-Object System.Collections.ArrayList

function Log([string] $m) {
  $line = "[place][" + $Mode + "] " + $m
  Add-Content -LiteralPath $driverLog -Value $line -Encoding UTF8
  # Write-Host keeps the value pipeline clean: functions such as RequestQuit return real data.
  Write-Host $line
}

function Check([bool] $cond, [string] $tag) {
  if ($cond) { Log ("PASS " + $tag) } else { Log ("FAIL " + $tag); [void] $script:problems.Add($tag) }
}

# @(Generic.List[object]) is unusable on this PowerShell, so every collection that reaches a
# summary property goes through here (a bare List would also be handed back unrolled).
function Arr($v) {
  if ($null -eq $v) { return @() }
  if ($v -is [System.Collections.IList] -and $v -isnot [array]) { return $v.ToArray() }
  return @($v)
}

function WriteJson([string] $path, $obj) {
  $text = $obj | ConvertTo-Json -Depth 14
  [System.IO.File]::WriteAllText($path, $text, (New-Object System.Text.UTF8Encoding($false)))
  Log ("wrote " + $path)
}

# ------------------------------------------------------------------
# web channel (the same entry point the panel buttons use)
# ------------------------------------------------------------------

function Cmd([string] $line, [string] $tag) {
  $body = @{ cmd = $line } | ConvertTo-Json -Compress
  $ok = $false
  $text = ''
  try {
    $r = Invoke-RestMethod -Uri ("http://127.0.0.1:" + $script:port + "/api/cmd") -Method Post `
      -Headers @{ 'X-ObjPreview-Token' = $script:token } -ContentType 'application/json; charset=utf-8' `
      -Body $body -TimeoutSec 30
    $ok = [bool] $r.ok
    $text = [string] $r.text
  } catch {
    $text = "!driver " + $_.Exception.Message
  }
  [void] $script:cmds.Add([pscustomobject] @{ tag = $tag; line = $line; ok = $ok; text = $text })
  if ($ok) {
    Log ("cmd " + $tag + " ok")
  } else {
    Log ("cmd " + $tag + " FAILED -> " + (($text -split "`n")[0]))
  }
  return [pscustomobject] @{ ok = $ok; text = $text }
}

function State {
  try {
    return Invoke-RestMethod -Uri ("http://127.0.0.1:" + $script:port + "/api/state") `
      -Headers @{ 'X-ObjPreview-Token' = $script:token } -TimeoutSec 30
  } catch {
    return $null
  }
}

# Both the place reply and the labels carry exactly one coordinate triple printed by %.2f.
function Coords([string] $text) {
  $m = [regex]::Match($text, '(-?\d+\.\d{2})\s+(-?\d+\.\d{2})\s+(-?\d+\.\d{2})')
  if (-not $m.Success) { return @($null, $null, $null) }
  return @([double] $m.Groups[1].Value, [double] $m.Groups[2].Value, [double] $m.Groups[3].Value)
}

function Snapshot {
  $s = State
  if ($null -eq $s) { return @() }
  $out = New-Object System.Collections.ArrayList
  foreach ($p in @($s.placements)) {
    if ($null -eq $p -or -not $p.id) { continue }
    $c = Coords ([string] $p.label)
    [void] $out.Add([pscustomobject] @{ id = [string] $p.id; label = [string] $p.label; loaded = [bool] $p.loaded;
      failed = [bool] $p.failed; mode = [string] $p.mode; group = [string] $p.group;
      x = $c[0]; y = $c[1]; z = $c[2]; animTime = $s.animTime; clipName = [string] $s.clipName })
  }
  return $out.ToArray()
}

function WaitInWorld([int] $limitSec) {
  $deadline = (Get-Date).AddSeconds($limitSec)
  while ((Get-Date) -lt $deadline) {
    $s = State
    if ($null -ne $s -and $s.placementScope -match 'minecraft:') { return $true }
    Start-Sleep -Milliseconds 1000
  }
  return $false
}

function RequestQuit {
  $mc = $null
  $deadline = (Get-Date).AddSeconds(30)
  while ((Get-Date) -lt $deadline -and $null -eq $mc) {
    $mc = Get-Process java -ErrorAction SilentlyContinue | Where-Object { $_.MainWindowTitle -like '*Minecraft*' } | Select-Object -First 1
    if ($null -eq $mc) { $mc = Get-Process java -ErrorAction SilentlyContinue | Where-Object { $_.MainWindowTitle -ne '' } | Select-Object -First 1 }
    if ($null -eq $mc) { Start-Sleep -Milliseconds 500 }
  }
  if ($null -eq $mc) {
    Log 'quit FAILED: no client window found'
    return 'no-window'
  }
  Log ("closing window pid=" + $mc.Id + " title=" + $mc.MainWindowTitle)
  [void] $mc.CloseMainWindow()
  if (-not $mc.WaitForExit($ExitSec * 1000)) {
    Log 'quit FAILED: window did not close in time'
    return 'timeout'
  }
  # the client is not our own child process, so its exit code may already be unreadable
  $code = 'unavailable'
  try { $code = [string] $mc.ExitCode } catch { Log ('exit code unreadable: ' + $_.Exception.Message) }
  Log ("client exited code=" + $code)
  return $code
}

# ------------------------------------------------------------------
# fixture kit + store bookkeeping
# ------------------------------------------------------------------

function PrepareKit {
  $src = Join-Path $root 'examples\aaa\src\main\resources\assets\aaa'
  $mdir = Join-Path $kit 'assets\aaa\models\block'
  $tdir = Join-Path $kit 'assets\aaa\textures\block'
  Remove-Item -LiteralPath $kit -Recurse -Force -ErrorAction SilentlyContinue
  New-Item -ItemType Directory -Force -Path $mdir, $tdir | Out-Null
  Copy-Item -LiteralPath (Join-Path $src 'models\block\foo.obj') -Destination (Join-Path $mdir 'foo.obj') -Force
  Copy-Item -LiteralPath (Join-Path $src 'models\block\foo.mtl') -Destination (Join-Path $mdir 'foo.mtl') -Force
  Copy-Item -LiteralPath (Join-Path $src 'textures\block\foo_tex.png') -Destination (Join-Path $tdir 'foo_tex.png') -Force
  Copy-Item -LiteralPath (Join-Path $root '.ref\probe\bench.bbmodel') -Destination (Join-Path $kit 'bench.bbmodel') -Force
  Log ("kit ready: " + @(Get-ChildItem $kit -Recurse -File).Count + " files under " + $kit)
}

function SweepStore {
  if (-not (Test-Path $storeRoot)) { return 0 }
  $moved = 0
  foreach ($dim in @(Get-ChildItem $storeRoot -Directory -ErrorAction SilentlyContinue)) {
    foreach ($e in @(Get-ChildItem $dim.FullName -Directory -Force -ErrorAction SilentlyContinue)) {
      if ($e.Name -match '^[a-f0-9]{12}$') {
        Move-Item -LiteralPath $e.FullName -Destination (Join-Path $dim.FullName ('.stale-' + $e.Name)) -Force
        $moved++
      }
    }
  }
  return $moved
}

function ScanStore {
  $rows = New-Object System.Collections.ArrayList
  if (-not (Test-Path $storeRoot)) { return $rows.ToArray() }
  foreach ($dim in @(Get-ChildItem $storeRoot -Directory -ErrorAction SilentlyContinue)) {
    foreach ($e in @(Get-ChildItem $dim.FullName -Directory -Force -ErrorAction SilentlyContinue)) {
      $info = Join-Path $e.FullName 'placement.json'
      $kind = 'entry'
      if ($e.Name -match '^\.stale-') { $kind = 'stale' }
      elseif ($e.Name -match '^\.removed-') { $kind = 'removed' }
      elseif ($e.Name -match '^\.placing-') { $kind = 'leftover-staging' }
      $record = $null
      if (Test-Path $info) {
        $record = [pscustomobject] @{ x = $null; y = $null; z = $null; file = ''; resource = '';
          placeMode = ''; group = ''; clipName = ''; animTime = $null; animate = $null; bytes = (Get-Item $info).Length }
        try {
          $j = Get-Content $info -Raw -Encoding UTF8 | ConvertFrom-Json
          $record.x = $j.x; $record.y = $j.y; $record.z = $j.z
          if ($j.PSObject.Properties['file']) { $record.file = [string] $j.file }
          if ($j.PSObject.Properties['resource']) { $record.resource = [string] $j.resource }
          $st = $j.settings
          if ($null -ne $st) {
            if ($st.PSObject.Properties['placeMode']) { $record.placeMode = [string] $st.placeMode }
            if ($st.PSObject.Properties['group']) { $record.group = [string] $st.group }
            if ($st.PSObject.Properties['clipName']) { $record.clipName = [string] $st.clipName }
            if ($st.PSObject.Properties['animTime']) { $record.animTime = $st.animTime }
            if ($st.PSObject.Properties['animate']) { $record.animate = [bool] $st.animate }
          }
        } catch {
          $record = [pscustomobject] @{ parseError = $_.Exception.Message }
        }
      } else {
        $record = [pscustomobject] @{ hasPlacementJson = $false }
      }
      $files = @()
      foreach ($f in @(Get-ChildItem $e.FullName -Recurse -File -Force -ErrorAction SilentlyContinue)) {
        $files += [pscustomobject] @{
          rel = $f.FullName.Substring($e.FullName.Length + 1).Replace('\', '/')
          size = $f.Length
          sha256_16 = (Get-FileHash $f.FullName -Algorithm SHA256).Hash.Substring(0, 16)
        }
      }
      [void] $rows.Add([pscustomobject] @{ dim = $dim.Name; dir = $e.Name; kind = $kind; record = $record; files = $files })
    }
  }
  return $rows.ToArray()
}

function LatestShot {
  $dir = Join-Path $game 'screenshots'
  if (-not (Test-Path $dir)) { return '(none)' }
  $f = Get-ChildItem $dir -Filter 'objpreview-*.png' -ErrorAction SilentlyContinue |
    Sort-Object LastWriteTime -Descending | Select-Object -First 1
  if ($null -eq $f) { return '(none)' }
  return $f.Name + ' ' + $f.Length + 'B ' + $f.LastWriteTime.ToString('HH:mm:ss')
}

# ------------------------------------------------------------------
# launch
# ------------------------------------------------------------------

$summary = [pscustomobject] @{ mode = $Mode; world = $World; started = $null; port = $script:port
  before = $null; after = $null; reloaded = $null; bbmodelId = $null; diskBefore = $null
  shot = $null; afterRetag = $null; leftAfterUnplace = $null; diskAfterUnplace = $null
  commands = $null; clientExit = $null; storeAfterExit = $null; finished = $null; failures = $null
  failureCount = $null }
$summary.started = (Get-Date).ToString('s')

PrepareKit
if ($Mode -eq 'record') {
  Log ("swept previous placement dirs: " + (SweepStore))
  if (Test-Path $recordFile) { Move-Item -LiteralPath $recordFile -Destination ($recordFile + '.prev') -Force }
}
Remove-Item -LiteralPath $web -Force -ErrorAction SilentlyContinue

$gradle = Start-Process -FilePath 'powershell.exe' -ArgumentList @('-NoProfile', '-ExecutionPolicy', 'Bypass',
  '-File', (Join-Path $root '.ref\placestart.ps1'), '-Log', ('"' + $clientLog + '"'), '-World', $World) `
  -WindowStyle Hidden -PassThru
Log ("gradle started pid=" + $gradle.Id + " log=" + $clientLog)

$deadline = (Get-Date).AddSeconds($BootSec)
$w = $null
while ((Get-Date) -lt $deadline -and $null -eq $w) {
  if (Test-Path $web) {
    try { $w = Get-Content $web -Raw | ConvertFrom-Json } catch { $w = $null; Start-Sleep -Milliseconds 400 }
  } else { Start-Sleep -Milliseconds 1000 }
}
if ($null -eq $w) { throw "web info file never became readable: $web (see $clientLog)" }
$script:port = [int] $w.port
$script:token = [string] $w.token
$summary.port = $script:port
Log ("web endpoint 127.0.0.1:" + $script:port + " token length=" + $script:token.Length)

if (-not (WaitInWorld 300)) { throw 'client never entered the world (scope reported no dimension)' }
Log ("scope: " + (State).placementScope)

# ------------------------------------------------------------------
# session 1 -- record
# ------------------------------------------------------------------

if ($Mode -eq 'record') {
  Start-Sleep -Seconds 4
  Cmd 'snapauto off' 'snapauto-off' | Out-Null
  Cmd 'follow off' 'follow-off' | Out-Null
  Cmd 'here' 'anchor-here' | Out-Null
  Cmd ('group ' + $groupA) 'set-group' | Out-Null

  $objPath = (Get-ChildItem $kit -Recurse -Filter 'foo.obj')[0].FullName
  $show1 = Cmd ('show ' + $objPath) 'show-obj'
  Check ($show1.ok) 'show-obj ok'
  Start-Sleep -Seconds 3

  $p1 = Cmd 'place block' 'place-1'
  Check ($p1.ok) 'place-1 (block) ok'
  $anchor = Coords $p1.text
  Check ($null -ne $anchor[0]) 'place-1 reply reported a coordinate triple'
  Cmd ('pos ' + ('{0:N2} {1:N2} {2:N2}' -f ($anchor[0] + 3), $anchor[1], ($anchor[2] - 2))) 'pos-2' | Out-Null
  $p2 = Cmd 'place block' 'place-2'
  Check ($p2.ok) 'place-2 (block, grouped) ok'

  $bbPath = (Get-ChildItem $kit -Filter 'bench.bbmodel')[0].FullName
  $show2 = Cmd ('show ' + $bbPath) 'show-bbmodel'
  Check ($show2.ok) 'show-bbmodel ok'
  Start-Sleep -Seconds 5
  # settings() only writes clipName when it is non-null, so pick a clip explicitly; otherwise the
  # per-copy clip persistence would never be witnessed.
  $clipList = Cmd 'clips' 'clips'
  $clipM = [regex]::Match([string] $clipList.text, '(?m)^\s+([A-Za-z0-9_.\-]+)\s+[0-9]+\.?[0-9]*s\b')
  if ($clipM.Success) {
    Log ('picked clip [' + $clipM.Groups[1].Value + '] out of the listing')
    Cmd ('clip ' + $clipM.Groups[1].Value) 'clip-pick' | Out-Null
  } else {
    Log 'WARN clips listing gave no parsable clip name -- clipName will stay unset'
  }
  Cmd 'anim on' 'anim-on' | Out-Null
  Cmd 'atime 0.5' 'atime-05' | Out-Null
  $snap0 = Snapshot
  if (@($snap0).Count -ge 1) { $anchor3 = Coords (@($snap0)[0].label) } else { $anchor3 = $anchor }
  Cmd ('pos ' + ('{0:N2} {1:N2} {2:N2}' -f ($anchor3[0] + 1), ($anchor3[1] + 1), ($anchor3[2] + 4))) 'pos-3' | Out-Null
  $p3 = Cmd 'place free' 'place-3'
  Check ($p3.ok) 'place-3 (free, bbmodel with frozen animation) ok'

  Cmd 'placements' 'placements' | Out-Null
  Cmd 'groups' 'groups' | Out-Null
  $before = Snapshot
  Check (@($before).Count -eq 3) ('three copies listed (got ' + @($before).Count + ')')
  foreach ($b in @($before)) { Log ("  listed " + $b.id + " | " + $b.label) }
  $summary.before = Arr $before

  $mv = Cmd ('movegroup ' + $shiftX + ' ' + $shiftY + ' ' + $shiftZ) 'movegroup'
  Check ($mv.ok) 'movegroup ok'
  Start-Sleep -Milliseconds 800
  $after = Snapshot
  $summary.after = Arr $after
  Check (@($after).Count -eq 3) 'still three copies after movegroup'
  for ($i = 0; $i -lt [Math]::Min(@($before).Count, @($after).Count); $i++) {
    $b = @($before)[$i]
    $a = @($after)[$i]
    if ($b.id -ne $a.id) { Check $false ("id order kept at slot " + $i); continue }
    Log ("  moved " + $b.id + " | " + $b.label + "  ->  " + $a.label)
    $ok = ([Math]::Abs(($a.x - $b.x) - $shiftX) -lt 0.011) -and ([Math]::Abs(($a.y - $b.y) - $shiftY) -lt 0.011) -and
      ([Math]::Abs(($a.z - $b.z) - $shiftZ) -lt 0.011)
    Check $ok ('copy ' + $b.id + ' (' + $b.mode + ') moved by exactly (' + $shiftX + ',' + $shiftY + ',' + $shiftZ + ')')
    if ($b.mode -eq 'block') {
      # snap() puts x/z on a half cell and y on the floor; %% keeps the sign of a negative z
      $sq = ([Math]::Abs([Math]::Abs($a.x % 1) - 0.5) -lt 0.011) -and
        ([Math]::Abs([Math]::Abs($a.z % 1) - 0.5) -lt 0.011) -and ([Math]::Abs($a.y % 1) -lt 0.011)
      Check $sq ('copy ' + $b.id + ' still snapped to block centres (x%1=' + ($a.x % 1) + ' y%1=' + ($a.y % 1) + ' z%1=' + ($a.z % 1) + ')')
    }
  }
  Cmd 'snap 0' 'snap-record' | Out-Null
  Start-Sleep -Seconds 3
  $summary.shot = LatestShot
  Cmd 'info' 'info-record' | Out-Null
} else {
  # ----------------------------------------------------------------
  # session 2 -- verify
  # ----------------------------------------------------------------
  if (-not (Test-Path $recordFile)) { throw ("missing record evidence: " + $recordFile) }
  $rec = Get-Content $recordFile -Raw -Encoding UTF8 | ConvertFrom-Json
  Start-Sleep -Seconds 4
  $loaded = @()
  $deadline2 = (Get-Date).AddSeconds($LoadSec)
  while ((Get-Date) -lt $deadline2) {
    $loaded = Snapshot
    $pending = @($loaded | Where-Object { -not $_.loaded -and -not $_.failed })
    if (@($pending).Count -eq 0) { break }
    Log ("waiting for " + @($pending).Count + " copies to finish loading")
    Start-Sleep -Seconds 3
  }
  Check (@($loaded).Count -eq 3) ('reload lists three copies (got ' + @($loaded).Count + ')')
  Check (@($loaded | Where-Object { $_.loaded }).Count -eq 3) 'all three copies loaded from disk'
  Check (@($loaded | Where-Object { $_.failed }).Count -eq 0) 'no copy reported a load failure'
  $summary.reloaded = Arr $loaded
  foreach ($l in @($loaded)) { Log ("  reloaded " + $l.id + " | " + $l.label) }
  # read() lists the folders sorted by id, so match the recorded copies by id and never by slot
  $expIds = @(@($rec.after) | ForEach-Object { $_.id })
  $gotIds = @(@($loaded) | ForEach-Object { $_.id })
  Check (@(Compare-Object $expIds $gotIds).Count -eq 0) ('the same three ids survived the relaunch: ' + ($gotIds -join ','))
  foreach ($g in @($loaded)) {
    $pair = @(@($rec.after) | Where-Object { $_.id -eq $g.id })
    if (@($pair).Count -ne 1) { Check $false ('recorded entry for ' + $g.id); continue }
    $e = $pair[0]
    Check (([Math]::Abs($e.x - $g.x) -lt 0.011) -and ([Math]::Abs($e.y - $g.y) -lt 0.011) -and ([Math]::Abs($e.z - $g.z) -lt 0.011)) `
      ('copy ' + $e.id + ' keeps coordinates ' + $e.x + ' ' + $e.y + ' ' + $e.z)
    Check ($e.mode -eq $g.mode) ('copy ' + $e.id + ' keeps mode ' + $e.mode)
    Check ($e.group -eq $g.group) ('copy ' + $e.id + ' keeps group [' + $e.group + ']')
  }
  $bbHit = @($loaded | Where-Object { $_.label -like '*bench*' })
  $bb = $null
  if (@($bbHit).Count -ge 1) {
    $bb = $bbHit[0]
    $summary.bbmodelId = $bb.id
    $s = State
    Log ("global preview state after reload: animate=" + $s.animate + " animTime=" + $s.animTime + " clip=[" + [string] $s.clipName + "]")
    Log ("recorded live snapshot for that copy: animTime=" + $bb.animTime + " clip=[" + $bb.clipName + "]")
  } else {
    Check $false 'bench.bbmodel copy found after reload'
  }
  $disc = ScanStore
  $summary.diskBefore = Arr $disc
  $entries = @($disc | Where-Object { $_.kind -eq 'entry' })
  Check ($entries.Count -eq 3) ('store has three entry folders (got ' + $entries.Count + ')')
  Check (@($disc | Where-Object { $_.kind -eq 'leftover-staging' }).Count -eq 0) 'no .placing-* staging left behind'
  if ($bb) {
    # the animation snapshot lives inside each copy folder, not in the shared preview config
    $bbDir = @($disc | Where-Object { $_.kind -eq 'entry' -and $_.dir -eq $bb.id })
    Check (@($bbDir).Count -eq 1) 'the bbmodel copy owns exactly one entry folder on disk'
    if (@($bbDir).Count -eq 1) {
      $bs = $bbDir[0].record
      Check ($bs.animate -eq $true) ('per-copy settings kept animate=true (got ' + $bs.animate + ')')
      Check (($null -ne $bs.animTime) -and ([Math]::Abs([double] $bs.animTime - 0.5) -lt 0.011)) ('per-copy settings kept animTime=0.5 (got ' + $bs.animTime + ')')
      Check ([string] $bs.placeMode -eq 'free') ('per-copy settings kept placeMode=free (got [' + $bs.placeMode + '])')
      Check ([string] $bs.group -eq $groupA) ('per-copy settings kept group [' + $bs.group + ']')
      Check (-not [string]::IsNullOrEmpty([string] $bs.clipName)) ('per-copy settings kept clipName [' + [string] $bs.clipName + ']')
      Check ([string] $bs.clipName -eq [string] $bb.clipName) ('per-copy clipName matches the live snapshot [' + $bb.clipName + ']')
    }
  }
  foreach ($en in $entries) {
    $deps = @($en.files | Where-Object { $_.rel -ne 'placement.json' })
    Log ("  " + $en.dir + " mode=" + $en.record.placeMode + " group=[" + $en.record.group + "] file=" + $en.record.file + " assets=" + $deps.Count)
    foreach ($d in $deps) { Log ("      " + $d.rel + " " + $d.size + "B " + $d.sha256_16) }
    if ($en.record.file -like '*foo.obj') {
      Check (@($deps | Where-Object { $_.rel -like '*.png' }).Count -ge 1) ('obj copy ' + $en.dir + ' kept its texture dependency')
      Check (@($deps | Where-Object { $_.rel -like '*.mtl' }).Count -ge 1) ('obj copy ' + $en.dir + ' kept its material file')
    }
  }
  Cmd 'snap 0' 'snap-verify' | Out-Null
  Start-Sleep -Seconds 3
  $summary.shot = LatestShot

  if ($bb) {
    $rt = Cmd ('retag ' + $bb.id + ' ' + $groupB) 'retag'
    Check ($rt.ok) 'retag ok'
    $grp = Cmd ('groups ' + $groupB) 'groups-detail'
    Check (@(([regex]::Matches($grp.text, '(?m)^[a-f0-9]{12}'))).Count -eq 1) ('group ' + $groupB + ' owns exactly one copy')
    $back = Cmd ('movegroup -' + $shiftX + ' 0 -' + $shiftZ + ' ' + $groupB) 'movegroup-back'
    Check ($back.ok) 'movegroup scoped to the renamed group ok'
    Start-Sleep -Milliseconds 800
    $moved = Snapshot
    $summary.afterRetag = Arr $moved
    foreach ($l in @($moved)) { Log ("  after-movegroup " + $l.id + " | " + $l.label) }
    $mb = @($moved | Where-Object { $_.id -eq $bb.id })
    if (@($mb).Count -eq 1) {
      Check ([Math]::Abs(($mb[0].x - $bb.x) + $shiftX) -lt 0.011) 'retagged copy moved back on x'
      Check ([Math]::Abs(($mb[0].z - $bb.z) + $shiftZ) -lt 0.011) 'retagged copy moved back on z'
    }
    foreach ($o in @($moved | Where-Object { $_.id -ne $bb.id })) {
      $prev = @($loaded | Where-Object { $_.id -eq $o.id })
      if (@($prev).Count -eq 1) {
        Check (($prev[0].x -eq $o.x) -and ($prev[0].y -eq $o.y) -and ($prev[0].z -eq $o.z)) ('untouched copy ' + $o.id + ' stayed put')
      }
    }
  }

  if (@($loaded).Count -ge 1) {
    $first = @($loaded)[0].id
    $un = Cmd ('unplace ' + $first) 'unplace'
    Check ($un.ok) 'unplace ok'
    Start-Sleep -Milliseconds 800
    $left = Snapshot
    $summary.leftAfterUnplace = Arr $left
    Check (@($left).Count -eq 2) ('two copies left after unplace (got ' + @($left).Count + ')')
    Check (@($left | Where-Object { $_.id -eq $first }).Count -eq 0) 'removed copy dropped from the list'
    $disc2 = ScanStore
    $summary.diskAfterUnplace = Arr $disc2
    Check (@($disc2 | Where-Object { $_.dir -eq $first }).Count -eq 0) 'entry folder is gone from disk'
    Check (@($disc2 | Where-Object { $_.dir -eq ('.removed-' + $first) }).Count -eq 1) 'record kept as .removed-<id> instead of deleted'
  } else {
    Check $false 'had at least one copy to unplace'
  }
  Cmd 'placements' 'placements-final' | Out-Null
  Cmd 'info' 'info-verify' | Out-Null
}

# Checkpoint before the shutdown so a late blow-up cannot cost a whole 9-minute session.
$summary.commands = Arr $script:cmds
$summary.failureCount = $script:problems.Count
$summary.finished = (Get-Date).ToString('s')
$summary.failures = Arr $script:problems
WriteJson $evidence $summary

$summary.clientExit = RequestQuit
if (-not $gradle.WaitForExit(60000)) { Log 'gradle wrapper still running after the client exited' }
$summary.commands = Arr $script:cmds
$summary.storeAfterExit = Arr (ScanStore)
$summary.finished = (Get-Date).ToString('s')
$summary.failures = Arr $script:problems
WriteJson $evidence $summary

Log ("newest screenshot: " + (LatestShot))
if ($script:problems.Count -eq 0) {
  Log "[place] failed=0 result=ok mode=$Mode"
} else {
  Log ("[place] failed=" + $script:problems.Count + " result=FAILED mode=" + $Mode)
  foreach ($p in $script:problems) { Log ("  - " + $p) }
}
exit [Math]::Min($script:problems.Count, 9)
