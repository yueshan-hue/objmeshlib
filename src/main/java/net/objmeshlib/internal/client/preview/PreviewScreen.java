package net.objmeshlib.internal.client.preview;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.Renderable;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import org.jetbrains.annotations.ApiStatus;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;

/**
 * 游戏内模型预览操控界面（内部实现，dev 与生产包均可用）。
 *
 * <p>刻意做成左侧半透明窄栏 + 不暂停游戏（{@link #isPauseScreen()} 返回 {@code false}）：
 * 玩家按住鼠标或继续观察世界时，模型预览始终可见；按 {@code O} 或 {@code ESC} 收起。
 *
 * <p>所有按钮与命令框都走 {@link PreviewCommands#executeForWeb(String)}，状态取自
 * {@link ModelPreview#stateJson()}，与本机网页面板、dev 聊天命令共用同一份状态和命令分派，
 * 任意一侧改动另两侧立即生效。本类只在客户端主线程运行，不并发碰 GL。
 */
@ApiStatus.Internal
public final class PreviewScreen extends Screen {
    private static final int MAX_W = 320;
    private static final int ROW = 22;
    private static final int ENTER = 257;
    private static final int KP_ENTER = 335;
    private static final int BG = 0xD80A0E14;
    private static final int EDGE = 0xFF38BDF8;
    private static final int DIVIDER = 0xFF334155;
    private static final int TEXT = 0xFFE6EDF3;
    private static final int MUTED = 0xFF93A4B8;
    private static final int OK = 0xFF4ADE80;
    private static final int ERR = 0xFFF87171;

    private static final String[] TABS = {"模型", "动画", "校准"};
    private static final int BODY_Y = 84;
    private record RowWidget(AbstractWidget widget, int y) {}
    private final List<RowWidget> rows = new ArrayList<>();
    private int scroll;
    private int maxScroll;
    private Button up;
    private Button down;

    private int tab;
    private JsonObject state = new JsonObject();
    private String feedback = "滚轮翻页，底部可输入命令";
    private boolean feedbackError;
    private long refreshTicks;
    private final List<Runnable> stateUpdaters = new ArrayList<>();

    private EditBox commandBox;

    public PreviewScreen() {
        super(Component.literal("ObjMeshLib Preview"));
    }

    int panelWidth() {
        return Math.min(MAX_W, Math.max(220, this.width / 2));
    }

    @Override
    protected void init() {
        String draft = this.commandBox == null ? "" : this.commandBox.getValue();
        this.state = ModelPreview.INSTANCE.stateJson();
        this.stateUpdaters.clear();
        this.rows.clear();
        int pw = panelWidth();
        int x = 10;
        int w = pw - 20;
        int y = 56;

        int tabW = (w - 56) / 3;
        for (int i = 0; i < TABS.length; i++) {
            final int index = i;
            Button b = addBtn((this.tab == i ? "[" : " ") + TABS[i], x + i * (tabW + 4), y, tabW,
                    () -> {
                        this.tab = index;
                        this.scroll = 0;
                        rebuildWidgets();
                    });
            if (this.tab == i) {
                b.active = false;
            }
        }
        this.up = addBtn("▲", x + w - 44, y, 20, () -> scrollBy(-1));
        this.down = addBtn("▼", x + w - 20, y, 20, () -> scrollBy(1));
        int start = this.renderables.size();
        y = BODY_Y;

        int bottom = this.height - 82;
        if (this.tab == 0) {
            buildModelTab(x, y, w);
        } else if (this.tab == 1) {
            buildAnimTab(x, y, w);
        } else {
            buildCalibTab(x, y, w);
        }
        int lastRow = 0;
        for (int i = start; i < this.renderables.size(); i++) {
            AbstractWidget widget = (AbstractWidget) this.renderables.get(i);
            this.rows.add(new RowWidget(widget, widget.getY()));
            lastRow = Math.max(lastRow, (widget.getY() - BODY_Y) / ROW);
        }
        this.maxScroll = Math.max(0, lastRow - (bottom - BODY_Y - 20) / ROW);
        scrollBy(0);

        this.commandBox = new EditBox(this.font, x, bottom + 6, w, 20,
                Component.literal("Command"));
        this.commandBox.setMaxLength(4096);
        this.commandBox.setValue(draft);
        this.commandBox.setHint(Component.literal("命令 · scale 2 / snap / list ..."));
        addRenderableWidget(this.commandBox);

        this.stateUpdaters.forEach(Runnable::run);
    }

