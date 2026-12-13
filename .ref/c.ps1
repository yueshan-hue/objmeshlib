# Compile helper: runs gradle compileJava through the known-good environment and
# prints only the javac errors (gradle's own noise goes to build\err.log / out.log).
param(
  [Parameter(Position = 0, ValueFromRemainingArguments = $true)]
  [string[]] $Tasks = @('compileJava')
)
$env:JAVA_HOME = 'E:\jdk21'
$env:GRADLE_USER_HOME = 'E:\gh2'
$env:Path = 'E:\jdk21\bin;' + $env:Path
$env:JAVA_TOOL_OPTIONS = '-Duser.language=en -Duser.country=US'
Set-Location 'E:\objdev'
$p = Start-Process -FilePath '.\gradlew.bat' -ArgumentList ($Tasks + @('--offline', '--console=plain')) `
  -NoNewWindow -Wait -PassThru `
  -RedirectStandardOutput 'E:\objdev\build\out.log' -RedirectStandardError 'E:\objdev\build\err.log'
Write-Output ('exit=' + $p.ExitCode)
$errs = Get-Content 'E:\objdev\build\err.log' -ErrorAction SilentlyContinue |
  Where-Object { $_ -match 'error:|warning:|\.java:\d+' }
if ($errs) { $errs | Select-Object -First 60 }
$fail = Get-Content 'E:\objdev\build\out.log' -ErrorAction SilentlyContinue |
  Select-String -Pattern 'BUILD SUCCESSFUL|BUILD FAILED|FAILED'
if ($fail) { $fail | Select-Object -First 5 }
