$ErrorActionPreference = 'SilentlyContinue'
Add-Type -AssemblyName System.IO.Compression.FileSystem
$ir = 'E:\gh\caches\neoformruntime\intermediate_results'

function Probe($tag, $zip) {
  "=== $tag : $([System.IO.Path]::GetFileName($zip)) ==="
  if (-not (Test-Path -LiteralPath $zip)) { "  MISSING"; return }
  $z = [System.IO.Compression.ZipFile]::OpenRead($zip)
  foreach ($name in 'PackRepository.java', 'ItemStack.java', 'MinecraftServer.java') {
    $e = $z.Entries | Where-Object { $_.FullName -like ("*/" + $name) } | Select-Object -First 1
    if (-not $e) { "  $name : not found"; continue }
    $sr = New-Object System.IO.StreamReader($e.Open())
    $txt = $sr.ReadToEnd(); $sr.Close()
    $lines = $txt -split "`n"
    "  $name ($($lines.Count) lines)"
    foreach ($pat in 'rebuildSelected', 'void addToTooltip', 'addToTooltip(') {
      $m = $lines | Select-String -Pattern $pat | Select-Object -First 3
      foreach ($x in $m) { "      L{0}: {1}" -f $x.LineNumber, $x.Line.Trim() }
    }
  }
  $z.Dispose()
}

Probe 'GOOD (12-12 11:17)' "$ir\transformSources_44c810b1935e40536beb8e35a66ece17d1693acf_output.zip"
Probe 'BAD  (12-06 18:22)' "$ir\transformSources_04784c7f49792df0d85c8cf7f6c701b4e1dfc859_output.zip"
Probe 'IDE  (12-12 12:56)' "$ir\transformSources_50e0afc260642fc2a5c5efab18fd114b3e768909_output.zip"
