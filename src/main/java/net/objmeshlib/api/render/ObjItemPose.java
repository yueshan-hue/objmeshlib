package net.objmeshlib.api.render;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.math.Axis;
import net.minecraft.world.item.ItemDisplayContext;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.api.distmarker.OnlyIn;
import net.objmeshlib.api.mesh.ObjBounds;
import org.jetbrains.annotations.Nullable;
import org.joml.Vector3f;

/**
 * 物品显示姿态（不可变）：把「网格按自身原点/朝向画出来」这一堆脏活收敛成一份可外部配置的声明。
 *
 * <p>用 {@link #builder()} 生成，交给 {@link ObjItemBlockEntityRenderer} 即可生效——
 * 使用方<b>不需要</b>改 {@code .bbmodel}/{@code .json} 的 {@code display} 段，也<b>不需要</b>
 * 自己在 {@code renderByItem} 里手写矩阵。
 *
 * <h2>它解决什么</h2>
 * Blockbench 源工程若没写 {@code display}，物品模型会以它在建模软件里的原始朝向、单位和原点被画出来
 * （常见症状：铺满全屏、剑身朝下、手握在刃上）。本类按 {@link ObjBounds} 自动完成：
 * <ul>
 *     <li>{@link Builder#fitSize(float)}：把包围盒某一参考边等比缩放到目标方块数（默认最长边，可用
 *         {@link Builder#fitSize(float, FitAxis)} 锁定高度/宽度/对角线）。这是<b>逐模型的启发式</b>，
 *         不承诺跨模型通用占比；</li>
 *     <li>{@link Builder#anchor(float, float, float)}：指定「枢轴落在包围盒的哪个归一化位置」，
 *         例如 {@link Builder#anchorTop()} 让手握在模型顶端（剑柄端）而非正中；</li>
 *     <li>{@link Builder#rotation(float, float, float)}：绕 X/Y/Z 的欧拉角（度），用于翻正/倾斜；</li>
 *     <li>{@link Builder#neutralizeVanillaOffset(boolean)}：抵消原版进 {@code renderByItem} 前的
 *         {@code translate(-0.5)}（默认开），让居中后的模型落回手部枢轴。</li>
 * </ul>
 *
 * <h2>变换顺序</h2>
 * 施加到调用方 {@link PoseStack} 顶（不自行 push/pop，由渲染器包裹）：
 * <pre>
 * M = T(抵消0.5) · T(offset) · Rz · Ry · Rx · S · T(-anchor)
 * </pre>
 * 即顶点先减去锚点、缩放、按 Z→Y→X 旋转、再平移。旋转顺序与原版 {@code ItemTransform} 一致，
 * 便于把 Blockbench 里看到的角度值直接填进来。
 */
@OnlyIn(Dist.CLIENT)
public final class ObjItemPose {
    /** 不做任何居中/缩放/旋转，仅抵消原版 -0.5（等价于「模型已摆好，交给原版」）。 */
    public static final ObjItemPose IDENTITY = builder().build();

    private final float scale;
    private final float fitSize;
    private final FitAxis fitAxis;
    private final float rotX;
    private final float rotY;
    private final float rotZ;
    private final float offsetX;
    private final float offsetY;
    private final float offsetZ;
    private final float anchorX;
    private final float anchorY;
    private final float anchorZ;
    private final boolean neutralizeOffset;

    private ObjItemPose(Builder b) {
        this.scale = b.scale;
        this.fitSize = b.fitSize;
        this.fitAxis = b.fitAxis;
        this.rotX = b.rotX;
        this.rotY = b.rotY;
        this.rotZ = b.rotZ;
        this.offsetX = b.offsetX;
        this.offsetY = b.offsetY;
        this.offsetZ = b.offsetZ;
        this.anchorX = b.anchorX;
        this.anchorY = b.anchorY;
        this.anchorZ = b.anchorZ;
        this.neutralizeOffset = b.neutralizeOffset;
    }


    /**
     * 握柄落在包围盒的哪一端。自动朝向会把「握柄」当作枢轴，并让刃/长边指向另一端。
     * {@link #AUTO}：取最长轴的高值端（本库示例剑：柄在 +Y、刃朝 -Y）。
     */
    public enum GripEnd {
        AUTO,
        CENTER,
        MIN_X, MAX_X,
        MIN_Y, MAX_Y,
        MIN_Z, MAX_Z
    }

