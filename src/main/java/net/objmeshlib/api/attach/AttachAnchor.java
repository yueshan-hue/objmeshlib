package net.objmeshlib.api.attach;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.api.distmarker.OnlyIn;
import net.objmeshlib.api.debug.DebugTransform;
import org.jetbrains.annotations.Nullable;

/**
 * 一个挂点：「模型里的这一块几何，挂到原版哪根骨骼上、再额外挪多少」。
 *
 * <p>它由三部分组成：
 * <ul>
 *     <li>{@link #part()} —— 跟随的原版骨骼，走路摆臂、低头转颈全由它免费提供；</li>
 *     <li>{@link #transform()} —— 挂上去之后再叠加的偏移 / 欧拉旋转 / 缩放（顺序就是
 *         平移 → 旋转 → 缩放，与 {@code .bbmodel} 的 bone 语义一致）；</li>
 *     <li>{@link #tintARGB()} / {@link #alpha()} —— 这一块的着色，与护甲层的染色结果相乘。</li>
 * </ul>
 *
 * <p>{@code group} 字段是模型侧的分组名（Blockbench 的 cube group / OBJ 的 {@code g} 行）。
 * 一个规则里通常有 {@code head}、{@code body}、{@code right_arm}… 若干条锚点；
 * 模型里没被任何锚点提到的分组，走规则的兜底锚点（键名 {@code "*"}）。
 *
 * <p>本类可变，且<b>就是</b>编辑器的编辑对象：游戏内拖滑杆直接改这里，渲染每帧读这里，
 * 落盘由 {@link ObjAttachmentStore} 节流做，因此不存在「改了不生效」的中间层。
 */
@OnlyIn(Dist.CLIENT)
public final class AttachAnchor {
    /** 兜底锚点的键名：所有未被显式点名的分组都归它。 */
    public static final String FALLBACK_KEY = "*";

    private final String group;
    private final DebugTransform transform = new DebugTransform();
    @Nullable
    private AttachPart part;
    /**
     * 是否先把该分组的几何平移到「自己包围盒中心在原点」再施加变换。
     *
     * <p>默认开。关掉后旋转会绕模型原点发生，长柄武器会甩出很远——留着这个开关是为了
     * 兼容「Blockbench 里已经把轴心点摆好」的工程。
     */
    private boolean centerOnGroup = true;
    private int tintARGB = 0xFF_FF_FF_FF;
    private float alpha = 1.0F;
    private boolean enabled = true;

    public AttachAnchor(String group) {
        this.group = group == null || group.isEmpty() ? FALLBACK_KEY : group;
    }

    public AttachAnchor(String group, AttachPart part) {
        this(group);
        this.part = part;
    }

    /** 模型分组名；兜底锚点是 {@link #FALLBACK_KEY}。 */
    public String group() {
        return this.group;
    }

    /** 跟随的骨骼；{@code null} 表示「由装备槽决定」，见 {@link AttachPart#defaultForSlot}。 */
    @Nullable
    public AttachPart part() {
        return this.part;
    }

    public AttachAnchor setPart(@Nullable AttachPart part) {
        this.part = part;
        return this;
    }

    /** 可变的叠加变换；渲染侧只读，编辑器直接写。 */
    public DebugTransform transform() {
        return this.transform;
    }

    public boolean centerOnGroup() {
        return this.centerOnGroup;
    }

    public AttachAnchor setCenterOnGroup(boolean v) {
        this.centerOnGroup = v;
        return this;
    }

    /** 与材质色 / 护甲层染色相乘的整体色。 */
    public int tintARGB() {
        return this.tintARGB;
    }

    public AttachAnchor setTint(int argb) {
        this.tintARGB = argb;
        return this;
    }

    /** 额外透明度乘数，1 = 沿用贴图 alpha。 */
    public float alpha() {
        return this.alpha;
    }

    public AttachAnchor setAlpha(float alpha) {
        this.alpha = Math.clamp(alpha, 0.0F, 1.0F);
        return this;
    }