    private void scrollBy(int delta) {
        this.scroll = Math.clamp(this.scroll + delta, 0, this.maxScroll);
        this.up.active = this.scroll > 0;
        this.down.active = this.scroll < this.maxScroll;
        for (RowWidget row : this.rows) {
            AbstractWidget widget = row.widget();
            int y = row.y() - this.scroll * ROW;
            widget.setY(y);
            widget.visible = y >= BODY_Y && y + widget.getHeight() <= this.height - 82;
            if (!widget.visible && widget == getFocused()) setFocused(null);
        }
    }

    @Override
    public boolean mouseScrolled(double x, double y, double horizontal, double vertical) {
        if (x <= panelWidth() && vertical != 0) {
            scrollBy(vertical < 0 ? 1 : -1);
            return true;
        }
        return super.mouseScrolled(x, y, horizontal, vertical);
    }

    private void buildModelTab(int x, int y, int w) {
        EditBox dir = input(x, y, w - 62, str(this.state, "lastDir", ""), "Directory");
        dir.setHint(Component.literal("目录或模型文件路径"));
        addBtn("打开", x + w - 58, y, 58, () -> run("list " + dir.getValue()));
        y += ROW;

        JsonArray queue = arr(this.state, "queue");
        int count = Math.min(5, queue.size());
        for (int i = 0; i < count; i++) {
            int slot = i;
            Button button = addBtn("", x, y, w, () -> run("show " + (queueIndex(slot) + 1)));
            this.stateUpdaters.add(() -> {
                int index = queueIndex(slot);
                String name = str(arr(this.state, "queue").get(index).getAsJsonObject(), "name", "");
                String prefix = index == intOf(this.state, "queueIndex", -1) ? "> " : "";
                button.setMessage(Component.literal(clip(prefix + (index + 1) + ". " + name, w - 10)));
            });
            y += ROW;
        }
        int third = (w - 8) / 3;
        addBtn("上一件", x, y, third, () -> run("prev"));
        addBtn("下一件", x + third + 4, y, third, () -> run("next"));
        addBtn("显示", x + 2 * (third + 4), y, third, () -> run("on"));
        y += ROW;
        addBtn("隐藏", x, y, third, () -> run("hide"));
        addBtn("重载", x + third + 4, y, third, () -> run("reload"));
        addBtn("截图", x + 2 * (third + 4), y, third, () -> run("snap"));
        y += ROW;
        toggle("自转", "spin", "spin", x, y, w / 2 - 2);
        toggle("包围盒", "box", "showBox", x + w / 2 + 2, y, w / 2 - 2);
        y += ROW;
        toggle("GPU", "gpu", "gpu", x, y, w / 2 - 2);
        toggle("自动截图", "snapauto", "snapOnLoad", x + w / 2 + 2, y, w / 2 - 2);
        y += ROW;
        toggle("跟随", "follow", "follow", x, y, w / 2 - 2);
        addBtn("固定位置", x + w / 2 + 2, y, w / 2 - 2, () -> run("here"));
        y += ROW;
        // 放置模式由操作者当场选：方块格适合对着建筑比尺寸，自由位适合摆场景
        int placeThird = (w - 8) / 3;
        addBtn("放方块格", x, y, placeThird, () -> run("place block"));
        addBtn("放自由位", x + placeThird + 4, y, placeThird, () -> run("place free"));
        Button copies = addBtn("副本", x + 2 * (placeThird + 4), y, placeThird, () -> run("placements"));
        this.stateUpdaters.add(() -> copies.setMessage(Component.literal(
                "副本 " + arr(this.state, "placements").size() + "·" + str(this.state, "placeMode", "free"))));
        y += ROW;
        // 结构组：多方块结构先起个名，后面几件 place 自动带组，整组平移 / 移除只用一条命令
        EditBox group = input(x, y, w - 122, str(this.state, "placeGroup", ""), "结构组名");
        group.setHint(Component.literal("结构组名（空＝散件）"));
        addBtn("归组", x + w - 118, y, 56, () -> run("group " + group.getValue()));
        addBtn("清组", x + w - 56, y, 56, () -> run("group clear"));
        y += ROW;
        addBtn("整组+1X", x, y, placeThird, () -> run("movegroup 1 0 0"));
        addBtn("整组-1X", x + placeThird + 4, y, placeThird, () -> run("movegroup -1 0 0"));
        Button groups = addBtn("组", x + 2 * (placeThird + 4), y, placeThird, () -> run("groups"));
        this.stateUpdaters.add(() -> groups.setMessage(Component.literal(
                "组 " + groupCount() + (str(this.state, "placeGroup", "").isEmpty() ? "" : "·" + str(this.state, "placeGroup", "")))));
    }

