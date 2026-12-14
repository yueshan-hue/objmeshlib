param(
  [string] $Log = 'E:\objdev\.ref\aaa-run6.log',
  [string] $Pattern = 'ObjMeshLib'
)
Select-String -Path $Log -Pattern $Pattern | ForEach-Object { $_.Line }