    /** 关掉即这一块几何不画（比删掉锚点方便，用来逐块对比定位问题）。 */
    public boolean enabled() {
        return this.enabled;
    }

    public AttachAnchor setEnabled(boolean enabled) {
        this.enabled = enabled;
        return this;
    }

    /** 数值是否全为默认（编辑器据此判断要不要标脏）。 */
    public boolean isPristine() {
        return this.enabled && this.centerOnGroup && this.tintARGB == 0xFF_FF_FF_FF
                && this.alpha >= 0.999F && this.transform.isIdentity();
    }

    /** 复位挪动量与着色，但保留分组名与骨骼（编辑器「复位」按钮语义）。 */
    public AttachAnchor reset() {
        this.transform.reset();
        this.centerOnGroup = true;
        this.tintARGB = 0xFF_FF_FF_FF;
        this.alpha = 1.0F;
        this.enabled = true;
        return this;
    }

    public JsonObject toJson() {
        JsonObject o = new JsonObject();
        if (this.part != null) {
            o.addProperty("part", this.part.bone());
        }
        o.add("offset", vec(this.transform.offsetRef().x, this.transform.offsetRef().y, this.transform.offsetRef().z));
        o.add("rotation", vec(this.transform.rotationRef().x, this.transform.rotationRef().y, this.transform.rotationRef().z));
        o.add("scale", vec(this.transform.scaleRef().x, this.transform.scaleRef().y, this.transform.scaleRef().z));
        o.addProperty("tint", AttachColor.toText(this.tintARGB));
        o.addProperty("alpha", round(this.alpha));
        if (!this.centerOnGroup) {
            o.addProperty("center", false);
        }
        if (!this.enabled) {
            o.addProperty("enabled", false);
        }
        return o;
    }

    public AttachAnchor fromJson(JsonObject o) {
        reset();
        if (o == null) {
            return this;
        }
        if (o.has("part") && !o.get("part").isJsonNull()) {
            this.part = AttachPart.parse(o.get("part").getAsString());
        }
        readVec(o, "offset", v -> this.transform.setOffset(v[0], v[1], v[2]));
        readVec(o, "rotation", v -> this.transform.setRotation(v[0], v[1], v[2]));
        readVec(o, "scale", v -> this.transform.setScale(v[0], v[1], v[2]));
        if (o.has("tint") && !o.get("tint").isJsonNull()) {
            int argb = AttachColor.parse(o.get("tint").getAsString(), AttachColor.UNSET);
            if (argb != AttachColor.UNSET) {
                this.tintARGB = argb;
            }
        }
        if (o.has("alpha") && !o.get("alpha").isJsonNull()) {
            setAlpha(o.get("alpha").getAsFloat());
        }
        if (o.has("center")) {
            this.centerOnGroup = o.get("center").getAsBoolean();
        }
        if (o.has("enabled")) {
            this.enabled = o.get("enabled").getAsBoolean();
        }
        return this;
    }

    @Override
    public String toString() {
        return (this.part == null ? "auto" : this.part.bone()) + " " + this.transform;
    }

    // —— 小工具：向量统一存成 [x,y,z]（与 ObjItemPose 的写法一致，比三个字段短） ——

    private interface VecConsumer {
        void accept(float[] xyz);
    }

    private static void readVec(JsonObject o, String key, VecConsumer dest) {
        if (!o.has(key) || !o.get(key).isJsonArray()) {
            return;
        }
        float[] v = {0.0F, 0.0F, 0.0F};
        JsonElement e = o.get(key);
        for (int i = 0; i < 3 && i < e.getAsJsonArray().size(); i++) {
            JsonElement item = e.getAsJsonArray().get(i);
            v[i] = item == null || item.isJsonNull() ? 0.0F : item.getAsFloat();
        }
        dest.accept(v);
    }

    private static JsonArray vec(float x, float y, float z) {
        JsonArray a = new JsonArray();
        a.add(round(x));
        a.add(round(y));
        a.add(round(z));
        return a;
    }

    private static float round(float v) {
        return Math.round(v * 10000.0F) / 10000.0F;
    }
}
