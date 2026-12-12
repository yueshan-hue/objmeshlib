$ErrorActionPreference = 'SilentlyContinue'
$tmp = Join-Path (Split-Path -Parent $MyInvocation.MyCommand.Path) 'tmp'
New-Item -ItemType Directory -Path $tmp | Out-Null
Set-Content -LiteralPath (Join-Path $tmp 'H.java') -Value 'public class H {}' -Encoding ASCII

"=== other javac candidates ==="
$extra = 'C:\Program Files\Common Files\Oracle\Java\javapath_target_23523531'
Get-ChildItem -LiteralPath $extra -File | ForEach-Object { "  " + $_.Name }
& (Join-Path $extra 'javac.exe') -version
& (Join-Path $extra 'java.exe') -version

"`n=== registry JDKs ==="
foreach ($k in 'HKLM:\SOFTWARE\JavaSoft\JDK','HKLM:\SOFTWARE\JavaSoft\Java Development Kit','HKLM:\SOFTWARE\Eclipse Adoptium\JDK','HKCU:\SOFTWARE\JavaSoft') {
  if (Test-Path $k) {
    Get-ChildItem $k | ForEach-Object {
      $h = (Get-ItemProperty $_.PSPath).JavaHome
      "  {0,-40} {1}" -f $_.PSChildName, $h
    }
  }
}

"`n=== nfrt / neoform cache layout ==="
$gu = 'E:\gh'
Get-ChildItem -LiteralPath (Join-Path $gu 'caches') -Directory | ForEach-Object { "  " + $_.Name }
foreach ($n in 'neoform-runtime','neogradle','neoform') {
  $d = Join-Path $gu ("caches\" + $n)
  if (Test-Path -LiteralPath $d) {
    "--- $d ---"
    Get-ChildItem -LiteralPath $d -Directory | ForEach-Object { "  " + $_.Name }
  }
}

"`n=== manifest tail ==="
$mf = 'E:\objdev\build\tmp\createMinecraftArtifacts\nfrt_artifact_manifest.properties'
if (Test-Path -LiteralPath $mf) {
  "entries: " + (Get-Content -LiteralPath $mf).Count
  Get-Content -LiteralPath $mf | Select-String -Pattern 'recompile|jdk|java|PackRepository' | Select-Object -First 20
}