    /**
     * 按显示场景与包围盒自动生成合适的缩放 / 朝向 / 锚点 / 偏移。
     * 不改模型文件，只在渲染时生效；调用方仍可用 {@link #builder()} 手调覆盖。
     *
     * <p>握柄端默认 {@link GripEnd#AUTO}（最长轴的高值端）。
     */
    public static ObjItemPose forDisplay(ItemDisplayContext context, ObjBounds bounds) {
        return forDisplay(context, bounds, GripEnd.AUTO);
    }

    /**
     * 同 {@link #forDisplay(ItemDisplayContext, ObjBounds)}，可显式指定握柄端。
     * 细长武器（剑、斧）若柄不在最长轴高值端，请传 {@link GripEnd#MIN_Y} 等。
     */
    public static ObjItemPose forDisplay(ItemDisplayContext context, ObjBounds bounds, GripEnd grip) {
        if (context == null || context == ItemDisplayContext.NONE) {
            return IDENTITY;
        }
        if (bounds == null) {
            return IDENTITY;
        }
        Vector3f size = bounds.size();
        GripEnd resolved = resolveGrip(grip, size);
        float[] anchor = anchorForGrip(resolved);
        float[] tipUp = tipUpRotation(resolved);
        boolean left = isLeftHand(context);

        return switch (context) {
            case FIRST_PERSON_RIGHT_HAND, FIRST_PERSON_LEFT_HAND -> builder()
                    // 右手：刃朝屏幕左上、柄在右下，对齐原版第一人称钻石剑的斜握方向。
                    // 物品栏图标是另一套朝向（刃朝右上），不要把第一人称改成和图标一样。
                    .fitSize(1.22F, FitAxis.HEIGHT)
                    .anchor(anchor[0], anchor[1], anchor[2])
                    .rotation(
                            tipUp[0] - 28.0F,
                            tipUp[1] + (left ? -76.0F : 76.0F),
                            tipUp[2] + (left ? -10.0F : 10.0F))
                    .offset(left ? -0.18F : 0.18F, 0.22F, 0.03F)
                    .build();
            case THIRD_PERSON_RIGHT_HAND, THIRD_PERSON_LEFT_HAND -> builder()
                    // 第三人称：剑身立面朝向镜头，刃朝下垂在手臂旁，对齐原版钻石剑。
                    // 旧的 Y=-90 会把剑转到沿视线方向，正面只剩一小截。
                    .fitSize(0.58F, FitAxis.HEIGHT)
                    .anchor(anchor[0], anchor[1], anchor[2])
                    .rotation(90.0F, left ? 180.0F : 0.0F, 180.0F)
                    .offset(0.0F, 0.0F, 0.32F)
                    .build();
            case GUI -> builder()
                    // Y=135：刃朝屏幕右上、柄在左下，对齐原版剑的物品栏图标。225 会得到相反的斜向。
                    .fitSize(1.35F, FitAxis.LONGEST)
                    .anchorCenter()
                    .rotation(tipUp[0] + 30.0F, tipUp[1] + 135.0F, tipUp[2])
                    .build();
            case GROUND -> builder()
                    // 掉落物：斜放，刃朝右上，尺寸接近原版钻石剑掉落。
                    .fitSize(0.66F, FitAxis.LONGEST)
                    .anchorCenter()
                    .rotation(tipUp[0], tipUp[1] + 180.0F, tipUp[2] - 45.0F)
                    .offset(0.0F, 0.08F, 0.0F)
                    .build();
            case FIXED -> builder()
                    // 展示框会再乘 0.5，且原版 generated 的 fixed 带 Y=180，画面左右与 GUI 相反。
                    // Y=225：框内刃朝右上、柄在左下，对齐原版剑在展示框里的斜放。
                    .fitSize(2.10F, FitAxis.LONGEST)
                    .anchorCenter()
                    .rotation(tipUp[0] + 30.0F, tipUp[1] + 225.0F, tipUp[2] + 22.0F)
                    .build();
            case HEAD -> builder()
                    .fitSize(0.55F, FitAxis.LONGEST)
                    .anchorCenter()
                    .rotation(tipUp[0], tipUp[1], tipUp[2])
                    .build();
            default -> IDENTITY;
        };
    }

    private static boolean isLeftHand(ItemDisplayContext context) {
        return context == ItemDisplayContext.FIRST_PERSON_LEFT_HAND
                || context == ItemDisplayContext.THIRD_PERSON_LEFT_HAND;
    }

