# Dev entry for gradle on this machine. Two environment problems have to be dodged:
#  1) JAVA_HOME (D:\) ships a damaged lib/ct.sym -> javac rejects every --release,
#     which kills neogradle-dev-runtime's "recompile" node. Use E:\jdk21 instead.
#  2) The default GRADLE_USER_HOME sits under a non-ASCII profile path; gradle starts
#     its worker daemon through an @argfile there and the main class then cannot be
#     found. E:\gh2 is a private home whose downloads are junctions back to the real
#     cache, but whose neoformruntime intermediate_results starts clean (that shared
#     directory had several half-broken transformSources records in it.
param(
  [Parameter(Position = 0, ValueFromRemainingArguments = $true)]
  [string[]] $Tasks = @('compileJava')
)

$env:JAVA_HOME = 'E:\jdk21'
$env:GRADLE_USER_HOME = 'E:\gh2'
$env:Path = 'E:\jdk21\bin;' + $env:Path
$env:JAVA_TOOL_OPTIONS = '-Duser.language=en -Duser.country=US'

Set-Location 'E:\objdev'
if (-not $Tasks) { $Tasks = @('compileJava') }
& .\gradlew.bat @Tasks --offline --console=plain
exit $LASTEXITCODE
