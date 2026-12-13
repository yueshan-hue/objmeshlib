package net.objmeshlib.internal.client.attach;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.InventoryScreen;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemDisplayContext;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.api.distmarker.OnlyIn;
import net.objmeshlib.api.ObjMeshLib;
import net.objmeshlib.api.ObjInstance;
import net.objmeshlib.api.attach.AttachAnchor;
import net.objmeshlib.api.attach.AttachRule;
import net.objmeshlib.api.attach.ObjAttachmentStore;
import net.neoforged.neoforge.client.gui.widget.ExtendedSlider;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.lwjgl.glfw.GLFW;

import java.util.ArrayList;
import java.util.List;

/**
 * 游戏内挂点编辑器面板（内部实现，只在 dev 环境可达）。
 *
 * <h2>为什么非要有界面</h2>
 * 「护甲到底偏了几毫米」这件事没法靠读数字判断，只能边拖边看。所以面板右侧是一个真的把
 * 玩家画出来的预览（走 {@link InventoryScreen#renderEntityInInventory}，因此
 * {@code getGenericArmorModel} 与 {@code getCustomRenderer} 两条通路都会被完整跑一遍——
 * 面板里看到的就是游戏里会出现的），左侧三组滑杆分别写偏移 / 旋转 / 缩放（手持则是锚点）。
 *
 * <h2>不暂停</h2>
 * {@link #isPauseScreen()} 返回 {@code false}：骨骼要继续保持动画，否则摆臂、低头这些
 * 「挂点跟不跟得上」的关键表现根本看不到。
 *
 * <h2>改动怎么落地</h2>
 * 滑杆直接写 {@link AttachAnchor#transform()} 或替换规则里的 {@code ObjItemPose}，
 * 渲染每帧读同一份对象，所以拖动即所见；落盘只调用 {@link AttachFocus#touch()} 标脏，
 * 由 {@code AttachmentRuntime} 每 40 tick 写一次文件，拖滑杆不会造成每帧 IO。
 */
@OnlyIn(Dist.CLIENT)
public final class AttachEditorScreen extends Screen {
    /** 宽松档行距，只在逻辑高度够用时采用。 */
    private static final int ROW_H_WIDE = 14;
    /**
     * 紧凑档行距。GUI 比例调到 2（854x480 窗口下逻辑高度只剩 240）时，按 14px 排完
     * 三组滑杆就已经顶到右下按钮区，读数行一行都塞不进去——以前正是这样整块消失的。
     */
    private static final int ROW_H_TIGHT = 11;
    private static final int GROUP_LABEL_H = 9;

    private int colX;
    private int colW;
    private int rowH = ROW_H_WIDE;
    private int sliderH = 13;
    private int sliderBottom;
    private int boxX1;
    private int boxY1;
    private int boxX2;
    private int boxY2;
    private boolean hasPreview;

    private float previewYaw = 0.0F;
    private float previewPitch = 0.0F;
    private boolean dragging;
    private boolean showHelp;

    private AttachEditorScreen() {
        super(Component.literal("挂点编辑器"));
    }