    private static GripEnd resolveGrip(GripEnd grip, Vector3f size) {
        if (grip != null && grip != GripEnd.AUTO) {
            return grip;
        }
        float ax = Math.abs(size.x);
        float ay = Math.abs(size.y);
        float az = Math.abs(size.z);
        if (ay >= ax && ay >= az) {
            return GripEnd.MAX_Y;
        }
        if (ax >= az) {
            return GripEnd.MAX_X;
        }
        return GripEnd.MAX_Z;
    }

    private static float[] anchorForGrip(GripEnd grip) {
        return switch (grip) {
            case CENTER, AUTO -> new float[]{0.5F, 0.5F, 0.5F};
            case MIN_X -> new float[]{0.0F, 0.5F, 0.5F};
            case MAX_X -> new float[]{1.0F, 0.5F, 0.5F};
            case MIN_Y -> new float[]{0.5F, 0.0F, 0.5F};
            case MAX_Y -> new float[]{0.5F, 1.0F, 0.5F};
            case MIN_Z -> new float[]{0.5F, 0.5F, 0.0F};
            case MAX_Z -> new float[]{0.5F, 0.5F, 1.0F};
        };
    }

    /**
     * 把「从握柄指向刃」的方向转到 +Y（尖朝上）所需的欧拉角（度）。
     * 握柄在 {@link GripEnd#MAX_Y} 时刃在 -Y，绕 X 转 180°。
     */
    private static float[] tipUpRotation(GripEnd grip) {
        return switch (grip) {
            case MAX_Y -> new float[]{180.0F, 0.0F, 0.0F};
            case MIN_Y -> new float[]{0.0F, 0.0F, 0.0F};
            case MAX_X -> new float[]{0.0F, 0.0F, -90.0F};
            case MIN_X -> new float[]{0.0F, 0.0F, 90.0F};
            case MAX_Z -> new float[]{90.0F, 0.0F, 0.0F};
            case MIN_Z -> new float[]{-90.0F, 0.0F, 0.0F};
            case CENTER, AUTO -> new float[]{180.0F, 0.0F, 0.0F};
        };
    }

    /**
     * 自适应缩放所依据的参考维度：{@code fitSize} 会把这一维缩放到目标方块数，另两维随之等比变化。
     */
    public enum FitAxis {
        /** 最长边（默认）：保证整体不超出目标尺寸，但对细长件与方块件的屏幕占比不一致。 */
        LONGEST,
        /** 包围盒对角线长度：比最长边更贴近「整体体量」，跨形状占比更均衡。 */
        DIAGONAL,
        /** 仅按 X（宽）归一。 */
        WIDTH,
        /** 仅按 Y（高）归一：适合武器按长度锁定。 */
        HEIGHT,
        /** 仅按 Z（深）归一。 */
        DEPTH
    }

    /** 取 {@link FitAxis} 指定的参考长度；{@code LONGEST}/{@code DIAGONAL} 走组合量，其余取单轴。 */
    private static float referenceExtent(Vector3f size, FitAxis axis) {
        switch (axis) {
            case WIDTH:
                return size.x;
            case HEIGHT:
                return size.y;
            case DEPTH:
                return size.z;
            case DIAGONAL:
                return (float) Math.sqrt(size.x * size.x + size.y * size.y + size.z * size.z);
            case LONGEST:
            default:
                return Math.max(size.x, Math.max(size.y, size.z));
        }
    }

    /**
     * 把本姿态叠加到当前 {@link PoseStack} 栈顶。调用方需自行 {@code pushPose/popPose} 包裹，
     * 并在其后提交网格顶点。
     *
     * @param bounds 目标网格的包围盒（用于算锚点世界位置与自适应缩放）
     */
    public void apply(PoseStack poseStack, ObjBounds bounds) {
        Vector3f min = bounds.min();
        Vector3f size = bounds.size();
        float anchorXw = min.x + this.anchorX * size.x;
        float anchorYw = min.y + this.anchorY * size.y;
        float anchorZw = min.z + this.anchorZ * size.z;

        float s = this.scale;
        if (this.fitSize > 0.0F) {
            float ref = referenceExtent(size, this.fitAxis);
            if (ref > 1.0E-4F) {
                s = this.fitSize / ref;
            }
        }

        if (this.neutralizeOffset) {
            poseStack.translate(0.5F, 0.5F, 0.5F);
        }
        if (this.offsetX != 0.0F || this.offsetY != 0.0F || this.offsetZ != 0.0F) {
            poseStack.translate(this.offsetX, this.offsetY, this.offsetZ);
        }
        if (this.rotZ != 0.0F) {
            poseStack.mulPose(Axis.ZP.rotationDegrees(this.rotZ));
        }
        if (this.rotY != 0.0F) {
            poseStack.mulPose(Axis.YP.rotationDegrees(this.rotY));
        }
        if (this.rotX != 0.0F) {
            poseStack.mulPose(Axis.XP.rotationDegrees(this.rotX));
        }
        poseStack.scale(s, s, s);
        poseStack.translate(-anchorXw, -anchorYw, -anchorZw);
    }