    /** 当前维度里出现了多少个不同的组（散件不算）。 */
    private int groupCount() {
        java.util.LinkedHashSet<String> names = new java.util.LinkedHashSet<>();
        for (JsonElement element : arr(this.state, "placements")) {
            String name = str(element.getAsJsonObject(), "group", "");
            if (!name.isEmpty()) {
                names.add(name.toLowerCase(java.util.Locale.ROOT));
            }
        }
        return names.size();
    }

    private int queueIndex(int slot) {
        int size = arr(this.state, "queue").size();
        int current = intOf(this.state, "queueIndex", -1);
        return Math.max(0, Math.min(current - 2, size - 5)) + slot;
    }

    private void buildAnimTab(int x, int y, int w) {
        toggle("播放动画", "anim", "animate", x, y, w / 2 - 2);
        addBtn("正常速度", x + w / 2 + 2, y, w / 2 - 2, () -> run("aspeed 1"));
        y += ROW;

        EditBox speed = input(x, y, w - 62, str(this.state, "animSpeed", "1"), "速率");
        syncInput(speed, () -> str(this.state, "animSpeed", "1"));
        addBtn("速率", x + w - 58, y, 58, () -> run("aspeed " + speed.getValue()));
        y += ROW;

        JsonArray clips = arr(this.state, "clips");
        for (int shown = 0; shown < clips.size(); shown++) {
            JsonObject c = clips.get(shown).getAsJsonObject();
            String name = str(c, "name", "#" + shown);
            Button button = addBtn("", x, y, w, () -> run("clip " + name));
            this.stateUpdaters.add(() -> button.setMessage(Component.literal(
                    (name.equals(str(this.state, "currentClip", "")) ? "> " : "") + clip(name, w - 16))));
            y += ROW;
        }
        EditBox at = input(x, y, w - 112, "0.5", "Freeze seconds");
        addBtn("定格", x + w - 108, y, 54, () -> run("atime " + at.getValue()));
        addBtn("继续", x + w - 52, y, 52, () -> run("atime off"));
        y += ROW;
        EditBox sweep = input(x, y, w - 108, "0 0.5 1", "Sweep seconds");
        addBtn("扫帧", x + w - 104, y, 52, () -> run("asweep " + sweep.getValue()));
        addBtn("停止", x + w - 50, y, 50, () -> run("asweep"));
    }