    /** {@code rule == null} 时沿用当前选中项；没有任何规则就先读一遍配置。 */
    public static void open(AttachRule rule) {
        ObjAttachmentStore store = ObjMeshLib.attachments();
        AttachRule target = rule != null ? rule : AttachFocus.rule();
        if (target == null) {
            List<AttachRule> rules = store.rules();
            if (!rules.isEmpty()) {
                target = rules.get(0);
            }
        }
        AttachFocus.setRule(target);
        if (AttachFocus.rule() == null) {
            AttachCommands.tell("挂点表是空的：先 /objattach new armor <id>，或删掉 config/"
                    + store.configFile().getFileName() + " 让库重新生成模板");
            return;
        }
        Minecraft.getInstance().setScreen(new AttachEditorScreen());
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    @Override
    protected void init() {
        if (AttachFocus.rule() == null) {
            // reload / del 之后选中项被剪掉了，没东西可编辑就直接收工，不要把异常抛进 GUI 初始化
            if (this.minecraft != null) {
                this.minecraft.setScreen(null);
            }
            return;
        }
        this.colX = 6;
        this.colW = Math.min(214, this.width - 12);
        boolean tight = this.height < 250;
        this.rowH = tight ? ROW_H_TIGHT : ROW_H_WIDE;
        this.sliderH = tight ? 10 : 13;
        int y = 16;

        // —— 规则切换 ——
        this.addRenderableWidget(pagerButton(this.colX, y, 14, "◀", b -> shiftRule(-1)));
        this.addRenderableWidget(Button.builder(Component.literal(summary()),
                        b -> shiftRule(1))
                .bounds(this.colX + 16, y, this.colW - 56, this.rowH).build());
        this.addRenderableWidget(pagerButton(this.colX + this.colW - 38, y, 14, "▶", b -> shiftRule(1)));
        this.addRenderableWidget(pagerButton(this.colX + this.colW - 22, y, 14, "＋", b -> {
            AttachCommands.run("new armor");
            refresh();
        }));
        y += this.rowH + 2;

        // —— 挂点 / 场景切换 ——
        this.addRenderableWidget(pagerButton(this.colX, y, 14, "◀", b -> shiftTarget(-1)));
        this.addRenderableWidget(Button.builder(Component.literal(targetSummary()), b -> shiftTarget(1))
                .bounds(this.colX + 16, y, this.colW - 32, this.rowH).build());
        y += this.rowH + 3;

        // —— 三组滑杆 ——
        AttachKnobs knobs = knobs();
        y = sliderGroup(y, AttachKnobs.OFFSET, knobs);
        y = sliderGroup(y, AttachKnobs.ROTATION, knobs);
        this.sliderBottom = sliderGroup(y, AttachKnobs.THIRD, knobs);

        // —— 预览框 ——
        int left = this.colX + this.colW + 8;
        this.hasPreview = this.width - left >= 84;
        if (this.hasPreview) {
            this.boxX1 = left;
            this.boxY1 = 16;
            this.boxX2 = this.width - 6;
            this.boxY2 = Math.min(this.height - 44, 16 + 210);
        }

        // —— 右下操作区 ——
        int by = this.height - 26;
        int bx = this.width - 6;
        bx = addAction(bx, by, "脱下", b -> {
            AttachCommands.run("take");
            refresh();
        });
        bx = addAction(bx, by, "试穿", b -> {
            AttachCommands.run("wear");
            refresh();
        });
        bx = addAction(bx, by, "存盘", b -> {
            AttachCommands.run("save");
            refresh();
        });
        bx = addAction(bx, by, "重载", b -> {
            AttachCommands.run("reload");
            refresh();
        });
        bx = addAction(bx, by, "复位", b -> {
            AttachCommands.run("reset");
            refresh();
        });
        addAction(bx - 16, by, "帮助", b -> this.showHelp = !this.showHelp);
    }

    private int sliderGroup(int y, int group, AttachKnobs knobs) {
        this.addRenderableWidget(new KnobSlider(this.colX, y + GROUP_LABEL_H, this.colW, this.sliderH, knobs, group, 0, "X"));
        this.addRenderableWidget(new KnobSlider(this.colX, y + GROUP_LABEL_H + this.rowH, this.colW, this.sliderH, knobs, group, 1, "Y"));
        this.addRenderableWidget(new KnobSlider(this.colX, y + GROUP_LABEL_H + 2 * this.rowH, this.colW, this.sliderH, knobs, group, 2, "Z"));
        return y + GROUP_LABEL_H + 3 * this.rowH + 3;
    }

    private Button pagerButton(int x, int y, int w, String label, Button.OnPress onPress) {
        return this.addRenderableWidget(Button.builder(Component.literal(label), onPress).bounds(x, y, w, this.rowH).build());
    }

    private int addAction(int rightEdge, int y, String label, Button.OnPress onPress) {
        int w = Math.max(28, this.font.width(label) + 10);
        this.addRenderableWidget(Button.builder(Component.literal(label), onPress).bounds(rightEdge - w, y, w, this.rowH + 2).build());
        return rightEdge - w - 3;
    }

    // ------------------------------------------------------------------
    // 内容
    // ------------------------------------------------------------------

    private AttachKnobs knobs() {
        AttachRule rule = AttachFocus.requireRule();
        return rule.kind() == AttachRule.Kind.ARMOR
                ? new AttachKnobs.AnchorKnobs(AttachFocus.requireAnchor())
                : new AttachKnobs.PoseKnobs(rule, AttachFocus.context());
    }

    private String summary() {
        AttachRule rule = AttachFocus.rule();
        if (rule == null) {
            return "（无规则）";
        }
        ObjAttachmentStore store = ObjMeshLib.attachments();
        int index = store.rules().indexOf(rule);
        return (index < 0 ? "?" : String.valueOf(index + 1)) + "/" + store.rules().size()
                + " " + rule.id() + (rule.enabled() ? "" : " ×");
    }

    private String targetSummary() {
        AttachRule rule = AttachFocus.rule();
        if (rule == null) {
            return "—";
        }
        if (rule.kind() == AttachRule.Kind.ARMOR) {
            AttachAnchor anchor = AttachFocus.anchor();
            String group = anchor == null ? "（无）" : anchor.group();
            String part = anchor == null || anchor.part() == null ? "auto" : anchor.part().bone();
            return "挂点 " + group + " → " + part;
        }
        return "场景 " + AttachFocus.context().getSerializedName();
    }

    /** 换规则或换挂点后重建滑杆（数值不同，必须重新生成）。 */
    private void refresh() {
        AttachFocus.touch();
        this.rebuildWidgets();
    }

    private void shiftRule(int delta) {
        ObjAttachmentStore store = ObjMeshLib.attachments();
        List<AttachRule> rules = store.rules();
        if (rules.isEmpty()) {
            return;
        }
        int index = rules.indexOf(AttachFocus.rule());
        int next = Math.max(0, Math.min(rules.size() - 1, (index < 0 ? 0 : index) + delta));
        AttachFocus.setRule(rules.get(next));
        this.rebuildWidgets();
    }

    private void shiftTarget(int delta) {
        AttachRule rule = AttachFocus.rule();
        if (rule == null) {
            return;
        }
        if (rule.kind() == AttachRule.Kind.ARMOR) {
            List<String> keys = anchorKeys(rule);
            if (keys.isEmpty()) {
                AttachFocus.setAnchorGroup(AttachAnchor.FALLBACK_KEY);
            } else {
                int index = Math.max(0, keys.indexOf(AttachFocus.anchorGroup()));
                AttachFocus.setAnchorGroup(keys.get((index + delta + keys.size()) % keys.size()));
            }
        } else {
            ItemDisplayContext[] all = ItemDisplayContext.values();
            int index = AttachFocus.context().ordinal();
            AttachFocus.setContext(all[Math.floorMod(index + delta, all.length)]);
        }
        this.rebuildWidgets();
    }

    /**
     * 挂点轮换顺序要稳定，所以自己排：{@code AttachRule#anchors()} 返回的是 {@code Map.copyOf}
     * 快照，迭代序不保证与 JSON 一致，直接拿会让「▶」在两次点击之间跳来跳去。
     * 候选 = 已配挂点 ∪ 模型骨骼（见 {@link #boneCandidates}），兜底锚点 {@code "*"} 永远排到最后。
     */
    private List<String> anchorKeys(AttachRule rule) {
        List<String> keys = new ArrayList<>(boneCandidates(rule));
        for (String configured : rule.anchors().keySet()) {
            if (!keys.contains(configured)) {
                keys.add(configured);
            }
        }
        keys.sort((a, b) -> {
            if (a.equals(b)) {
                return 0;
            }
            if (a.equals(AttachAnchor.FALLBACK_KEY)) {
                return 1;
            }
            if (b.equals(AttachAnchor.FALLBACK_KEY)) {
                return -1;
            }
            return a.compareTo(b);
        });
        return keys;
    }

    /**
     * 模型里可选的骨骼名（= Blockbench 大纲里的 cube group），按出现顺序去重。
     *
     * <p>为什么候选用骨骼而不是 {@code ObjMaterialGroup#name()}：bbmodel 解析出的分组名是
     * <b>cube 名</b>，一把刀动辄七八十个、还带 {@code #n} 后缀，列进面板既滚不完也不是用户想要的
     * 粒度；骨骼只有几根，且「整组跟胸口走」正是护甲挂点的语义。只改某一面的用户仍可用
     * {@code /objattach anchor <cube名>} 手输——查找时 cube 名是次级键，照样生效。
     */
    public static List<String> boneCandidates(AttachRule rule) {
        ObjInstance instance = AttachmentRuntime.instanceFor(rule);
        if (instance == null) {
            return List.of();
        }
        List<String> out = new ArrayList<>();
        for (int i = 0, n = instance.groupCount(); i < n; i++) {
            String bone = instance.boneNameOf(i);
            if (!bone.isEmpty() && !out.contains(bone)) {
                out.add(bone);
            }
        }
        return out;
    }

    // ------------------------------------------------------------------
    // 渲染
    // ------------------------------------------------------------------

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        super.render(graphics, mouseX, mouseY, partialTick);
        Font font = this.font;
        // 标题贴左列：以前居中画在整屏宽度上，正好压在预览框的提示字上面
        graphics.drawString(font, this.title, this.colX, 4, 0xFF_FFFF, false);
        if (this.hasPreview) {
            renderPreview(graphics, mouseX, mouseY);
        }
        // 完整读数：滑杆里的字太窄容易被截断，这里补一份。
        // 只能从滑杆底边往下排——早先是拿 height-40 往上排，GUI 比例一矮就直接糊在第三组
        // 滑杆上（截图已证实），读到一半还超出左列宽度被别的字压住。
        int by = this.sliderBottom + 5;
        for (String line : readout()) {
            if (by + 9 > this.height - 26) {
                break;  // 给右下操作区留位置，宁可少读一行也不叠到按钮上
            }
            graphics.drawString(font, font.plainSubstrByWidth(line, this.colW), this.colX, by, 0xFF_C0C0C0, false);
            by += 10;
        }
        if (this.showHelp) {
            renderHelp(graphics);
        }
    }

