# Find out which string-ish argument types 1.21.1 can actually sync to the client.
$jar = 'E:\objdev\build\moddev\artifacts\neoforge-21.1.265-merged.jar'
$out = 'E:\objdev\.ref\tmp\argtypes.txt'
$javap = 'E:\jdk21\bin\javap.exe'

$lines = @()
$lines += '=== ArgumentTypeInfos: registered ids (strings in constant pool) ==='
$lines += @(& $javap -p -c -cp $jar 'net.minecraft.commands.synchronization.ArgumentTypeInfos' 2>&1 |
  Select-String -Pattern 'String ' | ForEach-Object { $_.Line.Trim() } | Select-Object -First 60)
$lines += ''
$lines += '=== MessageArgument members ==='
$lines += @(& $javap -p -cp $jar 'net.minecraft.commands.arguments.MessageArgument' 2>&1)
$lines += ''
$lines += '=== SignedArgument members ==='
$lines += @(& $javap -p -cp $jar 'net.minecraft.commands.arguments.SignedArgument' 2>&1)

[System.IO.File]::WriteAllLines($out, $lines, (New-Object System.Text.UTF8Encoding($true)))
Write-Output ('written: ' + $out + ' lines=' + $lines.Count)
