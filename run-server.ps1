# 启动开发期 dedicated server（gradle runServer）。
#
# 同 run-client.ps1：环境交给 .ref\dev.ps1（E:\jdk21 / E:\gh2 / --offline），此处只做薄包装。
# 服务端游戏目录在 build.gradle 里设成了 runs\server，且带 --nogui（日志直接打在终端）。
#
# 首次启动需人工确认（属人审范畴，脚本不代跑）：
#   NeoForge 服务端第一次跑会在 runs\server 生成 eula.txt 并因未同意而直接退出、打印提示。
#   需要你自己把该文件改成 eula=true —— 这等于代表你接受 Mojang EULA，不能由脚本代签。
#   改完后再跑本脚本即可正常开服。
#
# 用法（PowerShell）：
#   .\run-server.ps1
$dev = Join-Path $PSScriptRoot '.ref\dev.ps1'
& $dev runServer
exit $LASTEXITCODE
