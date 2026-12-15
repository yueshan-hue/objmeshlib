# ObjMeshLib

[![Minecraft](https://img.shields.io/badge/Minecraft-1.21.1-62B47C)](https://www.minecraft.net)
[![NeoForge](https://img.shields.io/badge/NeoForge-21.1.265-FB782C)](https://neoforged.net)
[![Java](https://img.shields.io/badge/Java-21-orange)](https://openjdk.org)
[![License](https://img.shields.io/badge/License-MIT-yellow)](src/main/resources/META-INF/neoforge.mods.toml)
[![Release](https://img.shields.io/github/v/release/yueshan-hue/objmeshlib?label=release&color=62B47C)](https://github.com/yueshan-hue/objmeshlib/releases/latest)

> 仓库：**https://github.com/yueshan-hue/objmeshlib**  
> 取成品的 jar：https://github.com/yueshan-hue/objmeshlib/releases/latest （`objmeshlib-1.3.0.jar` 单个文件即可运行）

面向 **NeoForge 1.21.1 / Minecraft 1.21.1 / Java 21** 的轻量底层 **OBJ / Blockbench `.bbmodel`**
加载与渲染前置库（library mod，modId `objmeshlib`）。对外只暴露 `net.objmeshlib.api.*`，
**生产环境不往游戏里塞任何界面**。

- 解析：OBJ+MTL、Blockbench `.bbmodel`、`.geo.json`（Bedrock）、原版 java model `.json`
  （含内嵌 base64 贴图自动解码注册）
- 缓存：按 `ResourceLocation` 常驻 VBO，顶点/显存跨实例共享
- 动画：本库自定义动画 JSON 的骨骼动画数学；`.bbmodel` 的 `animations[]` 内嵌动画自动接管
  （groups→骨骼、linear/step/catmullrom/bezier、`rotation_order`、逐骨骼 pivot）；
  GeckoLib / Bedrock 导出件走配对注册 `registerAnimation(animId, modelId)`——骨架取自
  `.geo.json` 的 `bones[]`，剪辑取自 `.animation.json`（`post`/`pre`/`vector` 三种关键帧包装、
  `lerp_mode`、`hold_on_last_frame`、全名 + 短名双登记），不依赖 GeckoLib
- 渲染：网格渲染器 + 物品 / 方块实体渲染辅助 + display 变换叠加 + 可持久化的调试配置（JSON）
- 扩展：格式分派走 `api.load.IModelParser` SPI（`supports(ResourceLocation)` / `parse(...)`），
  新增一种文件格式只需实现该接口并 `ObjMeshLib.registerParser(...)`，不改库核心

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
│   └── internal/   # 实现细节（obj/bb/load 解析器、gpu、client 装配），@ApiStatus.Internal，禁止被外部引用
├── src/main/resources/
│   ├── META-INF/neoforge.mods.toml
│   └── assets/objmeshlib/textures/white.png   # 仅库内部用的白色占位纹理（不带任何模型 / 示例资产）
├── docs/接入教程.md               # 使用方接入指南（含 FAQ）
├── examples/objmeshlib-consumer/  # 使用方示例 mod（libs/ 带库 jar，离线可构建；含内嵌动画演示）
├── examples/aaa/                  # 外部验收 mod（命名空间 aaa：OBJ + 原版 JSON + bbmodel 动画 + GeckoLib geo/animation）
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
| 打库 jar（产物 `build/libs/objmeshlib-1.3.0.jar`） | `.\.ref\dev.ps1 jar` |
| 出发布三件（jar + `-sources.jar` + `-javadoc.jar`） | `.\.ref\dev.ps1 assemble` |
| 起客户端（库本体已不带任何演示内容，仅用于跑测试存档） | `.\run-client.ps1` |
| 起服务端（`runs/server`，`--nogui`） | `.\run-server.ps1` |
| 数据生成 | `.\.ref\dev.ps1 runData` |
| 编译使用方示例 mod | `.\.ref\consumer.ps1 compileJava` |
| 跑示例客户端（自动 give 武器 + 隔 1 秒连拍两张） | `.\.ref\consumer.ps1 runClient -PquickWorld=New_World -PdevAutoShot` |
| 编译 / 跑外部验收 mod | `.\.ref\devproj.ps1 -ProjectDir E:\objdev\examples\aaa compileJava` / `.\.ref\aaarun.ps1` |
| 外部验收 mod 起专用服（验证服务端零客户端类） | `.\.ref\devproj.ps1 -ProjectDir E:\objdev\examples\aaa runServer` |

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

---

## 已知限制

- **BBModel 动画只到骨骼级**：`.bbmodel` 的 `animations[].animators` 按「分组 / 元素 = 一根刚性
  骨骼」播放，顶点级权重蒙皮（`groups[].mode:"weighted"`）不会还原——这类分组只整体动，
  不会产生逐顶点的平滑变形。
- BBModel 的 `box_uv:true`：Blockbench 已把盒展开结果烘焙进 `faces[].uv`，直接采用即可，
  无需二次展开（只在 debug 级别记一条说明）。
- 动画里的 Molang 与全局开关字段（`anim_time_update`、`rotation_global`、
  `quaternion_interpolation`、`visibility` 通道）不参与计算，忽略时记 debug 日志。
  GeckoLib 导出件里的 Molang 分量同样**不求值**：能拆出数字的分量照用，整帧都是表达式则
  丢该帧（沿用绑定姿态），并汇总成一条带来源 id 的 warn。
- `.animation.json` 里的**贝塞尔关键帧**（`"lerp": false` 带 `pre`/`post` 控制点）不烘曲线，
  本版本按线性近似并汇总告警一条；`lerp_mode` 的 `linear` / `catmullrom` / `step` 逐帧生效。
  与 `.bbmodel` 通路不同，那边会在装载期把贝塞尔采成 24 步密集点（§6.3）。
- `.geo.json` 的 cube `inflate` / `mirror` 字段未参与烘焙（几何仍按原始尺寸出）。坐标惯例已
  **用成对导出件实证**：Blockbench 导出 geo 时把工程绕 X 镜像一次（cube 坐标、骨骼 `pivot`、
  动画旋转分量同步跟着镜像，而 Z 不镜像），本库对几何 / 骨架 / 动画一律**原样取值**，与 GeckoLib
  读同一份文件等价；代价是同一资产的 `.bbmodel` 版与 `.geo.json` 版会左右相反，属导出器
  行为而非解析缺陷（详 `docs/接入教程.md` §7.1 与 FAQ Q15）。
- 开了 `convertToMinecraftSpace()`（Z 轴镜像）时，动画欧拉角走的是与顶点侧同一个共轭
  换算（`C·R·C`，即 `(-x, -y, z)`），所以镜像工程里的旋转与 Blockbench 预览方向一致；
  该换算只覆盖 Z 镜像本身，不改变 Blockbench 的角度正负约定。

---

## 许可

MIT（见 `src/main/resources/META-INF/neoforge.mods.toml`）。