    /** 固定缩放倍数。 */
    public float scale() {
        return this.scale;
    }

    /** 自适应目标边长；{@code <=0} 表示关闭。 */
    public float fitSize() {
        return this.fitSize;
    }

    public float rotX() {
        return this.rotX;
    }

    public float rotY() {
        return this.rotY;
    }

    public float rotZ() {
        return this.rotZ;
    }

    public float offsetX() {
        return this.offsetX;
    }

    public float offsetY() {
        return this.offsetY;
    }

    public float offsetZ() {
        return this.offsetZ;
    }

    public float anchorX() {
        return this.anchorX;
    }

    public float anchorY() {
        return this.anchorY;
    }

    public float anchorZ() {
        return this.anchorZ;
    }

    /** 是否抵消原版进 {@code renderByItem} 前的 {@code translate(-0.5)}。 */
    public boolean neutralizesVanillaOffset() {
        return this.neutralizeOffset;
    }

    public Builder toBuilder() {
        return new Builder()
                .scale(this.scale)
                .fitSize(this.fitSize, this.fitAxis)
                .rotation(this.rotX, this.rotY, this.rotZ)
                .offset(this.offsetX, this.offsetY, this.offsetZ)
                .anchor(this.anchorX, this.anchorY, this.anchorZ)
                .neutralizeVanillaOffset(this.neutralizeOffset);
    }

    // ------------------------------------------------------------------
    // JSON 往返（挂点参考文件要能存得回、改得动）
    // ------------------------------------------------------------------

    /**
     * 写成 JSON。约定用三元数组，方便手改：
     * <pre>{@code {"scale":1.0,"fitSize":0.0,"rotation":[0,0,0],"offset":[0,0.1,0],"anchor":[0.5,0,0.5]}}</pre>
     * 只输出与非默认值不同的字段，保持参考文件短。字段含义见 {@link Builder}。
     */
    public JsonObject toJson() {
        JsonObject o = new JsonObject();
        if (Math.abs(this.scale - 1.0F) > 1.0E-5F) {
            o.addProperty("scale", round(this.scale));
        }
        if (this.fitSize > 0.0F) {
            o.addProperty("fitSize", round(this.fitSize));
        }
        putVec(o, "rotation", this.rotX, this.rotY, this.rotZ, 0.0F);
        putVec(o, "offset", this.offsetX, this.offsetY, this.offsetZ, 0.0F);
        putVec(o, "anchor", this.anchorX, this.anchorY, this.anchorZ, 0.5F);
        if (!this.neutralizeOffset) {
            o.addProperty("neutralize", false);
        }
        return o;
    }

    /** 从 JSON 读回；缺字段取默认值，多余字段忽略（向前兼容）。{@code null} 即返回恒等姿态。 */
    public static ObjItemPose fromJson(@Nullable JsonObject o) {
        if (o == null) {
            return IDENTITY;
        }
        Builder b = builder();
        b.scale(num(o, "scale", 1.0F)).fitSize(num(o, "fitSize", 0.0F));
        float[] rot = vec(o, "rotation", 0.0F);
        b.rotation(rot[0], rot[1], rot[2]);
        float[] off = vec(o, "offset", 0.0F);
        b.offset(off[0], off[1], off[2]);
        float[] anc = vec(o, "anchor", 0.5F);
        b.anchor(anc[0], anc[1], anc[2]);
        if (o.has("neutralize")) {
            b.neutralizeVanillaOffset(o.get("neutralize").getAsBoolean());
        }
        return b.build();
    }

    private static void putVec(JsonObject o, String key, float x, float y, float z, float fallback) {
        if (Math.abs(x - fallback) < 1.0E-5F && Math.abs(y - fallback) < 1.0E-5F && Math.abs(z - fallback) < 1.0E-5F) {
            return;
        }
        com.google.gson.JsonArray a = new com.google.gson.JsonArray();
        a.add(round(x));
        a.add(round(y));
        a.add(round(z));
        o.add(key, a);
    }

