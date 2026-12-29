# ObjMeshLib

<p align="center">
  <img src="docs/assets/logo-256.png" alt="ObjMeshLib logo" width="96" height="96">
</p>

[![Minecraft](https://img.shields.io/badge/Minecraft-1.21.1-62B47C)](https://www.minecraft.net)
[![NeoForge](https://img.shields.io/badge/NeoForge-21.1.265-FB782C)](https://neoforged.net)
[![Java](https://img.shields.io/badge/Java-21-orange)](https://openjdk.org)
[![License](https://img.shields.io/badge/License-MIT-yellow)](src/main/resources/META-INF/neoforge.mods.toml)
[![Release](https://img.shields.io/github/v/release/yueshan-hue/objmeshlib?label=release&color=62B47C)](https://github.com/yueshan-hue/objmeshlib/releases/latest)

> [项目仓库](https://github.com/yueshan-hue/objmeshlib) · [下载已发布版本](https://github.com/yueshan-hue/objmeshlib/releases/latest)
>
> [1.4.1 发布说明](https://github.com/yueshan-hue/objmeshlib/releases/tag/v1.4.1) · [下载 objmeshlib-1.4.1.jar](https://github.com/yueshan-hue/objmeshlib/releases/download/v1.4.1/objmeshlib-1.4.1.jar)
> 将主 jar 放入 `mods/`，升级时先移出旧版。进入世界后按 **O** 打开模型预览。

面向 **NeoForge 1.21.1 / Minecraft 1.21.1 / Java 21** 的轻量底层 **OBJ / Blockbench `.bbmodel`**
加载与渲染前置库（library mod，modId `objmeshlib`）。对外只暴露 `net.objmeshlib.api.*`，
生产包提供 O 键模型预览和本机网页面板，聊天命令仅在开发环境注册。

- 解析：OBJ+MTL、Blockbench `.bbmodel`、`.geo.json`（Bedrock，含 box_uv 六面展开与 cube
  `inflate`/`mirror`/`uv_rotation`，兼容旧版 `geometry.<name>` 顶层布局）、原版 java model `.json`
  （含内嵌 base64 贴图自动解码注册）
- 缓存：按 `ResourceLocation` 常驻 VBO，顶点/显存跨实例共享
- 动画：本库自定义动画 JSON 的骨骼动画数学；`.bbmodel` 的 `animations[]` 内嵌动画自动接管
  （groups→骨骼、linear/step/catmullrom/bezier、`rotation_order`、逐骨骼 pivot）；
  GeckoLib / Bedrock 导出件走配对注册 `registerAnimation(animId, modelId)`——骨架取自
  `.geo.json` 的 `bones[]`，剪辑取自 `.animation.json`（`post`/`pre`/`vector` 三种关键帧包装、
  `lerp_mode`、`hold_on_last_frame`、全名 + 短名双登记），不依赖 GeckoLib；
  原版 `.json` 每个 `elements[]` → 合成骨骼，支持内嵌 `objmeshlib:animation`
- 动画编排 / 事件：`AnimationPlayer.playOverlay` / `onFinished` 叠加与播完回调；`AttackActions`
  样式→剪辑映射与连招；`AnimationEvent`（EFFECT / PARTICLE / SOUND / INSTRUCTION）与 `AnimationBuilder`
  时间轴指令，解析 bbmodel effects animator、Bedrock `particle_effects`/`sound_effects`/`timeline`
  及自定义 JSON `events`（库只做事件时机，不做伤害或命中判定）
- 渲染：网格渲染器 + 物品 / 方块实体 / 活体实体渲染桥（`ObjLivingEntityRenderer`，矩阵链逐项对齐
  GeckoLib）+ display 变换叠加 + 可持久化的调试配置（JSON）；`renderBatch` 同模多实例变换批处理；
  `ObjRenderOptions.uvScroll` 贴图滚动；`ObjTextureFilter` 控制内嵌贴图 mipmap / 各向异性（默认关）；
  平滑蒙皮可选 `SkinWeights` + `SkinWeightLoader`（CPU 混合，有权重时退回 CPU 路径）
- 方块声明：`assets/<ns>/objmeshlib/blockstates/*.json`（`variants` / `multipart`，`when` 支持原版 OR/AND 嵌套）
- 扩展：格式分派走 `api.load.IModelParser` SPI（`supports(ResourceLocation)` / `parse(...)`），
  新增一种文件格式只需实现该接口并 `ObjMeshLib.registerParser(...)`，不改库核心
- 模型预览：聊天命令 `/objpreview` 仅 `!FMLEnvironment.production` 注册（浏览、定格动画、截帧、诊断网格）；
  配套 **O 键游戏内操控界面**（不暂停游戏的左侧窄栏，dev 与生产包均可用）与本机网页控制面板
  （只绑 `127.0.0.1`、需 128 bit 随机令牌，可在配置文件关闭），三者共用同一状态与命令分派；
  `place` 可把当前模型连 MTL / PNG 依赖存成**世界副本**（写进存档 `data/objmeshlib/`，重进世界自动还原，
  支持 free / block 两种落位与结构组整组平移；只是渲染期装饰，无碰撞无 Loot）

> **接入方式**：库自身不注册任何模型 / 方块 / 物品，也不扫描命名空间。所有模型由调用方在
> 自己的客户端初始化里显式登记：`ObjMeshLib.register(ResourceLocation)`（id 就是资源包真实
> 路径，必须带扩展名）。专用服务端上这些登记只留在侧安全的待发队列，`meshes()` 返回 no-op，
> 整个启动过程不加载任何客户端类。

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
│   ├── api/        # 对外稳定契约（mesh / anim / render / debug / math / load）
│   └── internal/   # 实现细节（obj/bb/load/anim 解析器、gpu、client 装配；含本机回环 client/preview），@ApiStatus.Internal，禁止被外部引用
├── src/main/resources/
│   ├── META-INF/neoforge.mods.toml
│   └── assets/objmeshlib/textures/{white.png,logo.png}  # 仅库自用占位纹理与图标（不带任何模型 / 示例资产）
├── docs/接入教程.md / docs/ROADMAP.md    # 使用方接入指南（含 FAQ）与版本路线图
├── examples/objmeshlib-consumer/  # 使用方示例 mod（libs/ 带库 jar，离线可构建；含内嵌动画演示）
├── examples/aaa/                  # 外部验收 mod（命名空间 aaa：OBJ + 原版 JSON + bbmodel 动画 + GeckoLib geo/animation + 实体桥 A/B）
├── tools/        # 离线校核台（无头解析 + 逐帧采样 + 规则判据）与 MCP 门面（8 工具），不进发布产物，见 tools/README.md
├── run-client.ps1 / run-server.ps1                     # 根目录启动脚本（薄包装 dev.ps1）
├── runs/         # 客户端游戏目录（-PquickWorld 直连 runs/saves/<名>）
└── .ref/         # 本机开发工具链（PowerShell 脚本 + mc 参考源码等），非运行时依赖
```

---

## 构建与运行

安装 JDK 21，在仓库根目录执行 `.\gradlew.bat build releaseZip`。主包、源码、Javadoc 和安装压缩包都在 `build/libs/`。
首次构建需要联网获取 Gradle、NeoForge 和 Minecraft 依赖。缓存齐全后可加 `--offline`。
离线模式也会优先查找可选的本地 Maven 镜像 `.gradle/objmeshlib-maven/`，镜像和缓存均不随仓库分发。

下表使用本机脚本 `.ref/dev.ps1`，预设 `E:\objdev`、`E:\jdk21`、`E:\gh2` 和 `--offline`。
构建 `examples/aaa` 还需将适用于 NeoForge 1.21.1 的 GeckoLib 4.9.3 放到 `examples/aaa/libs/geckolib-4.9.3.jar`，仅示例使用。

| 目的 | 命令 |
|---|---|
| 编译 | `.\.ref\dev.ps1 compileJava` |
| 打库 jar（产物 `build/libs/objmeshlib-1.4.1.jar`） | `.\.ref\dev.ps1 jar` |
| 出发布三件（jar + `-sources.jar` + `-javadoc.jar`） | `.\.ref\dev.ps1 assemble` |
| 完整构建并打包发布 ZIP | `.\.ref\dev.ps1 build releaseZip` |
| 起客户端（生产内容为空，仅跑测试存档；开发环境另挂 `/objpreview` 预览命令，全环境均启 O 键操控界面与本机回环预览面板） | `.\run-client.ps1` |
| 起服务端（`runs/server`，`--nogui`） | `.\run-server.ps1` |
| 数据生成 | `.\.ref\dev.ps1 runData` |
| 编译使用方示例 mod | `.\.ref\consumer.ps1 compileJava` |
| 跑示例客户端（自动 give 武器 + 隔 1 秒连拍两张） | `.\.ref\consumer.ps1 runClient -PquickWorld=New_World -PdevAutoShot` |
| 编译 / 跑外部验收 mod | `.\.ref\devproj.ps1 -ProjectDir E:\objdev\examples\aaa compileJava` / `.\.ref\aaarun.ps1` |
| 外部验收 mod 起专用服（验证服务端零客户端类） | `.\.ref\devproj.ps1 -ProjectDir E:\objdev\examples\aaa runServer` |
| 跑实体桥 A/B 取证（与 GeckoLib 左右对照，需 `examples/aaa/libs/geckolib-*.jar`） | `.\.ref\aaaabrun.ps1 -Log E:\objdev\.ref\aaa-ab-runN.log`（= `runClient -PquickWorld=AaaTest -PabTest`，跑完自动退客户端以释放存档锁） |

示例工程 `examples/objmeshlib-consumer` 是一个独立 ModDevGradle 工程，只靠 `libs/` 里的库 jar 接入；
它的 `sword.bbmodel` 里写了一段 `animations[]`（2 秒循环的 `idle`），所以同时演示了
「内嵌动画零配置接管」：日志里会打 `clips=[idle] playing=idle`，两张连拍可用
`.ref/shotdiff.ps1` 做像素比对（实测手持区域变化 15.2%，背景区域 0%）。

IDE 侧（`.vscode/launch.json`）另有 **Client / Data / Server** 三个运行配置，走 `devlaunch.Main + @argfile`，
其中 Server 需先跑过 `prepareServerRun` 生成 `build/moddev/serverRun*` 参数文件（`run-server.ps1` 会自动触发）。

**首次起服务端需人工同意 EULA**：`runServer` 会在 `runs/server/eula.txt` 生成 `eula=false` 并退出，
需你手动改成 `eula=true`（这等于代表你接受 Mojang EULA，脚本不代签）。

---

## 验收自证（无人值守）

`examples/aaa` 是一个只 import `net.objmeshlib.api` 的外部 mod，带 `-PdevShot` 跑客户端时，
`AaaDevProbe` 会在进世界后自动摆下方块、打印库诊断（`registered` / `loaded` / `failed` /
`uploadedMeshes` / `generation` / BE 渲染调用次数）、抓帧缓冲截图，然后依次完成：
临时移走 `foo.obj` 并重载（应只出 missing model + 一条 warn，不崩）→ 还原并连续两次重载
（模型不重、不丢、不泄漏）。这是作者自测工具，不影响库的正常对外行为。

同一个 mod 用 `devproj.ps1 -ProjectDir E:\objdev\examples\aaa runServer` 起专用服：
日志出现 `AAA Acceptance Test` + `ObjMeshLib <当前库版本>` 且 `Done (8.302s)!`，
整个启动链没有一条 `net.minecraft.client` 引用或异常——即「使用方 mod + 库 jar」
在服务端也能安全加载（验收 C 的加强版证据）。

动画（内嵌骨骼动画）由同一个 probe 一并取证：静态序列后它会摆下第三个方块
`aaa:block/anim`（`anim.bbmodel`，真实工程样本：10 分组骨骼、working 剪辑 20 关键帧、
4 秒循环、贴图全内嵌），自动播放 `working` 并连拍三帧；`.ref/animdiff.ps1` 做帧间像素差
——实测运动帧间 2.8–5.8%、stop 后回绑定姿态差 9.8%、**F3+T 重载换代后再连拍仍有 3.6%
差异**：动画缓存换代后 `ObjInstance.player()` 自动重建并把剪辑接回去，画面继续动。
日志侧 `diagAnim` 打印 `bones=11 / clips=[...] / current=... / animationTime` 推进。

GeckoLib 通路用同一套 probe 取证（真实导出件 `coffin.geo.json` + `coffin.animation.json`）：
先实时推进一轮确认不是 20 倍速，再 `pause()` + `setTime()` 把 open 的 0.6/1.05/1.5s 与
close 的 0.5/1.0s 逐一定格，五个相位的 `lid` 骨骼欧拉角/位移与对 JSON 关键帧手算的
线性插值值**逐位吻合**（末帧 `rot=(0,0,-50) pos=(3,-19,0)`）；`bones=9` 等于 `bones[]` 条目数，
`chest_entity` 的乱序关键帧（`7200` 写在最前）与 `pre`/`post` 双把手也都按声明处理。

**实体渲染桥（1.4.0）**拿 GeckoLib 做了游戏内对撞，跑法
`gradlew runClient -PquickWorld=<存档名> -PabTest`（GeckoLib 4.9.3 作为 classpath mod 装进
`examples/aaa/libs`）。同一片空地三只同种怪：GeckoLib 渲染一只、本桥 geo 一只、本桥 `.bbmodel` 一只，
同一份 `coffin.geo.json`（日志坐实 `coffinHash gl=704cbdab3ccb5adb obj=704cbdab3ccb5adb`），
姿态由探针逐帧写死。主判据是**模型矩阵的 3×3 线性部分**（两只共享相机旋转，线性部分相等 ⇔
本地变换链相等），十个相位（朝前 / 朝北 / 朝西 / 朝东 / 行走 yaw 插值 / 死亡 1·6·12·20 刻 /
幼体缩放）均 `linear maxdiff=0.000000`；镜像空间单独判（`GEO_EQUIVALENT` 与
`BLOCKBENCH_PROJECT` 各自 `mirrorMaxdiff=0.000000 PASS`）。另有一组**同位单飞**截图取证：把 GL 与本桥
两只轮流传到完全相同的世界坐标（传送必须走服务端，否则被原版每 400 刻一次的防飘移 teleport 包
拉回），两张截图取同一区域逐像素比，模型包围盒内 `diff=0/4968`——排除掉两只并排时约 19°
观察角差带来的透视视差。完整数字与推导见 `docs/ROADMAP.md` 1.4.0 §1.3。

**不靠游戏的取证走 `tools/`**：`tools\objtools.ps1 parse|audit|pair|selftest` 直接把仓库编译出来的
库类挂在无头 `ResourceManager` 上过真实解析链（秒级，不起客户端、不建 GL 上下文）；
同一套判据另有一个 stdio JSON-RPC 门面 `tools\mcp-server.cmd`，让外部 AI 能按结构体调
`inspect_model` / `sample_animation` / `verify_pack` / `compare_assets` 等 8 个工具做模型动画校核。
回归两条通路：`tools\objtools.ps1 selftest`（126 条，含放置落盘 59 条）与 `tools\mcp-smoke.ps1`（起一次真实 MCP 会话，
22 条断言）。工具层自身的口径与坑位记在 `tools/README.md`。

**1.4.0 工作区验收**（12/29）在 NeoForge 21.1.265 的单人测试存档副本中完成。
O 键面板通过了目录扫描、候选切换、命令框回车、滚动与复位、动画定格和关闭检查。
同一路径替换 PNG 并重载后，OBJ 模型贴图由粉色变为绿色。开发命令、网页接口、攻击连招与事件分派均已验证。
这次测试检查的是事件类型、顺序和回调，具体的粒子、音效和伤害仍由使用方实现。

**1.4.1 工作区验收**（12/29）用库自带 dev 客户端跑了**两个独立进程**的副本取证：第一轮归组放三件
（两件 `block` + 一件定格 `prep @0.5s` 的 `.bbmodel`）后整组平移 (3,0,2)，第二轮重进同一存档核对
编号、坐标、落位模式与组名，再走 `retag` / 限定组 `movegroup` / `unplace`。两轮 14 + 38 条断言全绿，
磁盘侧同时核到依赖随件与旧记录缺键兼容。逐条记录见 `docs/ROADMAP.md`「预览副本持久化」一节
与 `.ref/tmp/place-evidence/`。

**直接预览本地模型**　进入世界后按 `O`，在「模型」页粘贴文件或目录路径，点击「打开」。
支持 OBJ、BBModel、Geo JSON 和原版模型 JSON。OBJ 按 `mtllib` 与 `map_Kd` 读取本地 MTL 和 PNG。
使用滚轮翻页，底部命令框可输入 `scale 2` 等命令。完整用法见 [接入教程 §13.2](docs/接入教程.md)。

---

## 已知限制

- **实体桥不继承 `LivingEntityRenderer`**（与 GeckoLib 同做法），所以原版那条路上的
  `RenderLivingEvent.Pre/Post` 在本库实体上**不会触发**；等价时机请用 `beforeModel` / `afterModel`。
  命名牌 / 牵绳 / 阴影都照常（靠末尾的 `super.render(...)` 与 `EntityRenderDispatcher` 白拿）。
  详见 `docs/接入教程.md` §11。
- **BBModel 动画只到骨骼级**：`.bbmodel` 的 `animations[].animators` 按「分组 / 元素 = 一根刚性
  骨骼」播放，顶点级权重蒙皮（`groups[].mode:"weighted"`）不会还原——这类分组只整体动，
  不会产生逐顶点的平滑变形。
- BBModel 的 `box_uv:true`：Blockbench 已把盒展开结果烘焙进 `faces[].uv`，直接采用即可，
  无需二次展开（只在 debug 级别记一条说明）。
- `.bbmodel` 支持 `visibility` 显隐通道，忽略 `anim_time_update`、`rotation_global` 和 `quaternion_interpolation`。
- `.animation.json` 的 Molang 支持部分 `math.*` 函数和 `query.anim_time`，装载时按 20 Hz 采样。
  无法求值的分量按 0 处理并记录警告。贝塞尔曲线在装载时按 24 步烘焙为线性子帧。
- `.geo.json` 的 cube `uv` 吃三种形态：数组 `[u,v]`（盒展开 box_uv，矩形表照 GeckoLib
  `BakedModelFactory.Builtin#buildQuad`、尺寸向下取整，与 Blockbench `Cube.updateUV` 的 face_list
  逐矩形等价）、逐面对象（`uv` / `uv_size` / `uv_rotation`，负 `uv_size` 即翻转）、缺省（整张贴图）。
  `inflate`（三轴同值外扩，cube 缺省时继承骨骼）只动几何不动 UV；`mirror` **两种形态都生效**
  ——它决定 ring 落在哪个物理平面（盒展开只换东西，逐面还互换 up/down 帽面；该分歧来自 GeckoLib
  `verticesForQuad` 的 `mirror && !boxUv`），且按 **GeckoLib 口径只认 cube 级值、不继承
  `bones[].mirror`**（`GeoBone.getMirror()` 全库无调用点），仅在「bone mirror 为真且 cube 未写 mirror」
  时与 Blockbench 重导入结果分歧——本库的视觉基准是 GeckoLib 渲染。`uv_rotation` 只在逐面形态
  生效（盒展开分支 GeckoLib 硬写 `Rotation.NONE`），越界值走它的绝对值取整容错。以上不是推断：
  `.ref/glpair.ps1` 拿真实 `geckolib-neoforge-1.21.1-4.9.3.jar` 无头烘焙对撞 20 例全绿，BR_RP 451 件
  语料的 14168 个面环逐角零差异。坐标惯例已
  **用成对导出件实证**：Blockbench 导出 geo 时把工程绕 X 镜像一次（cube 坐标、骨骼 `pivot`、
  动画旋转分量同步跟着镜像，而 Z 不镜像），本库对几何 / 骨架 / 动画一律**原样取值**，与 GeckoLib
  读同一份文件等价；代价是同一资产的 `.bbmodel` 版与 `.geo.json` 版会左右相反，属导出器
  行为而非解析缺陷（详 `docs/接入教程.md` §7.1 与 FAQ Q15）。
- 旧版 geo 顶层布局（`geometry.<对象名>` + 顶层 `texturewidth/textureheight`，没有
  `minecraft:geometry` 数组）：**本库已兼容**，`GeoJsonParser` 会把它归一成带 `description`
  的现代形态再走原通路；GeckoLib 的 `GeoJsonParser` 仍硬性要求 `minecraft:geometry[]`，
  451 件真实语料里唯一如此的那件（`custom_skeleton_horse.geo.json`）在 GeckoLib 侧抛
  `ArrayIndexOutOfBoundsException`。两者在此处不再同向拒收，本库是解析能力的超集。
- 开了 `convertToMinecraftSpace()`（Z 轴镜像）时，动画欧拉角走的是与顶点侧同一个共轭
  换算（`C·R·C`，即 `(-x, -y, z)`），所以镜像工程里的旋转与 Blockbench 预览方向一致；
  该换算只覆盖 Z 镜像本身，不改变 Blockbench 的角度正负约定。

---

## 许可

MIT（见 `src/main/resources/META-INF/neoforge.mods.toml`）。

## 1.4.1 新增

只动 `internal/client/preview` 与 `internal/obj`，`net.objmeshlib.api.*` 契约零改动；
副本是**渲染期的世界装饰**，没有碰撞、没有 Loot、不参与红石，不是玩法层的方块实体系统。

- **世界副本落盘**：`place [free|block] [x y z]` 把当前模型连 `mtllib` / `map_Kd` 引用的 MTL 和 PNG 一起
  写进 `<存档>/data/objmeshlib/<维度名哈希>/<12 位十六进制 id>/`（联机走 `config/objmeshlib/servers/<服务器 ip 哈希>/`），
  重进世界自动还原；`placements` 列编号，`unplace <编号>` 移除并把目录改名 `.removed-<id>` 保留，不递归删存档。
- **双落位模式**：`free` = 原样世界坐标；`block` = `snap(x,y,z) = (floor(x)+0.5, floor(y), floor(z)+0.5)`，
  幂等且负坐标正确，重启后仍贴方块网格；模式随每条副本落盘。
- **结构组**：`group` / `groups` / `movegroup <dx dy dz> [名字]` / `removegroup` / `retag`，
  多方块结构一批件当一个东西摆；组只是 settings 里的标签（不进目录名、不参与路径），限长 48、比较不分大小写。
- **每副本动画快照**：`animate` / `animSpeed` / `animTime` / `clipName` 随记录落盘，副本各自续播或定格；
  **不做**绑定实体跟随、不做多剪辑状态机。
- **三个入口同源**：O 键界面新增「放方块格 / 放自由位 / 副本 / 归组 / 整组平移」控件，网页面板新增「世界副本」卡片，
  与聊天命令共用 `PreviewCommands` 白名单和 `ModelPreview` 状态；`LooseObjLoader` 新增 `assetRoot()` 与依赖回调，
  保存副本时沿用解析器的目录边界与相对路径。
- **旧记录兼容**：缺 `placeMode` 读成 `free`、缺 `group` 读成散件；读不出的字段形状丢弃而不抛，
  不让一条坏记录带崩整份存档。
- **离线校核**：新增 `tools\place-check.ps1`（`PlacementStoreChecks` 借库的包私有类跑 59 条断言）。

## 1.4.0 新增

在 Minecraft 1.21.1、NeoForge 21.1.265、Java 21 环境下，开发客户端通过 18 项检查，正式客户端通过 19 项检查。
两轮均使用单人存档副本，覆盖模型选择、贴图重载、动画定格与截图。正式客户端还确认了 `/objpreview` 未注册。

- **实体渲染桥**：`ObjLivingEntityRenderer`（构造期 `ModelSpace` 声明、`beforeModel` / `afterModel` 钩子、护甲挂点复用同一基类）；与 GeckoLib 的游戏内 A/B 取证见上文「验收自证」。
- **方块声明式通路**：`assets/<ns>/objmeshlib/blockstates/<id>.json` + `ObjBlockMeshes.bind` + `ObjBlockEntityRenderer`；`when` 补齐原版 `OR` / `AND` 嵌套与属性值数组。
- **动画叠加层**：`AnimationPlayer.playOverlay` / `stopOverlay`；默认覆盖层，`setOverlayAdditive(true)` 为增量叠加。
- **播完回调**：`onFinished(CompletionListener)`，base / overlay 分层触发。
- **原版 JSON 动画**：`elements[]` → 合成骨骼；内嵌 `objmeshlib:animation`（format_version:1）。
- **攻击方式 / 特效 / 特殊动作**（additive，不改默认播放）：`AttackActions`、`AnimationEvent`（EFFECT / PARTICLE / SOUND / INSTRUCTION）、`ObjInstance.onAnimationEvent`、`AnimationBuilder.instruction`、Bedrock `timeline` 与 BB timeline 通道。
- **性能与蒙皮**（1.5.0 滚动项已提前落地）：`renderBatch` 变换批处理、CPU 线性混合蒙皮 `SkinWeights` + `SkinWeightLoader`、`ObjRenderOptions.uvScroll`、`ObjTextureFilter` mipmap / 各向异性开关。
- **离线校核台**：bbmodel 内嵌贴图不再误报 `texture_missing`；新增 `tools/` 无头判据与 MCP 门面（8 工具）。
- **模型预览**：`/objpreview` 聊天命令仅 `!FMLEnvironment.production` 注册；O 键游戏内操控界面（可在「控制 → ObjMeshLib」改键）与本机网页控制面板 dev / 生产包均可用，三者共用 `ModelPreview` 状态与 `PreviewCommands` 白名单；网页只绑 `127.0.0.1`、128 bit 随机令牌鉴权，完整地址写进客户端日志与 `config/objmeshlib_preview_web.json`（写 `"enabled": false` 可关闭）。
