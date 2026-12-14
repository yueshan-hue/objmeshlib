$cands = @()
$cands += Get-ChildItem -Recurse -LiteralPath 'E:\gh2\caches\neoformruntime' -Filter '*.jar' -ErrorAction SilentlyContinue | Where-Object { $_.Name -match 'compiled|joined|client' }
foreach ($c in $cands) { $c.FullName }
$pick = $cands | Where-Object { $_.Name -match 'compiledWithNeoForge|client' } | Select-Object -First 1
if ($null -eq $pick) { 'no candidate jar'; exit 0 }
"=== javap on $($pick.FullName) ==="
& 'E:\jdk21\bin\javap.exe' -classpath $pick.FullName net.minecraft.client.Minecraft 2>&1 | Select-String -Pattern 'reload|Reload' | Out-String -Width 200
