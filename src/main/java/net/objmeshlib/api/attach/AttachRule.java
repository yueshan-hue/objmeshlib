package net.objmeshlib.api.attach;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.tags.TagKey;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.item.ArmorItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.ItemDisplayContext;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.api.distmarker.OnlyIn;
import net.objmeshlib.api.mesh.ObjMaterialGroup;
import net.objmeshlib.api.render.ObjItemPose;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 一条挂点规则：「哪些物品 → 用哪个模型 → 挂在哪 / 怎么着色」。
 *
 * <p>它是整个「零 Java 代码接入」方案的数据载体。库在启动时读
 * {@code config/objmeshlib_attachments.json}，把命中 {@link #items()} / {@link #tags()}
 * 的物品批量绑到同一份 {@link net.neoforged.neoforge.client.extensions.common.IClientItemExtensions}
 * 上，之后按 {@link #kind()} 分两条通路生效：
 *
 * <dl>
 *     <dt>{@link Kind#ARMOR}</dt>
 *     <dd>走 {@code getGenericArmorModel}：把 {@link #anchors()} 里每个模型分组挂到对应的
 *     原版骨骼上，因此护甲会跟着转身、摆臂、低头；{@link #layerTint(int)} 决定每一层护甲
 *     材质的着色（返回 0 即整层不画）。</dd>
 *     <dt>{@link Kind#HELD}</dt>
 *     <dd>走 {@code getCustomRenderer}：{@link #poseFor(ItemDisplayContext)} 按手持 / GUI /
 *     掉落 / 展示框等场景给出 {@link ObjItemPose}，原版已经摆好的手部枢轴只作为基准。</dd>
 * </dl>
 *
 * <p>本类可变：游戏内编辑器直接改 {@link #anchors()} 与 {@link #poses()}，渲染每帧读取，
 * 改动即时生效，并由 {@link ObjAttachmentStore} 节流写回文件。
 */
@OnlyIn(Dist.CLIENT)
public final class AttachRule {
    /** 规则生效的通路。 */
    public enum Kind {
        /** 穿在身上的护甲（跟着骨骼走 + 逐层着色）。 */
        ARMOR("armor"),
        /** 拿在手里 / 摆在 GUI 与地上的物品（按显示场景给姿态）。 */
        HELD("held");

        private final String key;

        Kind(String key) {
            this.key = key;
        }

        public String key() {
            return this.key;
        }

        @Nullable
        public static Kind parse(@Nullable String raw) {
            if (raw == null) {
                return null;
            }
            String s = raw.trim().toLowerCase(Locale.ROOT);
            for (Kind k : values()) {
                if (k.key.equals(s) || k.name().toLowerCase(Locale.ROOT).equals(s)) {
                    return k;
                }
            }
            // 常见别名：weapon/item 归手持，helmet/chestplate 归护甲
            return switch (s) {
                case "weapon", "item", "hand", "held_item" -> HELD;
                case "helmet", "chestplate", "leggings", "boots", "body" -> ARMOR;
                default -> null;
            };
        }
    }

    private final String id;
    private Kind kind;
    private boolean enabled = true;
    private ResourceLocation model;
    @Nullable
    private ResourceLocation animation;
    @Nullable
    private String clip;
    private final List<ResourceLocation> items = new ArrayList<>();
    private final List<TagKey<Item>> tags = new ArrayList<>();
    @Nullable
    private EquipmentSlot slot;
    /** 下标 = 原版护甲层序号；{@link AttachColor#UNSET} 表示这层不覆盖。 */
    private final List<Integer> layerTint = new ArrayList<>();
    /** true = 可染色的护甲层要再乘上物品的皮革染色值。 */
    private boolean followDye = true;
    /**
     * 整条规则级别的着色（护甲通路会和层染色、挂点着色逐层相乘）。
     * 手持通路没有「层」的概念，靠它给整件物品上色。
     */
    private int tintARGB = 0xFF_FF_FF_FF;
    @Nullable
    private Boolean doubleSided;
    private boolean useMaterialColor = true;
    private final Map<String, AttachAnchor> anchors = new LinkedHashMap<>();
    private final Map<ItemDisplayContext, ObjItemPose> poses = new EnumMap<>(ItemDisplayContext.class);
    /** 非空表示这份规则整体由编辑器临时接管，不再受 {@link #layerTint} 影响；仅日志用。 */
    private String note = "";

    public AttachRule(String id, Kind kind, ResourceLocation model) {
        this.id = id;
        this.kind = kind;
        this.model = model;
    }

    // ------------------------------------------------------------------
    // 基本字段
    // ------------------------------------------------------------------

    public String id() {
        return this.id;
    }

    public Kind kind() {
        return this.kind;
    }

    public AttachRule setKind(Kind kind) {
        this.kind = kind;
        return this;
    }

    public boolean enabled() {
        return this.enabled;
    }

    public AttachRule setEnabled(boolean enabled) {
        this.enabled = enabled;
        return this;
    }

    /** 要画的网格资源（{@code .obj} / {@code .bbmodel} / {@code .geo.json}）。 */
    public ResourceLocation model() {
        return this.model;
    }

    public AttachRule setModel(ResourceLocation model) {
        this.model = model;
        return this;
    }

    /** 外部动画 JSON；{@code null} 时用网格自带的内嵌动画。 */
    @Nullable
    public ResourceLocation animation() {
        return this.animation;
    }

    public AttachRule setAnimation(@Nullable ResourceLocation animation) {
        this.animation = animation;
        return this;
    }

    /** 要播的剪辑名；{@code null} 表示静态绑定姿态。 */
    @Nullable
    public String clip() {
        return this.clip;
    }

    public AttachRule setClip(@Nullable String clip) {
        this.clip = clip;
        return this;
    }

    public String note() {
        return this.note;
    }

    public AttachRule setNote(String note) {
        this.note = note == null ? "" : note;
        return this;
    }

    /** 显式点名的物品 id（只读视图）。 */
    public List<ResourceLocation> items() {
        return List.copyOf(this.items);
    }

    public AttachRule addItem(ResourceLocation item) {
        if (item != null && !this.items.contains(item)) {
            this.items.add(item);
        }
        return this;
    }

    public AttachRule removeItem(ResourceLocation item) {
        this.items.remove(item);
        return this;
    }

    public AttachRule clearItems() {
        this.items.clear();
        return this;
    }

    /** 按标签命中（启动时无法枚举标签成员，靠「接管未认领物品」兜底，见 {@link ObjAttachmentStore#isClaimUnclaimedItems()}）。 */
    public List<TagKey<Item>> tags() {
        return List.copyOf(this.tags);
    }

    public AttachRule addTag(TagKey<Item> tag) {
        if (tag != null && !this.tags.contains(tag)) {
            this.tags.add(tag);
        }
        return this;
    }

    public AttachRule removeTag(TagKey<Item> tag) {
        this.tags.remove(tag);
        return this;
    }

    public AttachRule clearTags() {
        this.tags.clear();
        return this;
    }

    public boolean hasTags() {
        return !this.tags.isEmpty();
    }

    /** 强制装备槽；{@code null} = 从 {@link ArmorItem} 自身推断。 */
    @Nullable
    public EquipmentSlot slot() {
        return this.slot;
    }

    public AttachRule setSlot(@Nullable EquipmentSlot slot) {
        this.slot = slot;
        return this;
    }

    public boolean useMaterialColor() {
        return this.useMaterialColor;
    }

    public AttachRule setUseMaterialColor(boolean v) {
        this.useMaterialColor = v;
        return this;
    }

    /** {@code null} 沿用材质设置。 */
    @Nullable
    public Boolean doubleSided() {
        return this.doubleSided;
    }

    public AttachRule setDoubleSided(@Nullable Boolean v) {
        this.doubleSided = v;
        return this;
    }

    /** 第 {@code index} 层护甲材质的着色；越界返回 {@link AttachColor#UNSET}。 */
    public int layerTint(int index) {
        return index >= 0 && index < this.layerTint.size() ? this.layerTint.get(index) : AttachColor.UNSET;
    }

    /** 配置的层数（编辑器据此决定画几行）。 */
    public int layerTintCount() {
        return this.layerTint.size();
    }

    public AttachRule setLayerTint(int index, int argb) {
        while (this.layerTint.size() <= index) {
            this.layerTint.add(AttachColor.UNSET);
        }
        this.layerTint.set(index, argb);
        return this;
    }

    /** 整层不画（原版 {@code HumanoidArmorLayer} 见到 tint=0 会跳过该层）。 */
    public AttachRule skipLayer(int index) {
        return setLayerTint(index, 0);
    }

    public boolean followDye() {
        return this.followDye;
    }

    /** 规则级着色，默认纯白（不上色）。 */
    public int tintARGB() {
        return this.tintARGB;
    }

    public AttachRule setTint(int argb) {
        this.tintARGB = argb == AttachColor.UNSET ? 0xFF_FF_FF_FF : argb;
        return this;
    }

    public AttachRule setFollowDye(boolean v) {
        this.followDye = v;
        return this;
    }

    // ------------------------------------------------------------------
    // 挂点与姿态
    // ------------------------------------------------------------------

    /** 分组名 → 挂点（只读快照；要改请走 {@link #anchor(String, boolean)}）。 */
    public Map<String, AttachAnchor> anchors() {
        return Map.copyOf(this.anchors);
    }

    /**
     * 取分组挂点；{@code create=true} 时顺带建出来（编辑器新增挂点用）。
     * 已存在则原样返回，保证编辑器改的就是渲染读的那一份。
     */
    public AttachAnchor anchor(String group, boolean create) {
        String key = group == null || group.isEmpty() ? AttachAnchor.FALLBACK_KEY : group;
        AttachAnchor anchor = this.anchors.get(key);
        if (anchor == null && create) {
            anchor = new AttachAnchor(key);
            this.anchors.put(key, anchor);
        }
        return anchor;
    }

    /**
     * 渲染侧查找顺序（只有分组名可用时的简化版）：精确分组名 → {@link AttachAnchor#FALLBACK_KEY} → {@code null}。
     *
     * <p>护甲通路请优先用 {@link #anchorFor(ObjMaterialGroup)}，它还会先试骨骼名。
     */
    @Nullable
    public AttachAnchor anchorFor(String group) {
        AttachAnchor exact = group == null ? null : this.anchors.get(group);
        return exact != null ? exact : this.anchors.get(AttachAnchor.FALLBACK_KEY);
    }

    /**
     * 按整个材质分组查挂点，<b>骨骼名优先</b>。
     *
     * <p>为什么要先看骨骼：{@code .bbmodel} 解析出的 {@link ObjMaterialGroup#name()} 是
     * <b>元素（cube）名</b>，一个 Blockbench 分组往往会散成几十上百个（还带 {@code #n} 后缀），
     * 而用户在编辑器大纲里看到、也真正想挂的是<b>分组名</b>（= 骨骼名）。以骨骼为键，一条
     * {@code "02_刀根装甲": {"part": "body"}} 就能把它下面所有 cube 一起带走；cube 名仍然保留为
     * 次级键，方便只挪某一两面而不影响同组其它面。
     *
     * <p>查找顺序：骨骼名 → 分组名 → {@link AttachAnchor#FALLBACK_KEY}（{@code "*"}）→ {@code null}。
     */
    @Nullable
    public AttachAnchor anchorFor(ObjMaterialGroup group) {
        if (group == null) {
            return this.anchors.get(AttachAnchor.FALLBACK_KEY);
        }
        AttachAnchor anchor = group.boneName() == null ? null : this.anchors.get(group.boneName());
        if (anchor == null) {
            anchor = this.anchors.get(group.name());
        }
        return anchor != null ? anchor : this.anchors.get(AttachAnchor.FALLBACK_KEY);
    }

    public AttachRule putAnchor(AttachAnchor anchor) {
        if (anchor != null) {
            this.anchors.put(anchor.group(), anchor);
        }
        return this;
    }

    public boolean removeAnchor(String group) {
        return this.anchors.remove(group) != null;
    }

    /** 是否配了至少一条挂点（渲染热路径用，避开 {@link #anchors()} 的快照分配）。 */
    public boolean hasAnchors() {
        return !this.anchors.isEmpty();
    }

    /** 场景 → 姿态（只读快照）。 */
    public Map<ItemDisplayContext, ObjItemPose> poses() {
        return new EnumMap<>(this.poses);
    }

    public ObjItemPose poseFor(ItemDisplayContext context, boolean create) {
        ObjItemPose pose = this.poses.get(context);
        if (pose == null && create) {
            pose = basePose(context);
            this.poses.put(context, pose);
        }
        return pose;
    }

    /**
     * 渲染侧的场景解析，带回退链，避免「只调了右手、左手是空的」：
     * 精确场景 → 同侧其它手 → {@link ItemDisplayContext#NONE}（作为通用底） → 恒等。
     */
    @Nullable
    public ObjItemPose poseFor(ItemDisplayContext context) {
        ObjItemPose exact = this.poses.get(context);
        if (exact != null) {
            return exact;
        }
        ItemDisplayContext mirrored = mirrorContext(context);
        if (mirrored != null) {
            ObjItemPose source = this.poses.get(mirrored);
            if (source != null) {
                return mirrored(source);
            }
        }
        return this.poses.get(ItemDisplayContext.NONE);
    }

    /** 新增场景姿态时的初值：优先继承已配置的通用底（NONE），否则全默认。 */
    private ObjItemPose basePose(ItemDisplayContext context) {
        ObjItemPose general = this.poses.get(ItemDisplayContext.NONE);
        return general == null ? ObjItemPose.IDENTITY : general;
    }

    /** 左右手互为镜像；非手部场景返回 {@code null}。 */
    @Nullable
    public static ItemDisplayContext mirrorContext(ItemDisplayContext ctx) {
        return switch (ctx) {
            case THIRD_PERSON_RIGHT_HAND -> ItemDisplayContext.THIRD_PERSON_LEFT_HAND;
            case THIRD_PERSON_LEFT_HAND -> ItemDisplayContext.THIRD_PERSON_RIGHT_HAND;
            case FIRST_PERSON_RIGHT_HAND -> ItemDisplayContext.FIRST_PERSON_LEFT_HAND;
            case FIRST_PERSON_LEFT_HAND -> ItemDisplayContext.THIRD_PERSON_RIGHT_HAND;
            default -> null;
        };
    }

    /**
     * 把一份右手姿态翻成左手：原版对手部场景做的是 {@code scale(-1,1,1)} 级别的镜像，
     * 因此 X 位移与绕 Y/Z 的转角都要取反，锚点的 X 也要按包围盒翻转。
     */
    public static ObjItemPose mirrored(ObjItemPose src) {
        return src.toBuilder()
                .offset(-src.offsetX(), src.offsetY(), src.offsetZ())
                .rotation(src.rotX(), -src.rotY(), -src.rotZ())
                .anchor(1.0F - src.anchorX(), src.anchorY(), src.anchorZ())
                .build();
    }

    public AttachRule putPose(ItemDisplayContext context, ObjItemPose pose) {
        if (context != null && pose != null) {
            this.poses.put(context, pose);
        }
        return this;
    }

    public boolean removePose(ItemDisplayContext context) {
        return this.poses.remove(context) != null;
    }

    /** 是否配了物品显示姿态（护甲规则靠它判断要不要顺手接管手持 / 图标渲染）。 */
    public boolean hasPoses() {
        return !this.poses.isEmpty();
    }

    // ------------------------------------------------------------------
    // 命中判定
    // ------------------------------------------------------------------

    /** 这个物品栈是否归本规则管。 */
    public boolean matches(ItemStack stack) {
        if (!this.enabled || stack.isEmpty()) {
            return false;
        }
        ResourceLocation key = BuiltInRegistries.ITEM.getKey(stack.getItem());
        if (this.items.contains(key)) {
            return true;
        }
        for (TagKey<Item> tag : this.tags) {
            if (stack.is(tag)) {
                return true;
            }
        }
        return false;
    }

    /** 命中规则后应当渲染到哪个装备槽：规则写死优先，其次问 {@link ArmorItem}。 */
    @Nullable
    public EquipmentSlot resolveSlot(ItemStack stack) {
        if (this.slot != null) {
            return this.slot;
        }
        if (stack.getItem() instanceof ArmorItem armor) {
            return armor.getEquipmentSlot();
        }
        return null;
    }

    /** 把「所有挂点都还没指定骨骼」的规则补齐成槽位默认值，保证只填模型也能穿对位置。 */
    public AttachRule bindDefaultParts(@Nullable EquipmentSlot slot) {
        AttachPart fallback = AttachPart.defaultForSlot(slot);
        if (this.anchors.isEmpty()) {
            this.anchors.put(AttachAnchor.FALLBACK_KEY, new AttachAnchor(AttachAnchor.FALLBACK_KEY, fallback));
        } else {
            this.anchors.values().removeIf(a -> a == null);
            for (AttachAnchor anchor : this.anchors.values()) {
                if (anchor.part() == null) {
                    anchor.setPart(fallback);
                }
            }
        }
        return this;
    }

    // ------------------------------------------------------------------
    // JSON
    // ------------------------------------------------------------------

    public JsonObject toJson() {
        JsonObject o = new JsonObject();
        o.addProperty("id", this.id);
        o.addProperty("kind", this.kind.key());
        o.addProperty("enabled", this.enabled);
        o.addProperty("model", String.valueOf(this.model));
        if (this.animation != null) {
            o.addProperty("animation", this.animation.toString());
        }
        if (this.clip != null && !this.clip.isEmpty()) {
            o.addProperty("clip", this.clip);
        }
        if (this.note != null && !this.note.isEmpty()) {
            o.addProperty("note", this.note);
        }
        if (!this.items.isEmpty()) {
            JsonArray a = new JsonArray();
            this.items.forEach(id -> a.add(id.toString()));
            o.add("items", a);
        }
        if (!this.tags.isEmpty()) {
            JsonArray a = new JsonArray();
            this.tags.forEach(tag -> a.add(tag.location().toString()));
            o.add("tags", a);
        }
        if (this.slot != null) {
            o.addProperty("slot", this.slot.getName());
        }
        if (!this.layerTint.isEmpty()) {
            JsonArray a = new JsonArray();
            this.layerTint.forEach(v -> a.add(AttachColor.toText(v)));
            o.add("layerTint", a);
            o.addProperty("followDye", this.followDye);
        }
        if (this.doubleSided != null) {
            o.addProperty("doubleSided", this.doubleSided);
        }
        if (this.tintARGB != 0xFF_FF_FF_FF) {
            o.addProperty("tint", AttachColor.toText(this.tintARGB));
        }
        if (!this.useMaterialColor) {
            o.addProperty("useMaterialColor", false);
        }
        if (!this.anchors.isEmpty()) {
            JsonObject a = new JsonObject();
            this.anchors.forEach((k, v) -> a.add(k, v.toJson()));
            o.add("anchors", a);
        }
        if (!this.poses.isEmpty()) {
            JsonObject p = new JsonObject();
            this.poses.forEach((ctx, pose) -> p.add(ctx.getSerializedName(), pose.toJson()));
            o.add("poses", p);
        }
        return o;
    }

    /** 从 JSON 读回；字段缺失取默认，未知场景名 / 骨骼名只跳过该项而不报错。 */
    public static AttachRule fromJson(JsonObject o) {
        String id = str(o, "id", "rule");
        Kind kind = Kind.parse(str(o, "kind", Kind.HELD.key()));
        AttachRule rule = new AttachRule(id, kind == null ? Kind.HELD : kind, idOrNull(o, "model"));
        rule.setEnabled(bool(o, "enabled", true));
        rule.setAnimation(idOrNull(o, "animation"));
        rule.setClip(o.has("clip") ? o.get("clip").getAsString() : null);
        rule.setNote(str(o, "note", ""));
        if (o.has("items") && o.get("items").isJsonArray()) {
            for (JsonElement e : o.getAsJsonArray("items")) {
                ResourceLocation rl = toId(e);
                if (rl != null) {
                    rule.addItem(rl);
                }
            }
        }
        if (o.has("tags") && o.get("tags").isJsonArray()) {
            for (JsonElement e : o.getAsJsonArray("tags")) {
                ResourceLocation rl = toId(e);
                if (rl != null) {
                    rule.addTag(TagKey.create(Registries.ITEM, rl));
                }
            }
        }
        EquipmentSlot parsedSlot = parseSlot(str(o, "slot", null));
        if (parsedSlot != null) {
            rule.setSlot(parsedSlot);
        }
        if (o.has("layerTint") && o.get("layerTint").isJsonArray()) {
            int i = 0;
            for (JsonElement e : o.getAsJsonArray("layerTint")) {
                rule.setLayerTint(i++, AttachColor.parse(e.isJsonNull() ? null : e.getAsString(), AttachColor.UNSET));
            }
            rule.setFollowDye(bool(o, "followDye", true));
        }
        if (o.has("doubleSided") && !o.get("doubleSided").isJsonNull()) {
            rule.setDoubleSided(o.get("doubleSided").getAsBoolean());
        }
        if (o.has("tint") && !o.get("tint").isJsonNull()) {
            rule.setTint(AttachColor.parse(o.get("tint").getAsString(), AttachColor.UNSET));
        }
        rule.setUseMaterialColor(bool(o, "useMaterialColor", true));
        if (o.has("anchors") && o.get("anchors").isJsonObject()) {
            for (Map.Entry<String, JsonElement> entry : o.getAsJsonObject("anchors").entrySet()) {
                if (entry.getValue().isJsonObject()) {
                    rule.putAnchor(new AttachAnchor(entry.getKey()).fromJson(entry.getValue().getAsJsonObject()));
                }
            }
        }
        if (o.has("poses") && o.get("poses").isJsonObject()) {
            for (Map.Entry<String, JsonElement> entry : o.getAsJsonObject("poses").entrySet()) {
                ItemDisplayContext ctx = parseContext(entry.getKey());
                if (ctx != null && entry.getValue().isJsonObject()) {
                    rule.putPose(ctx, ObjItemPose.fromJson(entry.getValue().getAsJsonObject()));
                }
            }
        }
        return rule;
    }

    /** {@code thirdperson_righthand} / {@code THIRD_PERSON_RIGHT_HAND} / {@code hand} 都能认。 */
    @Nullable
    public static ItemDisplayContext parseContext(@Nullable String raw) {
        if (raw == null) {
            return null;
        }
        String s = raw.trim().toLowerCase(Locale.ROOT);
        for (ItemDisplayContext ctx : ItemDisplayContext.values()) {
            if (ctx.getSerializedName().equals(s) || ctx.name().toLowerCase(Locale.ROOT).equals(s)) {
                return ctx;
            }
        }
        return switch (s) {
            case "hand", "thirdperson", "third" -> ItemDisplayContext.THIRD_PERSON_RIGHT_HAND;
            case "fp", "first", "firstperson" -> ItemDisplayContext.FIRST_PERSON_RIGHT_HAND;
            case "inv", "inventory" -> ItemDisplayContext.GUI;
            case "drop", "item" -> ItemDisplayContext.GROUND;
            case "frame", "display" -> ItemDisplayContext.FIXED;
            case "worn", "wearer" -> ItemDisplayContext.HEAD;
            default -> null;
        };
    }

    /** {@code head / chest / legs / feet / mainhand / offhand}，以及 torso / pants / shoes 等常见写法。 */
    @Nullable
    public static EquipmentSlot parseSlot(@Nullable String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String s = raw.trim().toLowerCase(Locale.ROOT);
        for (EquipmentSlot slot : EquipmentSlot.values()) {
            if (slot.getName().equals(s) || slot.name().toLowerCase(Locale.ROOT).equals(s)) {
                return slot;
            }
        }
        // 不用 EquipmentSlot.byName：它找不到时会抛异常，而这里只是可选字段
        return switch (s) {
            case "torso", "tunic" -> EquipmentSlot.CHEST;
            case "pants", "legging" -> EquipmentSlot.LEGS;
            case "shoes" -> EquipmentSlot.FEET;
            case "helm", "helmet" -> EquipmentSlot.HEAD;
            case "hand", "main" -> EquipmentSlot.MAINHAND;
            case "off" -> EquipmentSlot.OFFHAND;
            default -> null;
        };
    }

    @Override
    public String toString() {
        return this.id + "[" + this.kind.key() + "]" + (this.enabled ? "" : " (off)");
    }

    // —— 读字段的小工具 ——

    @Nullable
    private static ResourceLocation idOrNull(JsonObject o, String key) {
        return o.has(key) && !o.get(key).isJsonNull() ? toId(o.get(key)) : null;
    }

    @Nullable
    private static ResourceLocation toId(JsonElement e) {
        if (e == null || e.isJsonNull()) {
            return null;
        }
        try {
            return ResourceLocation.parse(e.getAsString().trim());
        } catch (RuntimeException ex) {
            return null;
        }
    }

    private static String str(JsonObject o, String key, String fallback) {
        return o.has(key) && !o.get(key).isJsonNull() ? o.get(key).getAsString() : fallback;
    }

    private static boolean bool(JsonObject o, String key, boolean fallback) {
        return o.has(key) && !o.get(key).isJsonNull() ? o.get(key).getAsBoolean() : fallback;
    }
}
