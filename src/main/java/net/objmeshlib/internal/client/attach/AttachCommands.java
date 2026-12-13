package net.objmeshlib.internal.client.attach;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.tags.TagKey;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemDisplayContext;
import net.objmeshlib.api.ObjMeshLib;
import net.objmeshlib.api.ObjInstance;
import net.objmeshlib.api.attach.AttachAnchor;
import net.objmeshlib.api.attach.AttachColor;
import net.objmeshlib.api.attach.AttachPart;
import net.objmeshlib.api.attach.AttachRule;
import net.objmeshlib.api.attach.ObjAttachmentStore;
import net.objmeshlib.api.render.ObjItemPose;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * {@code /objattach} 命令树（内部实现，只在 dev 环境注册）。
 *
 * <p>它是 {@link AttachEditorScreen} 的镜像入口：同一份选中态（{@link AttachFocus}）、
 * 同一批写入路径，所以命令行调出来的数值和面板上拖滑杆完全等价。留着命令是为了两件事：
 * 一是**脚本化回归**（把一组数值写成 bat，重放一遍比对截图），二是**面板挡住视野时**
 * 还能盲调——GUI 打开着就没法同时看游戏画面，这条路必须通。
 *
 * <p>参数解析沿用 {@code PreviewCommands} 的做法：每个子命令只挂一个
 * {@link StringArgumentType#greedyString()}，拿到整行后自己按空格分词。1.21.1 的
 * {@code brigadier:string} 已在 {@code ArgumentTypeInfos} 登记，不会因为自定义参数类型
 * 同步失败把玩家踢出世界。
 *
 * <p>返回值约定与 {@code /objpreview} 一致：一句给人看的话，以 {@code !} 开头即失败。
 */
public final class AttachCommands {
    private static final String[] SUBCOMMANDS = {
            "help", "list", "use", "cur", "info", "new", "del", "enable", "save", "reload", "edit",
            "groups", "anchor", "part", "off", "rot", "scale", "tint", "alpha", "center", "draw", "reset",
            "ctx", "pose", "fit", "panchor", "pscale",
            "layer", "dye", "slot", "model", "anim", "clip", "item", "tag", "mc", "ds",
            "wear", "take",
    };

    private static final String HELP = """
            /objattach —— 武器/护甲挂点编辑器（只在开发环境注册）
            规则：list  cur  info  use <id|序号>  new <armor|held> [id]  del  enable [on|off]
                  save  reload  edit（开面板）
            护甲挂点：groups（看骨骼分组名）  groups cube（看逐个 cube 名）  anchor <名字|list|del>  part <head|hat|body|right_arm|left_arm|right_leg|left_leg|root>
                     off <x y z>  rot <x y z>  scale <x y z|v>  tint <#RRGGBB|unset>  alpha <0..1>
                     center [on|off]  draw [on|off]  reset
            手持姿态：ctx <场景|list>  off <x y z>  rot <x y z>  scale <v>  fit <格长|off>
                     panchor <x y z>（包围盒锚点 0..1）  pscale <v>  tint <#RRGGBB|unset>  reset
                     pose <off|rot|anchor|fit|scale|neutral> <值…>  —— 不分通路，永远改当前场景的姿态
            着色：layer <层号> <#色|skip|unset|list>  dye [on|off]（跟随皮革染色）  tint <#色|unset>（整条规则）
            绑定：item <list|add|remove|clear> [ns:id]  tag <list|add|remove|clear> [ns:id]
            资源：model <ns:路径.bbmodel|none>  anim <ns:路径.json|none>  clip <名字|none>
            开关：mc [on|off]（用材质自带色）  ds <on|off|auto>（双面）
            试穿：wear（按规则造一件穿上，原件暂存）  take（全部退回，关面板也会自动执行）
            场景名可用 thirdperson_righthand / hand / fp / gui / inv / ground / fixed / head，
            没配到的场景会自动镜像同侧手、再回退到 none（通用底）。
            改动即时生效并每 2 秒写回 config/objmeshlib_attachments.json，不用重启。""";

    private AttachCommands() {
    }

    /** 由 {@code RegisterClientCommandsEvent} 调用。 */
    public static void register(CommandDispatcher<CommandSourceStack> dispatcher) {
        LiteralArgumentBuilder<CommandSourceStack> root = Commands.literal("objattach")
                .executes(ctx -> run(ctx, "help", ""));
        for (String sub : SUBCOMMANDS) {
            root.then(Commands.literal(sub)
                    .executes(ctx -> run(ctx, sub, ""))
                    .then(Commands.argument("body", StringArgumentType.greedyString())
                            .executes(ctx -> run(ctx, sub, StringArgumentType.getString(ctx, "body")))));
        }
        dispatcher.register(root);
    }

    private static int run(CommandContext<CommandSourceStack> ctx, String sub, String body) {
        CommandSourceStack src = ctx.getSource();
        String message = execute(sub, tokens(body));
        if (message.startsWith("!")) {
            src.sendFailure(Component.literal(message.substring(1)).withStyle(ChatFormatting.RED));
            return 0;
        }
        for (String line : message.split("\n", -1)) {
            src.sendSuccess(() -> Component.literal(line), false);
        }
        return 1;
    }

    /**
     * 面板按钮用的桥接：{@code line} 写法和 {@code /objattach <子命令> <参数…>} 一致，只是省掉
     * 前缀。之所以不复用 {@code Minecraft.executeCommand}，是因为 {@code /objattach} 本来就只有
     * 客户端命令树，绕一圈聊天栏再回到同一个 {@link #dispatch} 只是白折腾，还要求玩家有权限。
     */
    public static void run(String line) {
        List<String> tk = tokens(line);
        if (tk.isEmpty()) {
            return;
        }
        tell(execute(tk.get(0), tk.subList(1, tk.size())));
    }

    /** 子命令与参数体分开传，省得调用方拼字符串再被拆一遍。 */
    public static void run(String sub, String body) {
        tell(execute(sub, tokens(body)));
    }

    private static String execute(String sub, List<String> tk) {
        try {
            return dispatch(sub, tk);
        } catch (IllegalArgumentException e) {
            return "!" + e.getMessage() + "（/objattach help 看用法）";
        } catch (Exception e) {
            return "!操作执行出错：" + e;
        }
    }

    /** 把一句结果打到聊天栏；{@code !} 开头按失败样式渲染，和命令行的观感保持一致。 */
    public static void tell(String message) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.gui == null) {
            return;
        }
        for (String line : message.split("\n", -1)) {
            if (line.isEmpty()) {
                continue;
            }
            boolean failure = line.startsWith("!");
            mc.gui.getChat().addMessage(Component
                    .literal(failure ? line.substring(1) : line)
                    .withStyle(failure ? ChatFormatting.RED : ChatFormatting.GRAY));
        }
    }

    private static String dispatch(String sub, List<String> tk) {
        ObjAttachmentStore store = ObjMeshLib.attachments();
        return switch (sub) {
            case "help" -> HELP;
            case "list" -> store.describe();
            case "info" -> info(store);
            case "cur" -> cur();
            case "use" -> AttachFocus.select(store, require(tk, 0, "id 或序号")) + "\n" + cur();
            case "new" -> newRule(store, tk);
            case "del" -> del(store);
            case "enable" -> {
                AttachRule rule = AttachFocus.requireRule();
                boolean next = bool(tk, rule.enabled());
                rule.setEnabled(next);
                store.touch();
                yield rule.id() + (next ? " 已启用" : " 已停用") + AttachmentClient.needExtensionHint();
            }
            case "save" -> {
                store.save();
                yield "已写入 " + store.configFile();
            }
            case "reload" -> reload(store);
            case "edit" -> {
                AttachEditorScreen.open(AttachFocus.rule());
                yield "挂点编辑器已打开（Esc 关闭并退回试穿件）";
            }
            case "groups" -> (!tk.isEmpty() && tk.get(0).equalsIgnoreCase("cube")) ? groupCubes() : groups();
            case "anchor" -> anchor(tk);
            case "part" -> part(tk);
            case "off" -> triple(AttachKnobs.OFFSET, tk);
            case "rot" -> triple(AttachKnobs.ROTATION, tk);
            case "scale" -> scale(tk);
            case "tint" -> tint(tk);
            case "alpha" -> {
                AttachAnchor anchor = armorAnchor();
                float v = (float) needDouble(tk, 0, "alpha");
                anchor.setAlpha(v);
                AttachFocus.touch();
                yield anchor.group() + " alpha=" + fmt(v);
            }
            case "center" -> {
                AttachAnchor anchor = armorAnchor();
                boolean next = bool(tk, anchor.centerOnGroup());
                anchor.setCenterOnGroup(next);
                AttachFocus.touch();
                yield anchor.group() + " centerOnGroup=" + next;
            }
            case "draw" -> {
                AttachAnchor anchor = armorAnchor();
                boolean next = bool(tk, !anchor.enabled());
                anchor.setEnabled(next);
                AttachFocus.touch();
                yield anchor.group() + (next ? " 开始绘制" : " 已隐藏");
            }
            case "reset" -> reset();
            case "ctx" -> ctx(store, tk);
            case "pose" -> pose(tk);
            case "fit" -> fit(tk);
            case "panchor" -> panchor(tk);
            case "pscale" -> pscale(tk);
            case "layer" -> layer(store, tk);
            case "dye" -> {
                AttachRule rule = AttachFocus.requireRule();
                rule.setFollowDye(bool(tk, !rule.followDye()));
                store.touch();
                yield "followDye=" + rule.followDye();
            }
            case "slot" -> slot(store, tk);
            case "model" -> model(store, tk);
            case "anim" -> anim(store, tk);
            case "clip" -> {
                AttachRule rule = AttachFocus.requireRule();
                String name = tk.isEmpty() ? "" : tk.get(0);
                rule.setClip(name.isEmpty() || name.equals("none") ? null : name);
                store.touch();
                yield "clip=" + (rule.clip() == null ? "(内嵌默认)" : rule.clip());
            }
            case "item" -> item(store, tk);
            case "tag" -> tag(store, tk);
            case "mc" -> {
                AttachRule rule = AttachFocus.requireRule();
                rule.setUseMaterialColor(bool(tk, !rule.useMaterialColor()));
                store.touch();
                yield "useMaterialColor=" + rule.useMaterialColor();
            }
            case "ds" -> ds(tk);
            case "wear" -> AttachTryOn.wear(AttachFocus.requireRule());
            case "take" -> AttachTryOn.take();
            default -> HELP;
        };
    }

    // ------------------------------------------------------------------
    // 各子命令
    // ------------------------------------------------------------------

    private static String info(ObjAttachmentStore store) {
        return "配置文件：" + store.configFile()
                + "\n接管未认领物品=" + store.isClaimUnclaimedItems() + "（有标签规则时必须开）"
                + "\n已接管扩展位=" + AttachmentClient.boundCount() + " 件物品"
                + "\n当前选中：" + AttachFocus.describe()
                + "\n" + (store.isDirty() ? "有未写盘的改动" : "无未写盘改动");
    }

    /**
     * 只有护甲通路才有的「挂点」概念。手持规则误用时直接报错，
     * 不能让它顺手建出一个毫无意义的 {@code "*"} 挂点。
     */
    private static AttachAnchor armorAnchor() {
        AttachRule rule = AttachFocus.requireRule();
        if (rule.kind() != AttachRule.Kind.ARMOR) {
            throw new IllegalArgumentException("这一项是护甲挂点才有的，当前规则 " + rule.id() + " 是 held；"
                    + "手持请用 off / rot / scale / fit / panchor");
        }
        return AttachFocus.requireAnchor();
    }

    private static String cur() {
        AttachRule rule = AttachFocus.requireRule();
        StringBuilder sb = new StringBuilder();
        sb.append(rule.id()).append("  [").append(rule.kind().key()).append(']')
                .append(rule.enabled() ? "" : "  (停用)")
                .append("\n  模型=").append(rule.model())
                .append("  动画=").append(rule.animation())
                .append("  剪辑=").append(rule.clip())
                .append("  槽=").append(rule.slot() == null ? "自动" : rule.slot().getName())
                .append("\n  物品=").append(rule.items()).append("  标签=").append(rule.tags().size())
                .append("  规则色=").append(AttachColor.pretty(rule.tintARGB()))
                .append("  双面=").append(rule.doubleSided() == null ? "auto" : rule.doubleSided())
                .append("  材质色=").append(rule.useMaterialColor());
        if (rule.kind() == AttachRule.Kind.ARMOR) {
            AttachAnchor anchor = AttachFocus.anchor();
            sb.append("\n  挂点 ").append(anchor == null ? "（无）" : anchor.group()).append("：")
                    .append(anchor == null ? "" : describeAnchor(anchor));
            sb.append("\n  层着色：").append(layerSummary(rule));
        } else {
            ObjItemPose pose = rule.poseFor(AttachFocus.context());
            sb.append("\n  场景 ").append(AttachFocus.context().getSerializedName()).append("：")
                    .append(pose == null ? "未配置（回退通用底）" : new AttachKnobs.PoseKnobs(rule, AttachFocus.context()).describe());
        }
        if (!rule.note().isEmpty()) {
            sb.append("\n  备注：").append(rule.note());
        }
        return sb.toString();
    }

    private static String describeAnchor(AttachAnchor anchor) {
        return "part=" + (anchor.part() == null ? "auto" : anchor.part().bone())
                + " off=" + vec(anchor.transform().offsetRef().x, anchor.transform().offsetRef().y, anchor.transform().offsetRef().z)
                + " rot=" + vec(anchor.transform().rotationRef().x, anchor.transform().rotationRef().y, anchor.transform().rotationRef().z)
                + " scale=" + vec(anchor.transform().scaleRef().x, anchor.transform().scaleRef().y, anchor.transform().scaleRef().z)
                + " tint=" + AttachColor.pretty(anchor.tintARGB())
                + " alpha=" + fmt(anchor.alpha())
                + " center=" + anchor.centerOnGroup()
                + " draw=" + anchor.enabled();
    }

    private static String layerSummary(AttachRule rule) {
        if (rule.layerTintCount() == 0) {
            return "未覆盖（交给原版）";
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < rule.layerTintCount(); i++) {
            if (i > 0) {
                sb.append(' ');
            }
            sb.append(i + 1).append('=').append(AttachColor.pretty(rule.layerTint(i)));
        }
        return sb.toString();
    }

    private static String newRule(ObjAttachmentStore store, List<String> tk) {
        AttachRule.Kind kind = AttachRule.Kind.parse(require(tk, 0, "armor 或 held"));
        if (kind == null) {
            throw new IllegalArgumentException("类型只认 armor / held（也接受 weapon / helmet 这类别名），收到 " + tk.get(0));
        }
        String id = tk.size() > 1 ? tk.get(1) : kind.key() + "_" + (store.rules().size() + 1);
        AttachRule rule = new AttachRule(id, kind, null);
        if (kind == AttachRule.Kind.ARMOR) {
            rule.setLayerTint(1, 0);   // 第二层不画，免得与我们的网格重影
            rule.putAnchor(new AttachAnchor(AttachAnchor.FALLBACK_KEY, AttachPart.BODY));
        } else {
            rule.putPose(ItemDisplayContext.THIRD_PERSON_RIGHT_HAND,
                    ObjItemPose.builder().fitSize(0.625F).build());
        }
        AttachRule stored = store.addRule(rule);
        AttachFocus.setRule(stored);
        return "已新建 " + stored.id() + "（" + kind.key() + "）—— 还没指定模型，先 model <ns:路径>；"
                + "新物品要重启客户端才会拿到扩展位" + AttachmentClient.needExtensionHint();
    }

    private static String del(ObjAttachmentStore store) {
        AttachRule rule = AttachFocus.requireRule();
        if (!store.removeRule(rule)) {
            return rule.id() + " 已经不在表里了";
        }
        AttachFocus.setRule(null);
        AttachmentRuntime.clear();
        return "已删除 " + rule.id() + "（还没存盘的话，/objattach reload 可以把它读回来）";
    }

    private static String reload(ObjAttachmentStore store) {
        int n = store.reload();
        store.declareAll(ObjMeshLib.meshes());
        AttachmentClient.refreshAfterReload();
        AttachFocus.prune();
        return "已从 " + store.configFile().getFileName() + " 重读 " + n + " 条规则"
                + "\n当前选中：" + AttachFocus.describe();
    }

    private static String groups() {
        AttachRule rule = AttachFocus.requireRule();
        ObjInstance instance = AttachmentRuntime.instanceFor(rule);
        if (instance == null) {
            throw new IllegalArgumentException("这条规则还没指定模型");
        }
        int count = instance.groupCount();
        if (count == 0) {
            return "模型没有分组（整个网格会走兜底挂点 \"*\")";
        }
        // 骨骼（Blockbench 大纲分组）在前：一个 bbmodel 常有几十上百个 cube，逐个列会刷满屏，
        // 而挂点真正想按的就是骨骼。同名骨骼下的 cube 数一并报出来，免得以为漏了。
        java.util.Map<String, int[]> bones = new java.util.LinkedHashMap<>();
        for (int i = 0; i < count; i++) {
            String bone = instance.boneNameOf(i);
            bones.computeIfAbsent(bone, k -> new int[1])[0]++;
        }
        StringBuilder sb = new StringBuilder();
        sb.append("骨骼分组（挂点建议用这些名字，会带走它下面所有 cube）：\n");
        for (Map.Entry<String, int[]> entry : bones.entrySet()) {
            String name = entry.getKey();
            AttachAnchor anchor = rule.anchors().get(name);
            sb.append("  ").append(name.isEmpty() ? "(无骨骼)" : name)
                    .append("  ×").append(entry.getValue()[0]);
            sb.append(anchor == null ? "  —— 无挂点" : "  → " + anchor);
            sb.append('\n');
        }
        sb.append("共 ").append(count).append(" 个材质分组（cube）；groups cube 看逐个名字，也可以直接拿 cube 名建挂点\n");
        sb.append("用 anchor <名字> 建/切挂点；两者都没点到的分组走兜底挂点 \"*\"");
        return sb.toString();
    }

    /** cube 级名单：骨骼去重后仍然太多时（只想改某一面）用这条。 */
    private static String groupCubes() {
        AttachRule rule = AttachFocus.requireRule();
        ObjInstance instance = AttachmentRuntime.instanceFor(rule);
        if (instance == null) {
            throw new IllegalArgumentException("这条规则还没指定模型");
        }
        StringBuilder sb = new StringBuilder("材质分组（cube）：\n");
        for (int i = 0, n = instance.groupCount(); i < n; i++) {
            String name = instance.groupName(i);
            AttachAnchor anchor = rule.anchors().get(name);
            sb.append("  ").append(i).append(". ").append(name == null || name.isEmpty() ? "(未命名)" : name);
            String bone = instance.boneNameOf(i);
            if (!bone.isEmpty()) {
                sb.append("  [").append(bone).append(']');
            }
            sb.append(anchor == null ? "  —— 无挂点" : "  → " + anchor);
            sb.append('\n');
        }
        return sb.toString();
    }

    private static String anchor(List<String> tk) {
        AttachRule rule = AttachFocus.requireRule();
        String arg = tk.isEmpty() ? "list" : tk.get(0).toLowerCase(Locale.ROOT);
        if (arg.equals("list")) {
            if (!rule.hasAnchors()) {
                return "这条规则还没有挂点";
            }
            StringBuilder sb = new StringBuilder("挂点：\n");
            for (Map.Entry<String, AttachAnchor> entry : rule.anchors().entrySet()) {
                sb.append("  ").append(entry.getKey()).append(" → ").append(entry.getValue()).append('\n');
            }
            return sb.toString();
        }
        if (arg.equals("del")) {
            String group = AttachFocus.anchorGroup();
            if (group == null || !rule.removeAnchor(group)) {
                return "没有可删的挂点";
            }
            AttachFocus.touch();
            AttachFocus.setAnchorGroup(null);
            return "已删除挂点 " + group;
        }
        AttachFocus.setAnchorGroup(arg);
        AttachAnchor anchor = AttachFocus.requireAnchor();
        if (anchor.part() == null) {
            anchor.setPart(AttachPart.defaultForSlot(rule.slot()));
        }
        AttachFocus.touch();
        return "挂点 " + anchor.group() + "：" + describeAnchor(anchor);
    }

    private static String part(List<String> tk) {
        AttachAnchor anchor = armorAnchor();
        String arg = require(tk, 0, "骨骼名");
        AttachPart parsed = AttachPart.parse(arg);
        if (parsed == null) {
            throw new IllegalArgumentException("不认识的骨骼名 " + arg + "；可用：" + partNames());
        }
        anchor.setPart(parsed);
        AttachFocus.touch();
        return anchor.group() + " → " + parsed.bone() + "（" + parsed.label() + "）";
    }

    private static String partNames() {
        StringBuilder sb = new StringBuilder();
        for (AttachPart part : AttachPart.values()) {
            if (sb.length() > 0) {
                sb.append(" / ");
            }
            sb.append(part.bone());
        }
        return sb.toString();
    }

    private static String triple(int group, List<String> tk) {
        AttachKnobs knobs = knobs();
        if (tk.isEmpty()) {
            return knobs.label(group) + "=" + vec(knobs.get(group, 0), knobs.get(group, 1), knobs.get(group, 2));
        }
        for (int axis = 0; axis < 3; axis++) {
            knobs.set(group, axis, (float) needDouble(tk, axis, "值"));
        }
        return knobs.describe();
    }

    /** 当前通路该用哪套旋钮：护甲看挂点，手持看场景姿态。 */
    private static AttachKnobs knobs() {
        AttachRule rule = AttachFocus.requireRule();
        return rule.kind() == AttachRule.Kind.ARMOR
                ? new AttachKnobs.AnchorKnobs(AttachFocus.requireAnchor())
                : new AttachKnobs.PoseKnobs(rule, AttachFocus.context());
    }

    private static String scale(List<String> tk) {
        AttachRule rule = AttachFocus.requireRule();
        if (rule.kind() == AttachRule.Kind.ARMOR) {
            return triple(AttachKnobs.THIRD, tk);
        }
        if (tk.isEmpty()) {
            return "scale=" + fmt(pose().scale()) + "  fit=" + fmt(pose().fitSize());
        }
        double v = needDouble(tk, 0, "缩放");
        putPose(pose().toBuilder().scale((float) v).build());
        return new AttachKnobs.PoseKnobs(rule, AttachFocus.context()).describe();
    }

    private static String tint(List<String> tk) {
        AttachRule rule = AttachFocus.requireRule();
        String arg = require(tk, 0, "颜色");
        int argb = AttachColor.parse(arg, AttachColor.UNSET);
        if (argb == AttachColor.UNSET && !arg.toLowerCase(Locale.ROOT).startsWith("un")) {
            throw new IllegalArgumentException("读不懂的颜色 " + arg + "（支持 #RGB / #RRGGBB / #AARRGGBB / 0xRRGGBB / unset / skip）");
        }
        if (rule.kind() == AttachRule.Kind.ARMOR) {
            AttachAnchor anchor = armorAnchor();
            anchor.setTint(argb == AttachColor.UNSET ? 0xFF_FF_FF_FF : argb);
            AttachFocus.touch();
            return anchor.group() + " tint=" + AttachColor.pretty(anchor.tintARGB());
        }
        rule.setTint(argb);
        AttachFocus.touch();
        return rule.id() + " 规则色=" + AttachColor.pretty(rule.tintARGB());
    }

    private static String reset() {
        AttachKnobs knobs = knobs();
        knobs.reset();
        return "已复位：" + knobs.describe();
    }

    private static String ctx(ObjAttachmentStore store, List<String> tk) {
        String arg = tk.isEmpty() ? "list" : tk.get(0);
        if (arg.equalsIgnoreCase("list")) {
            StringBuilder sb = new StringBuilder("可用场景（当前=" + AttachFocus.context().getSerializedName() + "）：\n");
            for (ItemDisplayContext value : ItemDisplayContext.values()) {
                sb.append("  ").append(value.getSerializedName());
                if (value == AttachFocus.context()) {
                    sb.append("   ← 当前");
                }
                sb.append('\n');
            }
            return sb.toString();
        }
        ItemDisplayContext parsed = AttachRule.parseContext(arg);
        if (parsed == null) {
            throw new IllegalArgumentException("不认识的场景名 " + arg + "，/objattach ctx list 看全部");
        }
        AttachFocus.setContext(parsed);
        AttachRule rule = AttachFocus.requireRule();
        rule.poseFor(parsed, true);
        store.touch();
        return "已切到场景 " + parsed.getSerializedName() + "：" + new AttachKnobs.PoseKnobs(rule, parsed).describe();
    }

    private static String pose(List<String> tk) {
        AttachRule rule = AttachFocus.requireRule();
        ItemDisplayContext context = AttachFocus.context();
        AttachKnobs.PoseKnobs knobs = new AttachKnobs.PoseKnobs(rule, context);
        String what = require(tk, 0, "off|rot|anchor|fit|scale|neutral").toLowerCase(Locale.ROOT);
        switch (what) {
            case "off", "offset" -> {
                for (int axis = 0; axis < 3; axis++) {
                    knobs.set(AttachKnobs.OFFSET, axis, (float) needDouble(tk, axis + 1, "偏移"));
                }
            }
            case "rot", "rotation" -> {
                for (int axis = 0; axis < 3; axis++) {
                    knobs.set(AttachKnobs.ROTATION, axis, (float) needDouble(tk, axis + 1, "旋转"));
                }
            }
            case "anchor", "panchor" -> {
                for (int axis = 0; axis < 3; axis++) {
                    knobs.set(AttachKnobs.THIRD, axis, (float) needDouble(tk, axis + 1, "锚点"));
                }
            }
            case "fit", "fitSize" -> putPose(pose().toBuilder().fitSize(fitValue(require(tk, 1, "格长"))).build());
            case "scale" -> putPose(pose().toBuilder().scale((float) needDouble(tk, 1, "缩放")).build());
            case "neutral", "neutralize" -> putPose(pose().toBuilder()
                    .neutralizeVanillaOffset(bool(tk.subList(1, tk.size()), pose().neutralizesVanillaOffset())).build());
            default -> throw new IllegalArgumentException("pose 只接受 off/rot/anchor/fit/scale/neutral，收到 " + what);
        }
        return knobs.describe();
    }

    private static String fit(List<String> tk) {
        float v = fitValue(tk.isEmpty() ? "off" : tk.get(0));
        putPose(pose().toBuilder().fitSize(v).build());
        return "fitSize=" + fmt(v) + (v <= 0.0F ? "（关闭，改用 scale）" : "") + "\n" + poseDescribe();
    }

    private static float fitValue(String raw) {
        if (raw.equalsIgnoreCase("off") || raw.equalsIgnoreCase("none")) {
            return 0.0F;
        }
        return (float) Double.parseDouble(raw);
    }

    private static String panchor(List<String> tk) {
        AttachKnobs.PoseKnobs knobs = new AttachKnobs.PoseKnobs(AttachFocus.requireRule(), AttachFocus.context());
        for (int axis = 0; axis < 3; axis++) {
            knobs.set(AttachKnobs.THIRD, axis, (float) needDouble(tk, axis, "锚点"));
        }
        return knobs.describe();
    }

    private static String pscale(List<String> tk) {
        float v = (float) needDouble(tk, 0, "缩放");
        putPose(pose().toBuilder().scale(v).build());
        return poseDescribe();
    }

    private static String poseDescribe() {
        return new AttachKnobs.PoseKnobs(AttachFocus.requireRule(), AttachFocus.context()).describe();
    }

    private static ObjItemPose pose() {
        return AttachFocus.pose();
    }

    private static void putPose(ObjItemPose pose) {
        AttachFocus.requireRule().putPose(AttachFocus.context(), pose);
        AttachFocus.touch();
    }

    private static String layer(ObjAttachmentStore store, List<String> tk) {
        AttachRule rule = AttachFocus.requireRule();
        if (tk.isEmpty() || tk.get(0).equalsIgnoreCase("list")) {
            return "层着色：" + layerSummary(rule) + "\n（skip=整层不画，unset=交回原版；层号从 1 开始）";
        }
        int index = (int) needDouble(tk, 0, "层号") - 1;
        if (index < 0) {
            throw new IllegalArgumentException("层号从 1 开始");
        }
        if (tk.size() < 2) {
            return "第 " + (index + 1) + " 层 = " + AttachColor.pretty(rule.layerTint(index));
        }
        int argb = AttachColor.parse(tk.get(1), AttachColor.UNSET);
        rule.setLayerTint(index, argb);
        store.touch();
        return "第 " + (index + 1) + " 层 = " + AttachColor.pretty(rule.layerTint(index))
                + (argb == 0 ? "（整层不画）" : "");
    }

    private static String slot(ObjAttachmentStore store, List<String> tk) {
        AttachRule rule = AttachFocus.requireRule();
        String arg = tk.isEmpty() ? "list" : tk.get(0).toLowerCase(Locale.ROOT);
        if (arg.equals("list")) {
            StringBuilder sb = new StringBuilder("可选槽位（当前=" + (rule.slot() == null ? "自动" : rule.slot().getName()) + "）：\n");
            for (EquipmentSlot value : EquipmentSlot.values()) {
                sb.append("  ").append(value.getName()).append('\n');
            }
            return sb.toString();
        }
        EquipmentSlot parsed = AttachRule.parseSlot(arg);
        if (parsed == null && !arg.equals("none") && !arg.equals("auto")) {
            throw new IllegalArgumentException("不认识的槽位 " + arg + "，/objattach slot list 看全部");
        }
        rule.setSlot(parsed);
        if (parsed != null && rule.kind() == AttachRule.Kind.ARMOR) {
            // 换了槽位就把「没点名的挂点」对齐到该槽的默认骨骼，省得整套重配
            rule.bindDefaultParts(parsed);
        }
        store.touch();
        return "槽位=" + (parsed == null ? "自动（问 ArmorItem）" : parsed.getName());
    }

    private static String model(ObjAttachmentStore store, List<String> tk) {
        AttachRule rule = AttachFocus.requireRule();
        String arg = require(tk, 0, "ns:路径");
        if (arg.equalsIgnoreCase("none")) {
            rule.setModel(null);
            store.touch();
            return "已清空模型";
        }
        ResourceLocation id = parseId(arg);
        rule.setModel(id);
        ObjMeshLib.meshes().declare(id);
        AttachmentRuntime.clear();
        store.touch();
        return "模型=" + id + "（已登记给管理器，下一次资源重载起生效；bbmodel/geo.json 会自动按 1/16 解析）";
    }

    private static String anim(ObjAttachmentStore store, List<String> tk) {
        AttachRule rule = AttachFocus.requireRule();
        String arg = require(tk, 0, "ns:路径");
        if (arg.equalsIgnoreCase("none")) {
            rule.setAnimation(null);
            store.touch();
            return "改回网格自带的内嵌动画";
        }
        ResourceLocation id = parseId(arg);
        rule.setAnimation(id);
        ObjMeshLib.meshes().declareAnimation(id);
        AttachmentRuntime.clear();
        store.touch();
        return "动画=" + id;
    }

    private static String item(ObjAttachmentStore store, List<String> tk) {
        AttachRule rule = AttachFocus.requireRule();
        String op = tk.isEmpty() ? "list" : tk.get(0).toLowerCase(Locale.ROOT);
        switch (op) {
            case "list" -> {
                if (rule.items().isEmpty()) {
                    return "这条规则没点名物品（靠标签命中时也要点名一件才方便试穿）";
                }
                return "物品：" + rule.items();
            }
            case "clear" -> {
                rule.clearItems();
                store.touch();
                return "已清空物品列表";
            }
            case "add" -> {
                ResourceLocation id = parseId(require(tk, 1, "ns:id"));
                boolean had = rule.items().contains(id);
                rule.addItem(id);
                store.touch();
                return (had ? "本来就有 " : "已加入物品 ") + id + AttachmentClient.needExtensionHint();
            }
            case "remove", "del" -> {
                ResourceLocation id = parseId(require(tk, 1, "ns:id"));
                boolean removed = rule.items().contains(id);
                rule.removeItem(id);
                store.touch();
                return removed ? "已移除 " + id : "本来就没有 " + id;
            }
            default -> throw new IllegalArgumentException("item 只接受 list/add/remove/clear，收到 " + op);
        }
    }

    private static String tag(ObjAttachmentStore store, List<String> tk) {
        AttachRule rule = AttachFocus.requireRule();
        String op = tk.isEmpty() ? "list" : tk.get(0).toLowerCase(Locale.ROOT);
        switch (op) {
            case "list" -> {
                if (rule.tags().isEmpty()) {
                    return "这条规则没用到标签";
                }
                StringBuilder sb = new StringBuilder("标签：\n");
                rule.tags().forEach(t -> sb.append("  ").append(t.location()).append('\n'));
                return sb.toString();
            }
            case "clear" -> {
                rule.clearTags();
                store.touch();
                return "已清空标签列表";
            }
            case "add" -> {
                TagKey<Item> key = TagKey.create(Registries.ITEM, parseId(require(tk, 1, "ns:id")));
                rule.addTag(key);
                store.touch();
                return "已加入标签 " + key.location()
                        + "\n标签成员要等数据加载完才知道，所以启动时会接管所有未认领的物品槽位扩展——"
                        + "若这次启动没接管成功（见 /objattach info），需要重启客户端";
            }
            case "remove", "del" -> {
                TagKey<Item> key = TagKey.create(Registries.ITEM, parseId(require(tk, 1, "ns:id")));
                boolean removed = false;
                for (TagKey<Item> existing : rule.tags()) {
                    if (existing.location().equals(key.location())) {
                        removed = true;
                        break;
                    }
                }
                rule.removeTag(key);
                store.touch();
                return removed ? "已移除 " + key.location() : "本来就没有 " + key.location();
            }
            default -> throw new IllegalArgumentException("tag 只接受 list/add/remove/clear，收到 " + op);
        }
    }

    private static String ds(List<String> tk) {
        AttachRule rule = AttachFocus.requireRule();
        Boolean next;
        if (tk.isEmpty()) {
            next = rule.doubleSided() == null ? Boolean.TRUE : !rule.doubleSided();
        } else {
            String v = tk.get(0).toLowerCase(Locale.ROOT);
            next = switch (v) {
                case "auto", "material", "材质" -> null;
                default -> bool(tk, rule.doubleSided() != null && rule.doubleSided());
            };
        }
        rule.setDoubleSided(next);
        AttachFocus.touch();
        return "doubleSided=" + (next == null ? "auto（沿用材质）" : next);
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

    private static String require(List<String> tk, int index, String name) {
        if (tk.size() <= index || tk.get(index).isBlank()) {
            throw new IllegalArgumentException("缺参数：" + name);
        }
        return tk.get(index);
    }

    private static double needDouble(List<String> tk, int index, String name) {
        String raw = require(tk, index, name);
        try {
            return Double.parseDouble(raw);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(name + " 得是数字，收到 " + raw);
        }
    }

    /** 裸着写就是翻转，给了 on/off 就照办。 */
    private static boolean bool(List<String> tk, boolean fallback) {
        Boolean value = boolOrNull(tk);
        return value == null ? !fallback : value;
    }

    @Nullable
    private static Boolean boolOrNull(List<String> tk) {
        if (tk.isEmpty()) {
            return null;
        }
        return switch (tk.get(0).toLowerCase(Locale.ROOT)) {
            case "on", "true", "1", "yes", "开" -> Boolean.TRUE;
            case "off", "false", "0", "no", "关" -> Boolean.FALSE;
            default -> null;
        };
    }

    private static ResourceLocation parseId(String raw) {
        try {
            return ResourceLocation.parse(raw.trim());
        } catch (RuntimeException e) {
            throw new IllegalArgumentException("id 要写成 ns:path，收到 " + raw);
        }
    }

    private static String vec(float x, float y, float z) {
        return "(" + fmt(x) + ", " + fmt(y) + ", " + fmt(z) + ")";
    }

    private static String fmt(float v) {
        return String.format(Locale.ROOT, "%.4g", v);
    }
}
