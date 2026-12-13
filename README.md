# ObjMeshLib

[![Minecraft](https://img.shields.io/badge/Minecraft-1.21.1-62B47C)](https://www.minecraft.net)
[![NeoForge](https://img.shields.io/badge/NeoForge-21.1.265-FB782C)](https://neoforged.net)
[![Java](https://img.shields.io/badge/Java-21-orange)](https://openjdk.org)
[![License](https://img.shields.io/badge/License-MIT-yellow)](src/main/resources/META-INF/neoforge.mods.toml)
[![Release](https://img.shields.io/github/v/release/yueshan-hue/objmeshlib?label=release&color=62B47C)](https://github.com/yueshan-hue/objmeshlib/releases/latest)

> 仓库：**https://github.com/yueshan-hue/objmeshlib**  
> 取成品的 jar：https://github.com/yueshan-hue/objmeshlib/releases/latest （`objmeshlib-1.1.0.jar` 单个文件即可运行）

面向 **NeoForge 1.21.1 / Minecraft 1.21.1 / Java 21** 的轻量底层 **OBJ / Blockbench `.bbmodel`**
加载与渲染前置库（library mod，modId `objmeshlib`）。对外只暴露 `net.objmeshlib.api.*`，
**生产环境不往游戏里塞任何界面**。

- 解析：OBJ+MTL、Blockbench `.bbmodel`、`.geo.json`（Bedrock）、原版 java model `.json`
  （含内嵌 base64 贴图自动解码注册）
- 缓存：按 `ResourceLocation` 常驻 VBO，顶点/显存跨实例共享
- 动画：本库自定义动画 JSON 的骨骼动画数学；`.bbmodel` 的 `animations[]` 内嵌动画自动接管
  （groups→骨骼、linear/step/catmullrom/bezier、`rotation_order`、逐骨骼 pivot）
- 渲染：网格渲染器 + 物品/实体渲染辅助 + display 变换叠加 + 游戏内调试接口
- 挂点：**一份 JSON 就能把模型拿在手上 / 穿在身体骨骼上并着色**（`kind=held` / `kind=armor`），
  使用方零 Java 代码；开发期按 K 开游内挂点编辑器边拖边看（见接入教程 §9）

> **想把 ObjMeshLib 作为你模组的前置库？** 看 👉 **[接入教程](docs/接入教程.md)**

---

## 技术栈

| 项 | 值 |
|---|---|
| Minecraft | 1.21.1 |
| NeoForge | 21.1.265（`versionRange [21.1.0,)`） |
| Java | 21 toolchain |
| 构建插件 | ModDevGradle 2.0.144 |
| 额外依赖 | 仅 `org.jetbrains:annotations`（JOML/Gson/Guava 由 NeoForge 传递提供） |

---

## 目录结构

```
.
├── build.gradle / settings.gradle / gradle.properties   # ModDevGradle 单模块工程
├── src/main/java/net/objmeshlib/
│   ├── api/        # 对外稳定契约（mesh / anim / render / debug / math）
│   └── internal/   # 实现细节（obj/bb 解析器、gpu、client 预览等），禁止被外部引用
├── src/main/resources/
│   ├── META-INF/neoforge.mods.toml
│   └── assets/objmeshlib/        # 自带示例：beacon.obj/.mtl、animations/example/beacon.json、white.png
├── docs/接入教程.md               # 使用方接入指南（含 FAQ）
├── examples/objmeshlib-consumer/  # 使用方示例 mod（libs/ 带库 jar，离线可构建；含内嵌动画演示）
├── run-client.ps1 / run-server.ps1                     # 根目录启动脚本（薄包装 dev.ps1）
├── runs/         # 客户端游戏目录（-PquickWorld 直连 runs/saves/<名>）
└── .ref/         # 本机开发工具链（PowerShell 脚本 + mc 参考源码等），非运行时依赖
```

---

## 构建与运行（本机）

> 本仓库的 gradle 入口统一走 **`.ref/dev.ps1`**：它会设好本机专用环境
> （`JAVA_HOME=E:\jdk21`、`GRADLE_USER_HOME=E:\gh2`、强制 `--offline`），
> 绕开两个已知坑——D:\ 上损坏的 JDK `lib/ct.sym`、以及非 ASCII 用户目录下的 gradle worker `@argfile`。
> 直接跑 `gradlew` 会中招。

| 目的 | 命令 |
|---|---|
| 编译 | `.\.ref\dev.ps1 compileJava` |
| 打库 jar（产物 `build/libs/objmeshlib-1.1.0.jar`） | `.\.ref\dev.ps1 jar` |
| 起客户端（默认直连 `preview` 存档，无人值守复验预览） | `.\run-client.ps1` |
| 起客户端（进主菜单自选存档） | `.\run-client.ps1 -World ''` |
| 起服务端（`runs/server`，`--nogui`） | `.\run-server.ps1` |
| 数据生成 | `.\.ref\dev.ps1 runData` |
| 编译使用方示例 mod | `.\.ref\consumer.ps1 compileJava` |
| 跑示例客户端（自动 give 武器 + 隔 1 秒连拍两张） | `.\.ref\consumer.ps1 runClient -PquickWorld=New_World -PdevAutoShot` |

示例工程 `examples/objmeshlib-consumer` 是一个独立 ModDevGradle 工程，只靠 `libs/` 里的库 jar 接入；
它的 `sword.bbmodel` 里写了一段 `animations[]`（2 秒循环的 `idle`），所以同时演示了
「内嵌动画零配置接管」：日志里会打 `clips=[idle] playing=idle`，两张连拍可用
`.ref/shotdiff.ps1` 做像素比对（实测手持区域变化 15.2%，背景区域 0%）。

IDE 侧（`.vscode/launch.json`）另有 **Client / Data / Server** 三个运行配置，走 `devlaunch.Main + @argfile`，
其中 Server 需先跑过 `prepareServerRun` 生成 `build/moddev/serverRun*` 参数文件（`run-server.ps1` 会自动触发）。

**首次起服务端需人工同意 EULA**：`runServer` 会在 `runs/server/eula.txt` 生成 `eula=false` 并退出，
需你手动改成 `eula=true`（这等于代表你接受 Mojang EULA，脚本不代签）。

---

## 开发期预览（自证工具）

作为 mod 运行于 dev 环境时，会挂载 `/objpreview` 世界内预览命令：把磁盘上的 `.bbmodel` 或资源包里的
网格直接画到玩家视线前，自动截帧 + 探针像素统计，方便核对模型是否正确上屏。动画同样能在游戏内逐帧取证：
`clips` / `clip` / `atime` 拖时间轴，`asweep 0 2 4 6 8` 按秒数逐一定格截帧（也能把 `animSweep`
直接写进 `config/objmeshlib_preview.json`，让客户端无人值守跑完整条曲线）。详见
[接入教程 §10](docs/接入教程.md)。这是作者自测工具，不影响库的正常对外行为。

---

## 已知限制

- **BBModel 动画只到骨骼级**：`.bbmodel` 的 `animations[].animators` 按「分组 / 元素 = 一根刚性
  骨骼」播放，顶点级权重蒙皮（`groups[].mode:"weighted"`）不会还原——这类分组只整体动，
  不会产生逐顶点的平滑变形。
- BBModel 的 `box_uv:true`：Blockbench 已把盒展开结果烘焙进 `faces[].uv`，直接采用即可，
  无需二次展开（只在 debug 级别记一条说明）。
- 动画里的 Molang 与全局开关字段（`anim_time_update`、`rotation_global`、
  `quaternion_interpolation`、`visibility` 通道）不参与计算，忽略时记 debug 日志。
- 开了 `convertToMinecraftSpace()`（Z 轴镜像）时，动画欧拉角走的是与顶点侧同一个共轭
  换算（`C·R·C`，即 `(-x, -y, z)`），所以镜像工程里的旋转与 Blockbench 预览方向一致；
  该换算只覆盖 Z 镜像本身，不改变 Blockbench 的角度正负约定。

---

## 许可

MIT（见 `src/main/resources/META-INF/neoforge.mods.toml`）。
