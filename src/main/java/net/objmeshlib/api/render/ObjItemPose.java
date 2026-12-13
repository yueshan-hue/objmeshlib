package net.objmeshlib.api.render;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.math.Axis;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.api.distmarker.OnlyIn;
import net.objmeshlib.api.mesh.ObjBounds;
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
 *     <li>{@link Builder#fitSize(float)}：把最长边等比缩放到目标方块数（与模型实际尺寸无关）；</li>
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
            float longest = Math.max(size.x, Math.max(size.y, size.z));
            if (longest > 1.0E-4F) {
                s = this.fitSize / longest;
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

    public Builder toBuilder() {
        return new Builder()
                .scale(this.scale)
                .fitSize(this.fitSize)
                .rotation(this.rotX, this.rotY, this.rotZ)
                .offset(this.offsetX, this.offsetY, this.offsetZ)
                .anchor(this.anchorX, this.anchorY, this.anchorZ)
                .neutralizeVanillaOffset(this.neutralizeOffset);
    }

    public static Builder builder() {
        return new Builder();
    }

    /** 链式构造器。所有量默认「不改动」：scale=1、fitSize=0(关)、角度=0、偏移=0、锚点=几何中心、抵消偏移=开。 */
    public static final class Builder {
        private float scale = 1.0F;
        private float fitSize = 0.0F;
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

        /** 把包围盒最长边缩放到该方块数；{@code <=0} 表示关闭、改用 {@link #scale(float)}。 */
        public Builder fitSize(float blocks) {
            this.fitSize = blocks;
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