    /** 自上而下排，所以列表就是显示顺序。 */
    private List<String> readout() {
        List<String> out = new ArrayList<>(4);
        out.add(AttachFocus.describe());
        String knobsLine;
        try {
            knobsLine = knobs().describe();
        } catch (RuntimeException e) {
            // 选中项可能在 reload 之后失效，读数行不能把整个面板带倒
            knobsLine = "（数值待选：" + e.getMessage() + "）";
        }
        out.add(knobsLine);
        AttachRule rule = AttachFocus.rule();
        if (rule != null) {
            ObjInstance instance = AttachmentRuntime.instanceFor(rule);
            out.add("分组 " + (instance == null ? 0 : instance.groupCount())
                    + " 个  挂点 " + rule.anchors().size() + " 条  姿态 " + rule.poses().size() + " 条"
                    + AttachTryOn.status());
        }
        return out;
    }

    private void renderHelp(GuiGraphics graphics) {
        String[] lines = {
                "◀▶ / [ ]  换规则      第二行 ◀▶ / , .  换挂点或场景",
                "滑杆：左键拖；选中后 ←→ 微调；按住拖动右侧预览可转视角",
                "R 复位当前目标   W 试穿   T 脱下   S 存盘   L 重载   Esc 关闭",
                "数值同时可用 /objattach 命令改，两边共用同一个选中项",
        };
        int y = this.height / 2 - lines.length * 6;
        graphics.fill(this.width / 2 - 150, y - 6, this.width / 2 + 150, y + lines.length * 12 + 2, 0xC0_101010);
        for (String line : lines) {
            graphics.drawCenteredString(this.font, line, this.width / 2, y, 0xFF_FFFF);
            y += 12;
        }
    }

