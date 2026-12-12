# Dumps the preview / loader related lines from the client log so the geometry
# statistics (groups, triangles, bounds) can be read without opening the game.
param(
    [string]$Log = 'E:\objdev\runs\logs\latest.log',
    [string]$Pat = 'objmeshlib|preview|bbmodel|Probe|probe',
    [int]$Tail = 60
)
Select-String -Path $Log -Pattern $Pat |
    Select-Object -Last $Tail |
    ForEach-Object { Write-Output $_.Line }
