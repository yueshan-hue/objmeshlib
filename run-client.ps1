# 启动开发期 Minecraft 客户端（gradle runClient）。
#
# 为什么不自建环境、而是转交 .ref\dev.ps1：
#   dev.ps1 会设好本机专用环境并强制 --offline，绕开两个已知坑——
#     1) D:\ 上的 JAVA_HOME 带着损坏的 lib/ct.sym，javac 拒绝任何 --release；改用 E:\jdk21。
#     2) 默认 GRADLE_USER_HOME 在非 ASCII 用户目录下，gradle 经 @argfile 起 worker 会找不到主类；改用 E:\gh2。
#   直接跑 gradlew 会中招，所以这里只做一层薄包装。
#
# 用法（PowerShell）：
#   .\run-client.ps1                 # 默认直连 preview 存档，配合 /objpreview 可无人值守复验预览
#   .\run-client.ps1 -World ''       # 进主菜单，自己手动选存档
#   .\run-client.ps1 -World 别的存档名 # 直连 runs/<别的存档名> 下已存在的存档
param(
    [string] $World = 'preview'
)

$dev = Join-Path $PSScriptRoot '.ref\dev.ps1'
if ($World) {
    & $dev runClient "-PquickWorld=$World"
} else {
    & $dev runClient
}
exit $LASTEXITCODE