    /**
     * 用原版物品栏那套「把实体画进 GUI」的做法画玩家本体。
     *
     * <p>刻意画真实玩家而不是复制体：护甲通路只认 {@code entity.getItemBySlot(...)}，
     * 而 {@link AttachTryOn} 已经保证「原件暂存、关闭退回」，所以这里看到的就是游戏里的样子。
     */
    private void renderPreview(GuiGraphics graphics, int mouseX, int mouseY) {
        LocalPlayer player = this.minecraft == null ? null : this.minecraft.player;
        if (player == null) {
            return;
        }
        graphics.fill(this.boxX1 - 2, this.boxY1 - 2, this.boxX2 + 2, this.boxY2 + 2, 0x60_00_00_00);
        graphics.enableScissor(this.boxX1, this.boxY1, this.boxX2, this.boxY2);
        float scale = player.getScale();
        int size = Math.max(16, (int) ((this.boxY2 - this.boxY1) * 0.42F / scale));
        Quaternionf body = new Quaternionf().rotateZ((float) Math.PI);
        Quaternionf cam = new Quaternionf().rotateX(this.previewPitch * 0.35F);
        body.mul(cam);
        Vector3f shift = new Vector3f(0.0F, player.getBbHeight() / 2.0F + 0.0625F * scale, 0.0F);
        float yawBody = player.yBodyRot;
        float yaw = player.getYRot();
        float pitch = player.getXRot();
        float headBody = player.yHeadRot;
        float headBodyO = player.yHeadRotO;
        player.yBodyRot = 180.0F + this.previewYaw;
        player.setYRot(180.0F + this.previewYaw);
        player.setXRot(-this.previewPitch * 20.0F);
        player.yHeadRot = player.getYRot();
        player.yHeadRotO = player.getYRot();
        try {
            InventoryScreen.renderEntityInInventory(graphics, (this.boxX1 + this.boxX2) / 2.0F,
                    (this.boxY1 + this.boxY2) / 2.0F, size, shift, body, cam, player);
        } finally {
            player.yBodyRot = yawBody;
            player.setYRot(yaw);
            player.setXRot(pitch);
            player.yHeadRot = headBody;
            player.yHeadRotO = headBodyO;
            graphics.disableScissor();
        }
        // 提示画在框外下沿：画在框上方会和标题抢同一行
        graphics.drawString(this.font, "拖动可转视角", this.boxX1, this.boxY2 + 4, 0xFF_909090, false);
    }

