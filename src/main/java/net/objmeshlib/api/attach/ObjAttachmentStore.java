package net.objmeshlib.api.attach;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.api.distmarker.OnlyIn;
import net.objmeshlib.api.render.ObjItemPose;
import org.jetbrains.annotations.Nullable;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * 挂点规则的注册表 + 磁盘持久化（对应文件 {@code config/objmeshlib_attachments.json}）。
 *
 * <h2>为什么放在 config 而不是资源包</h2>
 * 这套东西的第一用户是「正在调模型的人」，不是「正在玩整合包的人」。放资源包要打包、
 * 要重载才生效，而放 config 可以直接用编辑器改完 {@code /objattach reload} 立刻看效果；
 * 真要发布时再把文件复制进 {@code data/<你的modid>/} 随 mod 分发即可。
 *
 * <h2>命中顺序</h2>
 * 规则按文件里的书写顺序匹配，<b>先命中的生效</b>。所以把更具体的（点名物品）写在前面，
 * 更泛的（按标签）写在后面。
 *
 * <h2>缓存失效</h2>
 * 物品 → 规则的映射带标签判定，而标签要等数据加载完才可用，因此这份缓存只在
 * {@link #reload()}（资源重载 / 命令重载 / 编辑器保存）时丢弃，不在渲染路径里重算。
 */
@OnlyIn(Dist.CLIENT)
public final class ObjAttachmentStore {
    /** 当前参考文件格式版本，写进文件头，方便将来做迁移。 */
    public static final int FORMAT_VERSION = 1;

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();
    private static final String FILE_NAME = "objmeshlib_attachments.json";

    private final Path configFile;
    private final List<AttachRule> rules = new CopyOnWriteArrayList<>();
    private final Map<Item, AttachRule> hitCache = new ConcurrentHashMap<>();
    /** true = 有规则用了标签，而启动时枚举不了标签成员，于是接管所有还没被占用的物品。 */
    private boolean claimUnclaimedItems = true;
    private volatile boolean dirty;
    private volatile boolean loadAttempted;

    public ObjAttachmentStore(Path configDir) {
        this.configFile = configDir.resolve(FILE_NAME);
    }

    public Path configFile() {
        return this.configFile;
    }

    // ------------------------------------------------------------------
    // 读写
    // ------------------------------------------------------------------

    public List<AttachRule> rules() {
        ensureLoaded();
        return List.copyOf(this.rules);
    }

    /** 按下标取规则（编辑器与命令都用序号定位，省得每次敲 id）。 */
    @Nullable
    public AttachRule ruleAt(int index) {
        ensureLoaded();
        return index >= 0 && index < this.rules.size() ? this.rules.get(index) : null;
    }

    /** 按 id 或「序号」定位，供 {@code /objattach use <id|序号>} 与编辑器切换使用。 */
    @Nullable
    public AttachRule find(String idOrIndex) {
        if (idOrIndex == null || idOrIndex.isBlank()) {
            return null;
        }
        ensureLoaded();
        String key = idOrIndex.trim();
        try {
            int index = Integer.parseInt(key) - 1;   // 界面里从 1 开始数
            if (index >= 0 && index < this.rules.size()) {
                return this.rules.get(index);
            }
        } catch (NumberFormatException ignored) {
            // 不是数字，就按 id / 名字片段找
        }
        AttachRule partial = null;
        for (AttachRule rule : this.rules) {
            if (rule.id().equalsIgnoreCase(key)) {
                return rule;
            }
            if (partial == null && rule.id().toLowerCase(Locale.ROOT).contains(key.toLowerCase(Locale.ROOT))) {
                partial = rule;
            }
        }
        return partial;
    }

    /** 追加一条规则（编辑器「新建」按钮）。已存在同 id 时自动加序号后缀。 */
    public AttachRule addRule(AttachRule rule) {
        ensureLoaded();
        if (findExact(rule.id()) != null) {
            int n = 2;
            while (findExact(rule.id() + n) != null) {
                n++;
            }
            rule = new AttachRule(rule.id() + n, rule.kind(), rule.model());
        }
        this.rules.add(rule);
        invalidate();
        requestSave();
        return rule;
    }

    public boolean removeRule(AttachRule rule) {
        boolean removed = this.rules.remove(rule);
        if (removed) {
            invalidate();
            requestSave();
        }
        return removed;
    }

    @Nullable
    private AttachRule findExact(String id) {
        for (AttachRule rule : this.rules) {
            if (rule.id().equalsIgnoreCase(id)) {
                return rule;
            }
        }
        return null;
    }

    /** 某个物品命中的规则；没命中返回 {@code null}。渲染热路径调用，走缓存。 */
    @Nullable
    public AttachRule ruleFor(Item item) {
        if (item == null) {
            return null;
        }
        ensureLoaded();
        if (this.hitCache.isEmpty() && this.rules.isEmpty()) {
            return null;
        }
        // ConcurrentHashMap 不能存 null，用 containsKey 区分「算过但没有」与「没算过」
        AttachRule cached = this.hitCache.get(item);
        if (cached != null) {
            return cached;
        }
        if (this.hitCache.containsKey(item)) {
            return null;
        }
        AttachRule matched = compute(item);
        this.hitCache.put(item, matched == null ? NULL_MARK : matched);
        return matched == NULL_MARK ? null : matched;
    }

    @Nullable
    public AttachRule ruleFor(ItemStack stack) {
        return stack == null || stack.isEmpty() ? null : ruleFor(stack.getItem());
    }

    @Nullable
    private AttachRule compute(Item item) {
        if (this.rules.isEmpty()) {
            return null;
        }
        ItemStack probe = new ItemStack(item);
        for (AttachRule rule : this.rules) {
            if (rule.matches(probe)) {
                return rule;
            }
        }
        return null;
    }

    /** 缓存里代表「查过，没命中」的哨兵。 */
    private static final AttachRule NULL_MARK = new AttachRule("\u0000", AttachRule.Kind.HELD, null);

    /** 丢弃物品 → 规则缓存（规则改动、标签可能变化、资源重载后都要调）。 */
    public void invalidate() {
        this.hitCache.clear();
    }

    public boolean isClaimUnclaimedItems() {
        ensureLoaded();
        return this.claimUnclaimedItems;
    }

    /**
     * 是否要接管「还没被任何 mod 认领」的物品。
     *
     * <p>只要有任何规则用了 {@code tags} 就必须开：{@code RegisterClientExtensionsEvent}
     * 在模组加载期触发，那时标签还没读进来，无法枚举成员，只能先把位置占住，
     * 真正的判定推迟到渲染时每栈查一次。关掉它则只有 {@code items} 里点名的物品生效。
     */
    public ObjAttachmentStore setClaimUnclaimedItems(boolean v) {
        this.claimUnclaimedItems = v;
        return this;
    }

    /** 有没有任何规则声明了标签（决定是否需要上面的宽接管）。 */
    public boolean anyRuleUsesTags() {
        ensureLoaded();
        for (AttachRule rule : this.rules) {
            if (rule.hasTags()) {
                return true;
            }
        }
        return false;
    }

    /** 规则里点名过的全部物品 id（启动期可直接解析的那部分）。 */
    public List<ResourceLocation> allExplicitItems() {
        ensureLoaded();
        List<ResourceLocation> out = new ArrayList<>();
        for (AttachRule rule : this.rules) {
            for (ResourceLocation id : rule.items()) {
                if (!out.contains(id)) {
                    out.add(id);
                }
            }
        }
        return out;
    }

    /** 把所有规则引用到的网格 / 动画登记给管理器，让它们进预加载队列。 */
    public int declareAll(net.objmeshlib.api.ObjMeshManager manager) {
        ensureLoaded();
        int n = 0;
        for (AttachRule rule : this.rules) {
            ResourceLocation model = rule.model();
            if (model != null) {
                manager.declare(model);
                n++;
            }
            ResourceLocation animation = rule.animation();
            if (animation != null) {
                manager.declareAnimation(animation);
            }
        }
        return n;
    }

    public boolean isDirty() {
        return this.dirty;
    }

    /** 标记「改过了」；真正的写盘交给内部节流（见 {@code AttachmentAutoSave}），避免拖滑杆时每帧 IO。 */
    public void requestSave() {
        this.dirty = true;
    }

    /** 规则对象被就地改过（编辑器直接改 {@link AttachAnchor#transform()}）后调用。 */
    public void touch() {
        invalidate();
        requestSave();
    }

    public synchronized void save() {
        ensureLoaded();
        try {
            Path parent = this.configFile.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            Path tmp = this.configFile.resolveSibling(this.configFile.getFileName() + ".tmp");
            try (BufferedWriter w = Files.newBufferedWriter(tmp, StandardCharsets.UTF_8)) {
                GSON.toJson(toJson(), w);
            }
            Files.move(tmp, this.configFile, StandardCopyOption.REPLACE_EXISTING);
            this.dirty = false;
        } catch (Exception e) {
            // 写盘失败不该影响游戏，只提示；下一次 tick 还会再试
            net.objmeshlib.internal.util.ObjLog.warn("写入挂点配置失败: {}", this.configFile, e);
        }
    }

    /**
     * 从磁盘重读。文件不存在时生成一份带说明的模板，让「外部编辑器」这条路从第一步就成立。
     *
     * @return 本次读到的规则数
     */
    public synchronized int reload() {
        this.loadAttempted = true;
        this.hitCache.clear();
        if (!Files.isRegularFile(this.configFile)) {
            int made = writeTemplate();
            this.dirty = false;
            return made;
        }
        try (BufferedReader r = Files.newBufferedReader(this.configFile, StandardCharsets.UTF_8)) {
            JsonElement root = JsonParser.parseReader(r);
            if (!root.isJsonObject()) {
                net.objmeshlib.internal.util.ObjLog.warn("挂点配置根节点不是对象，忽略: {}", this.configFile);
                return this.rules.size();
            }
            applyJson(root.getAsJsonObject());
        } catch (Exception e) {
            net.objmeshlib.internal.util.ObjLog.warn("读取挂点配置失败: {}", this.configFile, e);
        }
        return this.rules.size();
    }

    private void applyJson(JsonObject root) {
        this.rules.clear();
        this.hitCache.clear();
        if (root.has("claimUnclaimedItems") && !root.get("claimUnclaimedItems").isJsonNull()) {
            this.claimUnclaimedItems = root.get("claimUnclaimedItems").getAsBoolean();
        }
        if (root.has("rules") && root.get("rules").isJsonArray()) {
            for (JsonElement e : root.getAsJsonArray("rules")) {
                if (!e.isJsonObject()) {
                    continue;
                }
                try {
                    this.rules.add(AttachRule.fromJson(e.getAsJsonObject()));
                } catch (RuntimeException ex) {
                    net.objmeshlib.internal.util.ObjLog.warn("跳过一条读不懂的挂点规则: {}", ex.toString());
                }
            }
        }
    }

    private JsonObject toJson() {
        JsonObject root = new JsonObject();
        root.addProperty("version", FORMAT_VERSION);
        root.addProperty("_说明", "武器/护甲挂点表。kind=armor 走身体骨骼，kind=held 手持与 GUI。"
                + "改完存盘后 /objattach reload 立即生效；游戏内按右键挂点编辑器可直接拖滑杆。");
        root.addProperty("claimUnclaimedItems", this.claimUnclaimedItems);
        JsonArray list = new JsonArray();
        for (AttachRule rule : this.rules) {
            list.add(rule.toJson());
        }
        root.add("rules", list);
        return root;
    }

    /**
     * 生成一份「字段齐全但默认不生效」的模板（id 以 _ 开头且 {@code enabled:false}，
     * 不会真的接管任何物品），照着抄就能用。
     *
     * @return 写出的规则数（恒为模板条数）
     */
    public int writeTemplate() {
        this.rules.clear();
        this.rules.add(templateArmor());
        this.rules.add(templateHeld());
        this.dirty = true;
        save();
        return this.rules.size();
    }

    private static AttachRule templateArmor() {
        AttachRule rule = new AttachRule("_示例_护甲", AttachRule.Kind.ARMOR,
                ResourceLocation.parse("yourmod:models/armor/helmet.bbmodel"));
        rule.setEnabled(false);
        rule.addItem(ResourceLocation.parse("minecraft:iron_helmet"));
        rule.setSlot(net.minecraft.world.entity.EquipmentSlot.HEAD);
        rule.setNote("把 model 换成你自己的 .bbmodel/.obj；anchors 的键 = 模型分组名，part = 跟随的原版骨骼");
        rule.setLayerTint(0, AttachColor.UNSET);
        rule.setLayerTint(1, 0);   // 第二层不画，避免与我们的网格重影
        AttachAnchor head = new AttachAnchor("head", AttachPart.HEAD);
        head.transform().setOffset(0.0F, 0.0F, 0.0F).setScale(1.0F, 1.0F, 1.0F);
        rule.putAnchor(head);
        rule.putAnchor(new AttachAnchor(AttachAnchor.FALLBACK_KEY, AttachPart.HEAD));
        return rule;
    }

    private static AttachRule templateHeld() {
        AttachRule rule = new AttachRule("_示例_手持", AttachRule.Kind.HELD,
                ResourceLocation.parse("yourmod:models/weapon/sword.bbmodel"));
        rule.setEnabled(false);
        rule.addItem(ResourceLocation.parse("yourmod:sword"));
        rule.setNote("物品模型 JSON 需要 \"parent\": \"builtin/entity\"，否则原版不会调自定义渲染器");
        // NONE 当通用底：只调这一个场景，其它场景会回退到它（见 AttachRule#poseFor）
        rule.putPose(ItemDisplayContext.NONE, ObjItemPose.builder().fitSize(0.625F).build());
        rule.putPose(ItemDisplayContext.THIRD_PERSON_RIGHT_HAND,
                ObjItemPose.builder().fitSize(0.625F).anchor(0.5F, 0.05F, 0.5F).offset(0.0F, 0.12F, -0.18F)
                        .build());
        rule.putPose(ItemDisplayContext.GUI, ObjItemPose.builder().fitSize(0.625F).anchorCenter().build());
        return rule;
    }

    private void ensureLoaded() {
        if (!this.loadAttempted) {
            this.loadAttempted = true;
            reload();
        }
    }

    /** 给命令与日志用的一屏摘要。 */
    public String describe() {
        ensureLoaded();
        StringBuilder sb = new StringBuilder();
        sb.append("挂点表 ").append(this.rules.size()).append(" 条  ← ")
                .append(this.configFile.getFileName()).append('\n');
        int i = 1;
        for (AttachRule rule : this.rules) {
            sb.append("  ").append(i++).append(". ").append(rule.id())
                    .append("  [").append(rule.kind().key()).append(']')
                    .append(rule.enabled() ? "" : "  (停用)")
                    .append("  模型=").append(rule.model())
                    .append("  物品=").append(rule.items().size())
                    .append(" 标签=").append(rule.tags().size())
                    .append(" 挂点=").append(rule.anchors().size())
                    .append(" 姿态=").append(rule.poses().size())
                    .append('\n');
        }
        if (anyRuleUsesTags() && this.claimUnclaimedItems) {
            sb.append("  标签规则已启用：启动时接管了所有尚未被占用的物品槽位扩展。");
        }
        return sb.toString();
    }
}
