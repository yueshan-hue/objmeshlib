package net.objmeshlib.internal.client.preview;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;
import net.objmeshlib.api.mesh.ObjGeometry;
import org.jetbrains.annotations.Nullable;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * {@code /objpreview} 命令树（内部实现，只在 dev 环境注册）。
 *
 * <h2>为什么参数一律吃「剩余整段」</h2>
 * Windows 路径既带反斜杠又可能带中文，所以每个子命令只声明一个
 * {@link StringArgumentType#greedyString()}（原版已注册的贪婪字符串），拿到整行剩余后再由
 * {@link #tokens(String)} 自己分词：数字类子命令按空格拆，路径类子命令把整段当
 * 一个参数（见 {@link #pathArg}）。
 *
 * <p><b>刻意不用自定义 {@code ArgumentType}</b>：服务端的命令树要通过
 * {@code ClientboundCommandsPacket} 同步给客户端，自定义参数类型如果在
 * {@code ArgumentTypeInfos} 里没有登记，会在{@code placePlayer} 阶段抛
 * {@code Unrecognized argument type}，玩家直接以「无效的玩家数据」被踢出世界。
 * 预览工具不该有这种破坏力。1.21.1 里 {@code brigadier:string} 是登记好的，
 * 所以直接用它（注意 MC 自己的 {@code StringArgumentType} 在这一版已被删掉，
 * 只能引 {@code com.mojang.brigadier.arguments} 那份）。
 *
 * <h2>命令一览</h2>
 * 见 {@link #HELP}。所有子命令的返回都是一句给人看的话；以 {@code !} 开头当作失败播报。
 */
public final class PreviewCommands {
    private static final String[] SUBCOMMANDS = {
            "help", "show", "hide", "on", "list", "queue", "next", "prev", "here", "follow",
            "dist", "pos", "scale", "rot", "yaw", "off", "reset", "spin", "align", "box",
            "gpu", "probe", "reload", "info", "ps", "flipz", "flipv", "ds", "mesh",
            "snap", "snapauto", "snapdelay",
            "anim", "clips", "clip", "aspeed", "atime", "asweep",
            "place", "placements", "unplace",
            "group", "groups", "movegroup", "removegroup", "retag",
    };

    private static final String HELP = """
            /objpreview —— 世界内模型预览（聊天命令仅开发环境注册；本机网页面板全环境可用）
              show [序号|路径|名字片段]  显示模型；不带参数就显示候选当前项
              list [目录]              扫描 OBJ、bbmodel、geo.json 和原版模型 JSON（路径不用加引号）
              queue                    看候选表
              next [n] / prev [n]      翻页
              hide / on                隐藏 / 显示
              mesh <ns:path.obj>       显示资源包里的网格（OBJ / bbmodel）
              reload                   重读当前文件（改完模型直接按）
              info                     打印全部开关状态
            位置：here  follow on|off  dist <格>  pos <x y z>
            观察：scale <v>  yaw <度>  rot <x y z>  off <x y z>  reset  spin [on|off] [度/秒]  align <center|ground|origin>  box [on|off]
            校准：ps <解析缩放>  flipz [on|off]  flipv [on|off]  ds [on|off]  gpu [on|off]
            动画：anim [on|off]        播 / 不播网格自带的内嵌动画（.bbmodel 的 animations[]）
                  clips                列出全部剪辑（名字 / 时长 / 循环 / 轨道数）
                  clip <名字>          切剪辑；名字带空格直接写整段，不带参数回到第一个
                  aspeed <倍率>        0.25 = 慢放四倍
                  atime <秒|off>       定格到某一帧（配 snap 截帧逐帧比对）；off 恢复自由播放
                  asweep <秒…>         按给定的几个秒数逐一定格截帧（每张隔 snapdelay 帧）；不带参数取消
            诊断：probe [on|off]  在相机正前方摆 4×2 网格（上行①-④，下行⑤-⑧）：
                          ①绿线框(lines) ②红方块(主图层) ③蓝方块(solid+本库白图) ④橙方块(solid+原版白图)
                          ⑤黄方块(纯原版cutout) ⑥青整模(solid) ⑦洋红整模(自持缓冲直传) ⑧白整模(正常路径)
            截帧：snap [帧数]      把当前帧存成 run/screenshots/objpreview-NNN.png（不等桌面截图）
                  snapauto [on|off]  每次装载模型后自动截一帧；snapdelay <帧数> 改延迟
            放置：place [free|block] [x y z]  把当前模型连贴图存成世界副本（重启仍在）
                          free = 原样世界坐标，block = 吸附到方块格心；不带参数沿用上次的选择
                  placements          列出当前维度已放置的副本与编号
                  unplace <编号>      移除一份副本（存档里的目录改名保留，可手动恢复）
            结构组（多方块结构一批件当一个东西摆）：
                  group <名字|clear>  设后续 place 的默认归组，名字可含空格
                  groups [名字]       列出各组件数；给名字则列出该组每件
                  movegroup <dx dy dz> [名字]  整组平移，block 副本平移后重新贴格心
                  removegroup [名字]  整组移除（同样改名保留）
                  retag <编号> <名字|clear>    把已放的件归入某组或退回散件
                          名字省略时沿用 group 设的当前组；组只在同一维度内生效
            开关改动会自动重解析当前文件；状态存 config/objmeshlib_preview.json""";

    private PreviewCommands() {
    }

    /** 由 {@code RegisterCommandsEvent} 调用。 */
    public static void register(CommandDispatcher<CommandSourceStack> dispatcher) {
        LiteralArgumentBuilder<CommandSourceStack> root = Commands.literal("objpreview")
                .executes(ctx -> run(ctx, "help", ""));
        for (String sub : SUBCOMMANDS) {
            root.then(Commands.literal(sub)
                    .executes(ctx -> run(ctx, sub, ""))
                    .then(Commands.argument("body", StringArgumentType.greedyString())
                            .executes(ctx -> run(ctx, sub, StringArgumentType.getString(ctx, "body")))));
        }
        dispatcher.register(root);
    }

    /** 已登记子命令白名单，供本机 Web 面板校验与渲染控件。 */
    public static List<String> subcommands() {
        return List.of(SUBCOMMANDS);
    }

    /**
     * 内部 Web 面板入口：接受 {@code scale 2} 或 {@code /objpreview scale 2} 两种写法，
     * 只放行 {@link #SUBCOMMANDS} 白名单，复用游戏内命令的同一份分派逻辑。
     * 必须在客户端主线程调用；返回文本以 {@code !} 开头表示失败，与 {@link #run} 一致。
     */
    public static String executeForWeb(String line) {
        String body = line == null ? "" : line.trim();
        if (body.startsWith("/")) {
            body = body.substring(1).trim();
        }
        if (body.equals("objpreview")) {
            body = "help";
        } else if (body.startsWith("objpreview ")) {
            body = body.substring("objpreview ".length()).trim();
        }
        int cut = 0;
        while (cut < body.length() && !Character.isWhitespace(body.charAt(cut))) {
            cut++;
        }
        String sub = body.substring(0, cut).toLowerCase(Locale.ROOT);
        String rest = body.substring(cut).trim();
        if (sub.isEmpty()) {
            sub = "help";
        }
        boolean allowed = false;
        for (String candidate : SUBCOMMANDS) {
            if (candidate.equals(sub)) {
                allowed = true;
                break;
            }
        }
        if (!allowed) {
            return "!" + "未知子命令 " + sub + "（/objpreview help 看用法）";
        }
        try {
            return dispatch(null, sub, tokens(rest), rest);
        } catch (IllegalArgumentException e) {
            return "!" + e.getMessage() + "（/objpreview help 看用法）";
        } catch (Exception e) {
            return "!命令执行出错：" + e;
        }
    }

    private static int run(CommandContext<CommandSourceStack> ctx, String sub, String body) {
        CommandSourceStack src = ctx.getSource();
        String message;
        try {
            message = dispatch(src, sub, tokens(body), body);
        } catch (IllegalArgumentException e) {
            message = "!" + e.getMessage() + "（/objpreview help 看用法）";
        } catch (Exception e) {
            message = "!命令执行出错：" + e;
        }
        if (message.startsWith("!")) {
            src.sendFailure(Component.literal(message.substring(1)).withStyle(ChatFormatting.RED));
            return 0;
        }
        for (String line : message.split("\n", -1)) {
            src.sendSuccess(() -> Component.literal(line), false);
        }
        return 1;
    }

    private static String dispatch(@Nullable CommandSourceStack src, String sub, List<String> tk, String body) {
        ModelPreview preview = ModelPreview.INSTANCE;
        return switch (sub) {
            case "help" -> HELP;
            case "on" -> preview.setVisible(true);
            case "hide" -> preview.setVisible(false);
            case "info" -> preview.info();
            case "reload" -> preview.reload();
            case "reset" -> preview.resetTransform();
            case "queue" -> preview.listQueue(40);
            case "list" -> tk.isEmpty()
                    ? (preview.lastDir() == null ? "!还没扫过目录：/objpreview list <目录>" : preview.scan(Path.of(preview.lastDir())))
                    : scanAndShow(preview, pathArg(body, tk));
            case "show" -> show(preview, tk, body);
            case "mesh" -> {
                require(tk, 1, "资源id");
                yield preview.showResource(parseId(tk.get(0)));
            }
            case "next" -> preview.step(tk.isEmpty() ? 1 : (int) needDouble(tk, 0, "数量"));
            case "prev" -> preview.step(tk.isEmpty() ? -1 : -(int) needDouble(tk, 0, "数量"));
            case "here" -> {
                // Web 面板没有 CommandSourceStack，退回本地玩家；专用服/未进世界时为 null
                Minecraft mc = Minecraft.getInstance();
                Entity entity = src != null ? src.getEntity() : (mc == null ? null : mc.player);
                if (entity == null) {
                    throw new IllegalArgumentException("这个命令必须由实体（玩家）执行");
                }
                yield preview.anchorAtPlayer(entity);
            }
            case "follow" -> boolSwitch(tk, "follow", preview::setFollow, preview::toggleFollow);
            case "dist" -> preview.setDistance(needDouble(tk, 0, "距离"));
            case "pos" -> {
                require(tk, 3, "x y z");
                yield preview.anchorAt(needDouble(tk, 0, "x"), needDouble(tk, 1, "y"), needDouble(tk, 2, "z"));
            }
            case "scale" -> preview.setViewScale((float) needDouble(tk, 0, "缩放"));
            case "yaw" -> preview.addRotation(0.0F, (float) needDouble(tk, 0, "角度"), 0.0F);
            case "rot" -> {
                require(tk, 3, "x y z");
                yield preview.setRotation(
                        (float) needDouble(tk, 0, "x"), (float) needDouble(tk, 1, "y"), (float) needDouble(tk, 2, "z"));
            }
            case "off" -> {
                require(tk, 3, "x y z");
                yield preview.addOffset(
                        (float) needDouble(tk, 0, "x"), (float) needDouble(tk, 1, "y"), (float) needDouble(tk, 2, "z"));
            }
            case "spin" -> spin(preview, tk);
            case "align" -> preview.setAlign(tk.isEmpty() ? "center" : tk.get(0).toLowerCase(Locale.ROOT));
            case "box" -> boolSwitch(tk, "box", preview::setShowBox, preview::toggleShowBox);
            case "gpu" -> boolSwitch(tk, "gpu", preview::setGpu, preview::toggleGpu);
            case "probe" -> boolSwitch(tk, "probe", preview::setProbe, preview::toggleProbe);
            case "ps" -> preview.setParseScale((float) needDouble(tk, 0, "解析缩放")) + reload(preview);
            case "flipz" -> preview.setMirrorZ(boolOrNull(tk, "flipz")) + reload(preview);
            case "flipv" -> preview.setFlipV(boolOrNull(tk, "flipv")) + reload(preview);
            case "ds" -> preview.setDoubleSided(boolOrNull(tk, "ds")) + reload(preview);
            case "snap" -> preview.requestSnap(tk.isEmpty() ? 0 : (int) needDouble(tk, 0, "帧数"));
            case "snapauto" -> boolSwitch(tk, "snapauto",
                    preview::setSnapOnLoad, () -> preview.setSnapOnLoad(!preview.isSnapOnLoad()));
            case "snapdelay" -> preview.setSnapDelay((int) needDouble(tk, 0, "帧数"));
            case "anim" -> boolSwitch(tk, "anim", preview::setAnimate, preview::toggleAnimate);
            case "clips" -> preview.listClips();
            case "clip" -> preview.setClip(tk.isEmpty() ? null : pathArg(body, tk));
            case "aspeed" -> preview.setAnimSpeed((float) needDouble(tk, 0, "速率"));
            case "atime" -> {
                if (tk.isEmpty()) {
                    yield preview.setAnimTime(-1.0F);
                }
                String first = tk.get(0).toLowerCase(Locale.ROOT);
                yield preview.setAnimTime(first.equals("off") || first.equals("free") || first.equals("auto")
                        ? -1.0F
                        : (float) needDouble(tk, 0, "秒"));
            }
            case "asweep" -> preview.scheduleSweep(numberList(tk));
            case "place" -> {
                String mode = null;
                List<String> rest = tk;
                if (!rest.isEmpty()) {
                    String first = rest.get(0).toLowerCase(Locale.ROOT);
                    if (first.equals("free") || first.equals("block")) {
                        mode = first;
                        rest = rest.subList(1, rest.size());
                    }
                }
                Vec3 at = null;
                if (rest.size() >= 3) {
                    at = new Vec3(needDouble(rest, 0, "x"), needDouble(rest, 1, "y"), needDouble(rest, 2, "z"));
                } else if (!rest.isEmpty()) {
                    throw new IllegalArgumentException("place 的参数是 [free|block] [x y z]");
                }
                yield preview.place(mode, at);
            }
            case "placements" -> preview.placements();
            case "unplace" -> {
                require(tk, 1, "编号");
                yield preview.unplace(tk.get(0).toLowerCase(Locale.ROOT));
            }
            case "group" -> preview.setPlaceGroup(join(tk, 0));
            case "groups" -> preview.groups(join(tk, 0));
            case "movegroup" -> {
                require(tk, 3, "dx dy dz");
                Vec3 delta = new Vec3(needDouble(tk, 0, "dx"), needDouble(tk, 1, "dy"), needDouble(tk, 2, "dz"));
                String name = groupArg(tk, 3, preview.placeGroup());
                if (name.isEmpty()) {
                    throw new IllegalArgumentException("没给组名，也没设过默认组：group <名字>");
                }
                yield preview.moveGroup(name, delta);
            }
            case "removegroup" -> {
                String name = groupArg(tk, 0, preview.placeGroup());
                if (name.isEmpty()) {
                    throw new IllegalArgumentException("没给组名，也没设过默认组：removegroup <名字>");
                }
                yield preview.removeGroup(name);
            }
            case "retag" -> {
                require(tk, 1, "编号");
                yield preview.retag(tk.get(0).toLowerCase(Locale.ROOT), tk.size() > 1 ? join(tk, 1) : "");
            }
            default -> HELP;
        };
    }

    private static String spin(ModelPreview preview, List<String> tk) {
        Boolean on = boolOrNull(tk, "spin");
        String first = on == null ? preview.toggleSpin() : preview.setSpin(on);
        // 允许 "/objpreview spin on 90" 一次搞定
        if (tk.size() > 1) {
            return first + " · " + preview.setSpinSpeed((float) needDouble(tk, 1, "速度"));
        }
        return first;
    }

    private static String show(ModelPreview preview, List<String> tk, String body) {
        String raw = pathArg(body, tk);
        if (raw.isEmpty()) {
            return preview.step(0);
        }
        if (raw.matches("\\d+")) {
            return preview.showIndex(Integer.parseInt(raw));
        }
        if (raw.contains(":") && !raw.matches("^[A-Za-z]:[/\\\\].*") && ResourceLocation.tryParse(raw) != null) {
            return preview.showResource(parseId(raw));
        }
        String lower = raw.toLowerCase(Locale.ROOT);
        if (lower.endsWith(".obj") || lower.endsWith(".bbmodel") || lower.endsWith(".json")
                || raw.contains("/") || raw.contains("\\")) {
            Path path = resolvePath(raw, preview);
            if (Files.isRegularFile(path) || raw.contains("/") || raw.contains("\\")) {
                return preview.show(path);
            }
        }
        // 也可能只打了名字的几个字，去候选表里找
        Path hit = findInQueue(preview, raw);
        if (hit != null) {
            return preview.show(hit);
        }
        return "!没找到 " + raw + "，请写完整模型路径、候选名称或资源 id";
    }

    /**
     * 路径类参数：{@code greedyString} 已经给出整行剩余，所以除了纯数字以外，
     * 整段直接当一个参数用（这样含空格的目录也不会被拆坏）。
     */
    private static String pathArg(String body, List<String> tk) {
        String raw = body.trim();
        if (raw.length() >= 2 && raw.startsWith("\"") && raw.endsWith("\"")) {
            return raw.substring(1, raw.length() - 1);
        }
        if (!raw.isEmpty() && !raw.matches("\\d+")) {
            return raw;
        }
        return tk.isEmpty() ? raw : tk.get(0);
    }

    /** 扫描目录并顺手显示第一个，省一次命令。 */
    private static String scanAndShow(ModelPreview preview, String raw) {
        Path dir = Path.of(raw);
        if (Files.isRegularFile(dir)) return preview.show(dir);
        String scanned = preview.scan(dir);
        if (scanned.startsWith("!")) {
            return scanned;
        }
        String first = preview.showIndex(1);
        return first.startsWith("!") ? first : scanned + "\n" + first;
    }

    private static String reload(ModelPreview preview) {
        ObjGeometry geometry = preview.reloadAndPeek();
        return geometry == null ? "" : "\n（几何：" + geometry.vertexCount() + " 顶点 / "
                + geometry.triangleCount() + " 三角 / " + geometry.groups().size() + " 分组）";
    }

    /** 绝对路径直接用；相对路径拼到上次扫描的目录下面。 */
    private static Path resolvePath(String raw, ModelPreview preview) {
        String cleaned = raw.replace('\\', '/');
        Path path = Path.of(cleaned);
        if (!path.isAbsolute() && preview.lastDir() != null) {
            path = Path.of(preview.lastDir()).resolve(path);
        }
        return path.toAbsolutePath();
    }

    @Nullable
    private static Path findInQueue(ModelPreview preview, String name) {
        String needle = name.toLowerCase(Locale.ROOT);
        for (Path candidate : preview.queue()) {
            String file = candidate.getFileName().toString().toLowerCase(Locale.ROOT);
            if (file.equals(needle) || file.contains(needle)) {
                return candidate;
            }
        }
        return null;
    }

    private static ResourceLocation parseId(String raw) {
        return ResourceLocation.parse(raw);
    }

    // ------------------------------------------------------------------
    // 参数小工具
    // ------------------------------------------------------------------

    /** 按空格分词，支持成对的 {@code "} 包裹含空格的参数。 */
    private static List<String> tokens(String raw) {
        List<String> out = new ArrayList<>(4);
        StringBuilder current = new StringBuilder();
        boolean quoted = false;
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (c == '"') {
                quoted = !quoted;
            } else if (Character.isWhitespace(c) && !quoted) {
                if (current.length() > 0) {
                    out.add(current.toString());
                    current.setLength(0);
                }
            } else {
                current.append(c);
            }
        }
        if (current.length() > 0) {
            out.add(current.toString());
        }
        return out;
    }

    /** 一串秒数；空串就是空列表（让 asweep 自己报「已取消」）。 */
    private static List<Float> numberList(List<String> tk) {
        List<Float> out = new ArrayList<>(tk.size());
        for (int i = 0; i < tk.size(); i++) {
            out.add((float) needDouble(tk, i, "秒数"));
        }
        return out;
    }

    /**
     * 组名参数：从 {@code from} 起的全部词重新拼回去，所以带空格的组名不必加引号；
     * 一个也没给就沿用 {@code group} 设的当前组（摆结构时连发几条命令不必重复打名字）。
     */
    private static String groupArg(List<String> tk, int from, String fallback) {
        String joined = join(tk, from);
        return joined.isEmpty() ? fallback : joined;
    }

    /** 把 {@code from} 之后的词用单空格拼回一个名字（{@link #tokens} 的反向）。 */
    private static String join(List<String> tk, int from) {
        StringBuilder sb = new StringBuilder();
        for (int i = from; i < tk.size(); i++) {
            if (sb.length() > 0) {
                sb.append(' ');
            }
            sb.append(tk.get(i));
        }
        return sb.toString().trim();
    }

    private static void require(List<String> tk, int count, String name) {
        if (tk.size() < count) {
            throw new IllegalArgumentException("缺参数：" + name);
        }
    }

    private static double needDouble(List<String> tk, int index, String name) {
        require(tk, index + 1, name);
        try {
            return Double.parseDouble(tk.get(index));
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(name + " 得是数字，收到 " + tk.get(index));
        }
    }

    /** 开关类子命令：给了 on/off 就照办，裸着写（或写 toggle）就翻一次。 */
    private static String boolSwitch(List<String> tk, String name,
                                     Function<Boolean, String> setter, Supplier<String> toggler) {
        Boolean value = boolOrNull(tk, name);
        return value == null ? toggler.get() : setter.apply(value);
    }

    @Nullable
    private static Boolean boolOrNull(List<String> tk, String name) {
        if (tk.isEmpty()) {
            return null;
        }
        String value = tk.get(0).toLowerCase(Locale.ROOT);
        return switch (value) {
            case "on", "true", "1", "yes", "开" -> Boolean.TRUE;
            case "off", "false", "0", "no", "关" -> Boolean.FALSE;
            case "toggle", "flip" -> null;
            default -> throw new IllegalArgumentException(name + " 只能填 on / off，收到 " + value);
        };
    }
}
