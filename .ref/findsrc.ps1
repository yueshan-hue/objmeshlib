$ErrorActionPreference = 'SilentlyContinue'
$roots = @('E:\gh2\caches', 'E:\1.21.1obj预览\build', 'E:\1.21.1obj预览\.gradle')
foreach ($r in $roots) {
  Get-ChildItem -Path $r -Recurse -Filter '*.jar' |
    Where-Object { $_.Name -match 'sources|client-full|joined' } |
    ForEach-Object { '{0}  {1:N1}MB' -f $_.FullName, ($_.Length / 1MB) }
}