    private static float[] vec(JsonObject o, String key, float fallback) {
        float[] out = {fallback, fallback, fallback};
        if (!o.has(key) || !o.get(key).isJsonArray()) {
            return out;
        }
        com.google.gson.JsonArray a = o.getAsJsonArray(key);
        for (int i = 0; i < 3 && i < a.size(); i++) {
            JsonElement e = a.get(i);
            out[i] = e == null || e.isJsonNull() ? fallback : e.getAsFloat();
        }
        return out;
    }

    private static float num(JsonObject o, String key, float fallback) {
        return o.has(key) && !o.get(key).isJsonNull() ? o.get(key).getAsFloat() : fallback;
    }

    private static float round(float v) {
        return Math.round(v * 10000.0F) / 10000.0F;
    }

    public static Builder builder() {
        return new Builder();
    }

    /** 链式构造器。所有量默认「不改动」：scale=1、fitSize=0(关)、角度=0、偏移=0、锚点=几何中心、抵消偏移=开。 */
    public static final class Builder {
        private float scale = 1.0F;
        private float fitSize = 0.0F;
        private FitAxis fitAxis = FitAxis.LONGEST;
        private float rotX = 0.0F;
        private float rotY = 0.0F;
        private float rotZ = 0.0F;
        private float offsetX = 0.0F;
        private float offsetY = 0.0F;
        private float offsetZ = 0.0F;
        private float anchorX = 0.5F;
        private float anchorY = 0.5F;
        private float anchorZ = 0.5F;
        private boolean neutralizeOffset = true;

        /** 固定缩放倍数（与 {@link #fitSize(float)} 二选一；{@code fitSize>0} 时本值被覆盖）。 */
        public Builder scale(float scale) {
            this.scale = scale;
            return this;
        }

        /** 把包围盒<b>最长边</b>缩放到该方块数；{@code <=0} 表示关闭、改用 {@link #scale(float)}。 */
        public Builder fitSize(float blocks) {
            return fitSize(blocks, FitAxis.LONGEST);
        }

        /**
         * 把 {@code axis} 指定的参考维缩放到该方块数（另两维等比）；{@code blocks<=0} 关闭、改用
         * {@link #scale(float)}。理由见类注释——归一化是逐模型的启发式，不承诺通用。
         */
        public Builder fitSize(float blocks, FitAxis axis) {
            this.fitSize = blocks;
            this.fitAxis = axis == null ? FitAxis.LONGEST : axis;
            return this;
        }

        /** 绕 X/Y/Z 的欧拉角（度），施加顺序为 Z→Y→X（与原版 ItemTransform 同）。 */
        public Builder rotation(float x, float y, float z) {
            this.rotX = x;
            this.rotY = y;
            this.rotZ = z;
            return this;
        }

        public Builder rotationX(float deg) {
            this.rotX = deg;
            return this;
        }

        public Builder rotationY(float deg) {
            this.rotY = deg;
            return this;
        }

        public Builder rotationZ(float deg) {
            this.rotZ = deg;
            return this;
        }

        /** 旋转之后再叠加的平移（方块单位）。 */
        public Builder offset(float x, float y, float z) {
            this.offsetX = x;
            this.offsetY = y;
            this.offsetZ = z;
            return this;
        }

        /** 枢轴落在包围盒的归一化位置：各分量 0..1，(0.5,0.5,0.5) 即几何中心。 */
        public Builder anchor(float nx, float ny, float nz) {
            this.anchorX = nx;
            this.anchorY = ny;
            this.anchorZ = nz;
            return this;
        }

        public Builder anchorCenter() {
            return anchor(0.5F, 0.5F, 0.5F);
        }

        /** 枢轴落在顶端（+Y）：适合「剑柄在上」的模型翻正后让手握柄端。 */
        public Builder anchorTop() {
            return anchor(0.5F, 1.0F, 0.5F);
        }

        /** 枢轴落在底端（-Y）。 */
        public Builder anchorBottom() {
            return anchor(0.5F, 0.0F, 0.5F);
        }

        /** 是否叠加 {@code translate(0.5)} 抵消原版的 {@code -0.5}（默认 true）。 */
        public Builder neutralizeVanillaOffset(boolean v) {
            this.neutralizeOffset = v;
            return this;
        }

        public ObjItemPose build() {
            return new ObjItemPose(this);
        }
    }
}
