# ObjMeshLib 图标母版

这里是本仓库**唯一**的模组图标编辑入口。产物由脚本一次性生成，改图只改 `grid.txt`，
不要手动去动 PNG。

## 目录约定

| 文件 | 角色 | 是否入库 |
|---|---|---|
| `grid.txt` | 16×16 ASCII 母版（唯一编辑入口） | 是 |
| `build.ps1` | 读 grid.txt → 生成三张 PNG | 是 |
| `objmeshlib-16.png` | 16×16 母版 PNG（脚本产物） | **否**（`.gitignore`） |

真正被打包/展示的 PNG 直接落到各自位置：

- `../../src/main/resources/assets/objmeshlib/textures/logo.png` 128×128，进 jar，NeoForge 模组列表读；
- `../../docs/assets/logo-256.png` 256×256，GitHub README 顶部与仓库 About 面板预览用。

## 概念

一颗 Blockbench 风格的**等距立方体**，占 16×16 画布中心 12×12，2:1 斜投影，三面色阶：
顶面高光绿、左面中绿、右面深绿，剪影走 1px 深描边。

立方体上打两个信号点：

- 左上顶点 L=(2,5) 处一枚 3px 长的**橙色十字**，指代 **UV origin**（本库核心价值之一是 OBJ /
  `.bbmodel` / `.geo.json` 三种 UV 约定的分派与盒展开）；十字的中心压在顶点上，向上下左右各
  延伸 1 px，其中向左、向上两臂伸入画布留白，让它在 128/256 放大后依然醒目。
- 右侧面 (12,10) 处一枚 1 px **白色圆点**，指代 **bone pivot**（骨骼动画枢轴，本库支持 `.bbmodel`
  内嵌动画与 `.geo.json`/`.animation.json` 配对注册）。

## 调色板（7 项含透明）

| 字符 | HEX | 用途 |
|---|---|---|
| `.` | (transparent) | 空 |
| `D` | `#1A3D2A` | 1px 描边 |
| `L` | `#2F6B47` | 右面（背光深绿） |
| `M` | `#4E9B68` | 左面（中绿主面） |
| `H` | `#8DD3A3` | 顶面（高光） |
| `O` | `#FB782C` | 橙十字（NeoForge 品牌橙） |
| `W` | `#F5F5F5` | 骨点白 |

绿色族与 README 顶部 badge 的 `#62B47C` 同调；橙色取自 NeoForge 主色，`#FB782C`。

## 重跑

在仓库根目录（`E:\objdev` 或 `E:\1.21.1obj预览` 都行）：

```powershell
powershell -NoProfile -ExecutionPolicy Bypass -File .ref\icon\build.ps1
```

脚本自身从 `$PSScriptRoot` 派生所有路径，不吃当前工作目录。

## 改图流程

1. 直接编辑 `grid.txt`：保持**恰好 16 行 × 16 字符**，字符必须在上面 7 项调色板里；
2. 保存为 **UTF-8 无 BOM**（Write / VSCode 默认即可，别用 `Out-File` / `>` 重定向）；
3. 重跑 `build.ps1`；
4. 用 `.\.ref\dev.ps1 jar` 重打，进模组列表目测。

## 已知坑（脚本已规避）

- **别用 `Graphics.DrawImage + InterpolationMode::NearestNeighbor` 上采样**：PS 5.1 下 GDI+ 对
  32bppArgb 透明边仍会做 alpha 插值，剪影边缘会出现半透明光晕。`build.ps1` 里改用嵌套
  `SetPixel` 按因子填块。
- **别用 `Color.FromArgb(0,0,0,0)` 显式画透明**：`Bitmap` 分配时默认就是 `Format32bppArgb` 全 0，
  再画一次会让 PNG 优化器保留 alpha=0 的 RGB 数据（体积略涨，个别查看器会误显示为黑底）。
- **别在本 `.ps1` 里写中文字面量**：`powershell -File` 按 ANSI 读脚本，任何非 ASCII 路径/字符串
  都会 mojibake 导致输出到错误目录。所有输出路径都以 ASCII 相对片段拼出，注释也是英文。

## 备选方案（尚未采用）

- 只保留 UV 橙十字（把 `grid.txt` 里所有 `W` 改回 `L`）：概念更纯粹。
- 把骨点也改成橙（`W → O`）：palette 从 7 项回到 6 项，色弱友好性更好。
- 若日后要贴 CurseForge/Modrinth 顶部横幅，可以复用同一 `grid.txt`，只在 `build.ps1`
  里加一张带文字排版的目标尺寸即可。