    @Override
    public void onClose() {
        if (AttachTryOn.hasStash()) {
            AttachCommands.tell(AttachTryOn.take());
        }
        ObjMeshLib.attachments().save();
        if (this.minecraft != null) {
            this.minecraft.setScreen(null);
        }
    }

    // ------------------------------------------------------------------
    // 输入
    // ------------------------------------------------------------------

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        if (this.hasPreview && inBox(mouseX, mouseY) && super.mouseClicked(mouseX, mouseY, button)) {
            return true;
        }
        this.dragging = this.hasPreview && inBox(mouseX, mouseY);
        return super.mouseClicked(mouseX, mouseY, button) || this.dragging;
    }

    @Override
    public boolean mouseReleased(double mouseX, double mouseY, int button) {
        this.dragging = false;
        return super.mouseReleased(mouseX, mouseY, button);
    }

    @Override
    public boolean mouseDragged(double mouseX, double mouseY, int button, double dragX, double dragY) {
        if (this.dragging) {
            this.previewYaw += (float) dragX * 0.9F;
            this.previewPitch = Math.clamp(this.previewPitch + (float) dragY * 0.02F, -3.0F, 3.0F);
            return true;
        }
        return super.mouseDragged(mouseX, mouseY, button, dragX, dragY);
    }

    private boolean inBox(double x, double y) {
        return x >= this.boxX1 - 2 && x <= this.boxX2 + 2 && y >= this.boxY1 - 2 && y <= this.boxY2 + 2;
    }

    @Override
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        // 1.21.1 里按键名判断行不通：Key.getDisplayName() 是 translatable，getString() 返回 null
        switch (keyCode) {
            case GLFW.GLFW_KEY_LEFT_BRACKET -> {
                shiftRule(-1);
                return true;
            }
            case GLFW.GLFW_KEY_RIGHT_BRACKET -> {
                shiftRule(1);
                return true;
            }
            case GLFW.GLFW_KEY_COMMA -> {
                shiftTarget(-1);
                return true;
            }
            case GLFW.GLFW_KEY_PERIOD -> {
                shiftTarget(1);
                return true;
            }
            case GLFW.GLFW_KEY_R -> {
                AttachCommands.run("reset");
                refresh();
                return true;
            }
            case GLFW.GLFW_KEY_W -> {
                AttachCommands.run("wear");
                refresh();
                return true;
            }
            case GLFW.GLFW_KEY_T -> {
                AttachCommands.run("take");
                refresh();
                return true;
            }
            case GLFW.GLFW_KEY_S -> {
                AttachCommands.run("save");
                return true;
            }
            case GLFW.GLFW_KEY_L -> {
                AttachCommands.run("reload");
                this.rebuildWidgets();
                return true;
            }
            case GLFW.GLFW_KEY_H -> {
                this.showHelp = !this.showHelp;
                return true;
            }
            default -> {
                // 左右方向键交给选中的滑杆微调，其余交给原版导航
            }
        }
        return super.keyPressed(keyCode, scanCode, modifiers);
    }

    /**
     * 一根挂点旋钮。
     *
     * <p>{@link ExtendedSlider#applyValue()} 在 NeoForge 那份实现里是空的（它只负责显示），
     * 所以写值必须自己覆写；{@code getValue()} 读的是「当前真实值」而不是进度比。
     * 构造器只直接赋值 {@code value} 进度、不会回调 {@code applyValue()}，所以字段还没初始化
     * 也不存在空指针窗口。
     */
    private static final class KnobSlider extends ExtendedSlider {
        private final AttachKnobs knobs;
        private final int group;
        private final int axis;

        KnobSlider(int x, int y, int width, int height, AttachKnobs knobs, int group, int axis, String axisLabel) {
            super(x, y, width, height, Component.literal(axisLabel + " "), Component.empty(),
                    knobs.min(group), knobs.max(group), knobs.get(group, axis),
                    knobs.step(group), group == AttachKnobs.ROTATION ? 0 : 3, true);
            this.knobs = knobs;
            this.group = group;
            this.axis = axis;
        }

        @Override
        protected void applyValue() {
            this.knobs.set(this.group, this.axis, (float) this.getValue());
        }
    }
}
