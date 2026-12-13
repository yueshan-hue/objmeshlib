# Splice an "animations" array into the consumer example's sword.bbmodel so the
# sample doubles as a live demo of embedded .bbmodel animation.
# Only the small fragment is re-serialized (ConvertTo-Json escapes the Chinese
# group names to \uXXXX, which keeps the edit ASCII-safe); the rest of the file,
# including the base64 texture, is left byte-for-byte untouched.
param(
  [Parameter(Position = 0)][string] $Path = 'E:\objdev\examples\objmeshlib-consumer\src\main\resources\assets\consumermod\models\weapon\sword.bbmodel',
  [Parameter(Position = 1)][switch] $DryRun
)

$raw = [IO.File]::ReadAllText($Path, [Text.Encoding]::UTF8)
$model = $raw | ConvertFrom-Json

if ($raw -match '"animations"') {
  if (-not $DryRun) {
    # replay safely: start from the backup written by the first successful run
    $bak = 'E:\objdev\.ref\tmp\sword.bbmodel.bak'
    if (Test-Path $bak) {
      'restoring backup before re-patching' | Out-Host
      Copy-Item $bak $Path -Force
      $raw = [IO.File]::ReadAllText($Path, [Text.Encoding]::UTF8)
      $model = $raw | ConvertFrom-Json
    } else {
      'file already has animations[] -- nothing to do' | Out-Host
      exit 0
    }
  }
}

function Key($t, [string] $channel, $xyz, [string] $interp) {
  [pscustomobject]@{
    channel       = $channel
    time          = $t
    interpolation = $interp
    data_points   = @([pscustomobject]@{ x = "$($xyz[0])"; y = "$($xyz[1])"; z = "$($xyz[2])" })
  }
}

# NOT named "Group": that is a built-in alias for Group-Object, and aliases beat
# functions in PowerShell command discovery (silently swallows the call).
function AnimatorFor([string] $namePart, $keyframes) {
  $g = $model.groups | Where-Object { $_.name -like "$namePart*" } | Select-Object -First 1
  if (-not $g) { throw "group '$namePart' not found" }
  [pscustomobject]@{
    key            = $g.uuid
    value          = [pscustomobject]@{ name = $g.name; type = 'bone'; rotation_global = $false; keyframes = $keyframes }
  }
}

$animators = [ordered]@{}
foreach ($bind in @(
    (AnimatorFor '04' @((Key 0 'rotation' @('0', '0', '0') 'linear'),
                        (Key 1 'rotation' @('0', '180', '0') 'linear'),
                        (Key 2 'rotation' @('0', '360', '0') 'linear'))),
    (AnimatorFor '03' @((Key 0 'position' @('0', '0', '0') 'catmullrom'),
                        (Key 1 'position' @('0', '3', '0') 'catmullrom'),
                        (Key 2 'position' @('0', '0', '0') 'catmullrom'))),
    (AnimatorFor '06' @((Key 0 'scale' @('1', '1', '1') 'linear'),
                        (Key 1 'scale' @('1.25', '1.25', '1.25') 'linear'),
                        (Key 2 'scale' @('1', '1', '1') 'linear')))
)) {
  $animators[$bind.key] = $bind.value
}

$clip = [pscustomobject]@{
  uuid             = 'a11de000-0000-4000-8000-000000000001'
  name             = 'idle'
  loop             = $true
  override         = $false
  length           = 2
  snapping         = 20
  group_name       = ''
  scope            = 0
  anim_time_update = ''
  blend_weight     = ''
  start_delay      = ''
  loop_delay       = ''
  animators        = $animators
}

# must be an ARRAY: BbAnimationLoader reads it with arrayOrNull(), a bare object
# here parses fine as JSON but silently yields "no embedded animation".
$fragment = '"animations": [' + (($clip | ConvertTo-Json -Depth 12 -Compress)) + ']'
"fragment chars: $($fragment.Length)" | Out-Host

if ($DryRun) { $fragment | Out-Host; exit 0 }

# insert right before the top-level "textures" member (this file is compact JSON:
# no space after the colon, and the key occurs exactly once)
$anchor = '"textures":'
$hits = ([regex]::Matches($raw, [regex]::Escape($anchor))).Count
if ($hits -ne 1) { throw "anchor '$anchor' matched $hits times" }
$patched = $raw.Insert($raw.IndexOf($anchor), $fragment + ',')

Copy-Item $Path 'E:\objdev\.ref\tmp\sword.bbmodel.bak' -Force
[IO.File]::WriteAllText($Path, $patched, (New-Object Text.UTF8Encoding($false)))
"bytes: $($raw.Length) -> $($patched.Length)  (backup at .ref/tmp/sword.bbmodel.bak)" | Out-Host