    private void buildCalibTab(int x, int y, int w) {
        toggle("自转", "spin", "spin", x, y, w / 2 - 2);
        toggle("包围盒", "box", "showBox", x + w / 2 + 2, y, w / 2 - 2);
        y += ROW;
        toggle("诊断网格", "probe", "probe", x, y, w / 2 - 2);
        toggle("GPU", "gpu", "gpu", x + w / 2 + 2, y, w / 2 - 2);
        y += ROW;
        toggle("跟随", "follow", "follow", x, y, w / 2 - 2);
        toggle("双面", "ds", "doubleSided", x + w / 2 + 2, y, w / 2 - 2);
        y += ROW;
        toggle("镜像 Z", "flipz", "mirrorZ", x, y, w / 2 - 2);
        toggle("翻转 V", "flipv", "flipV", x + w / 2 + 2, y, w / 2 - 2);
        y += ROW;

        numRow("显示缩放", "scale", this::displayScale, x, y, w);
        y += ROW;
        numRow("增加偏航", "yaw", () -> "45", x, y, w);
        y += ROW;
        numRow("距离", "dist", () -> str(this.state, "distance", "3"), x, y, w);
        y += ROW;
        numRow("解析缩放", "ps", () -> str(this.state, "parseScale", "0.0625"), x, y, w);
        y += ROW;
        Button align = addBtn("对齐", x, y, w - 104, () -> {
            String now = str(this.state, "align", "center");
            String next = "center".equals(now) ? "ground" : "ground".equals(now) ? "origin" : "center";
            run("align " + next);
        });
        this.stateUpdaters.add(() -> align.setMessage(
                Component.literal("对齐 " + str(this.state, "align", "center"))));
        addBtn("固定", x + w - 100, y, 48, () -> run("here"));
        addBtn("复位", x + w - 48, y, 48, () -> run("reset"));
    }

    private String displayScale() {
        return str(obj(obj(this.state, "transform"), "scale"), "x", "1");
    }

    private void syncInput(EditBox box, Supplier<String> value) {
        this.stateUpdaters.add(() -> {
            String current = value.get();
            if (!box.isFocused() && !box.getValue().equals(current)) box.setValue(current);
        });
    }

    private void numRow(String label, String cmd, Supplier<String> value, int x, int y, int w) {
        EditBox box = input(x, y, w - 92, value.get(), label);
        if (!cmd.equals("yaw")) syncInput(box, value);
        addBtn(label, x + w - 88, y, 88, () -> run(cmd + " " + box.getValue()));
    }

    private EditBox input(int x, int y, int w, String value, String hint) {
        EditBox box = new EditBox(this.font, x, y, w, 20, Component.literal(hint));
        box.setMaxLength(4096);
        box.setValue(value);
        box.setHint(Component.literal(hint));
        return addRenderableWidget(box);
    }

    private Button addBtn(String label, int x, int y, int w, Runnable action) {
        return addRenderableWidget(Button.builder(Component.literal(label), btn -> action.run())
                .bounds(x, y, w, 20).build());
    }

    private void toggle(String label, String cmd, String stateKey, int x, int y, int w) {
        Button b = addBtn(label, x, y, w, () -> run(cmd + (bool(this.state, stateKey) ? " off" : " on")));
        this.stateUpdaters.add(() -> b.setMessage(Component.literal(
                label + " [" + (bool(this.state, stateKey) ? "开" : "关") + "]")));
    }

    private void run(String line) {
        String result = PreviewCommands.executeForWeb(line);
        this.feedback = result == null ? "" : result.trim().replace('\n', ' ');
        this.feedbackError = this.feedback.startsWith("!");
        if (this.feedbackError && this.feedback.length() > 1) {
            this.feedback = this.feedback.substring(1);
        }
        refresh();
    }

    private void refresh() {
        JsonObject next = ModelPreview.INSTANCE.stateJson();
        if ((this.tab == 0 && (!arr(this.state, "queue").equals(arr(next, "queue"))
                || !str(this.state, "lastDir", "").equals(str(next, "lastDir", ""))))
                || (this.tab == 1 && !arr(this.state, "clips").equals(arr(next, "clips")))) {
            this.scroll = 0;
            rebuildWidgets();
            return;
        }
        this.state = next;
        for (Runnable updater : this.stateUpdaters) {
            updater.run();
        }
    }

    @Override
    public void tick() {
        if (++this.refreshTicks % 10 == 0) {
            refresh();
        }
    }

