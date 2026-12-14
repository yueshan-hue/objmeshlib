# Pairwise diff of the animation acceptance screenshots.
$dir = 'E:\objdev\examples\aaa\run\screenshots'
$pairs = @(
  @('aaa_anim_t0.png', 'aaa_anim_t2.png'),
  @('aaa_anim_t2.png', 'aaa_anim_t4.png'),
  @('aaa_anim_t0.png', 'aaa_anim_t4.png'),
  @('aaa_anim_t0.png', 'aaa_anim_stopped.png'),
  @('aaa_anim_reload_t0.png', 'aaa_anim_reload_t2.png'),
  @('aaa_anim_stopped.png', 'aaa_anim_reload_t0.png')
)
foreach ($p in $pairs) {
  & (Join-Path $PSScriptRoot 'imgdiff.ps1') -A (Join-Path $dir $p[0]) -B (Join-Path $dir $p[1])
}