    @Override
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        if ((keyCode == ENTER || keyCode == KP_ENTER) && this.commandBox != null) {
            String line = this.commandBox.getValue().trim();
            if (!line.isEmpty()) {
                this.commandBox.setValue("");
                run(line);
                return true;
            }
        }
        if (PreviewScreenBinding.OPEN_KEY.matches(keyCode, scanCode)
                && !(getFocused() instanceof EditBox)) {
            onClose();
            return true;
        }
        return super.keyPressed(keyCode, scanCode, modifiers);
    }

    @Override
    public void render(GuiGraphics gui, int mouseX, int mouseY, float partialTick) {
        int pw = panelWidth();
        int x = 10;
        int w = pw - 20;

        gui.fill(0, 0, pw, this.height, BG);
        gui.fill(pw - 2, 0, pw, this.height, EDGE);
        gui.drawString(this.font, "ObjMeshLib Preview  [O/ESC]", x, 8, TEXT);

        String file = str(this.state, "currentFile", "");
        int cut = Math.max(file.lastIndexOf('\\'), file.lastIndexOf('/'));
        String shortFile = file.isEmpty() ? "-" : file.substring(cut + 1);
        JsonObject geom = obj(this.state, "geometry");
        String summary = "模型 " + clip(shortFile, 150) + " | "
                + intOf(geom, "triangles", 0) + " 面  ·  错误 "
                + intOf(this.state, "renderFailures", 0);
        gui.drawString(this.font, clip(summary, w), x, 24, MUTED);

        String currentClip = str(this.state, "currentClip", "");
        String anim = (currentClip.isEmpty() ? "静态" : "动画 " + currentClip + " @ "
                + numText(this.state, "animNow") + "s") + "  ·  候选 "
                + (intOf(this.state, "queueIndex", -1) + 1) + "/" + arr(this.state, "queue").size();
        gui.drawString(this.font, clip(anim, w), x, 38, MUTED);

        gui.fill(x, 52, x + w, 53, DIVIDER);
        for (Renderable r : this.renderables) {
            r.render(gui, mouseX, mouseY, partialTick);
        }

        int bottom = this.height - 82;
        gui.fill(x, bottom + 2, x + w, bottom + 3, DIVIDER);
        gui.drawString(this.font, clip(this.feedback, w), x, bottom + 30,
                this.feedbackError ? ERR : OK);
        gui.drawString(this.font, clip("O / Esc 关闭  ·  滚轮翻页  ·  与网页同步", w), x, this.height - 16, MUTED);
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    private String clip(String s, int maxWidth) {
        if (s == null) {
            return "";
        }
        if (this.font.width(s) <= maxWidth) {
            return s;
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            String next = sb.toString() + s.charAt(i) + "...";
            if (this.font.width(next) > maxWidth) {
                break;
            }
            sb.append(s.charAt(i));
        }
        return sb + "...";
    }

    private static String str(JsonObject o, String key, String def) {
        JsonElement e = o.get(key);
        return e == null || e.isJsonNull() ? def : e.getAsString();
    }

    private static int intOf(JsonObject o, String key, int def) {
        JsonElement e = o.get(key);
        return e == null || e.isJsonNull() ? def : e.getAsInt();
    }

    private static boolean bool(JsonObject o, String key) {
        JsonElement e = o.get(key);
        return e != null && !e.isJsonNull() && e.getAsBoolean();
    }

    private static JsonArray arr(JsonObject o, String key) {
        JsonElement e = o.get(key);
        return e != null && e.isJsonArray() ? e.getAsJsonArray() : new JsonArray();
    }

    private static JsonObject obj(JsonObject o, String key) {
        JsonElement e = o.get(key);
        return e != null && e.isJsonObject() ? e.getAsJsonObject() : new JsonObject();
    }

    private static String numText(JsonObject o, String key) {
        JsonElement e = o.get(key);
        return e == null || e.isJsonNull() ? "-" : String.format(java.util.Locale.ROOT, "%.2f", e.getAsFloat());
    }
}
