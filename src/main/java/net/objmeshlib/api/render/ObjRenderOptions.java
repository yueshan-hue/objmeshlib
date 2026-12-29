package net.objmeshlib.api.render;

import net.objmeshlib.api.debug.IDebugTransform;
import net.objmeshlib.api.mesh.ObjMaterial;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.api.distmarker.OnlyIn;
import org.jetbrains.annotations.Nullable;

import java.util.function.Function;

/**
 * 渲染期选项（不可变）。用 {@link #builder()} 生成，{@link #toBuilder()} 派生。
 *
 * <p>这里只放「怎么画」的开关；「画什么姿态」由
 * {@link net.objmeshlib.api.anim.AnimationPlayer} / {@link net.objmeshlib.api.ObjInstance} 决定，
 * 光照与 HUD 叠加值走 {@code render} 的参数，避免把它们塞进缓存 key。
 */
@OnlyIn(Dist.CLIENT)
public final class ObjRenderOptions {
    /** 默认：允许 VBO、按材质色着色、不额外调透明、跟随材质的双面标记。 */
    public static final ObjRenderOptions DEFAULT = builder().build();

    /** 由材质推导 {@code RenderType} 的回调；使用方可换成自己的图层。 */
    @OnlyIn(Dist.CLIENT)
    public interface RenderTypeResolver extends Function<ObjMaterial, net.minecraft.client.renderer.RenderType> {
    }

    private final boolean gpuBuffers;
    private final boolean useMaterialColor;
    private final int tintARGB;
    private final float alpha;
    private final float uvScrollU;
    private final float uvScrollV;
    @Nullable
    private final Boolean doubleSidedOverride;
    @Nullable
    private final IDebugTransform debugTransform;
    private final RenderTypeResolver resolver;

    private ObjRenderOptions(Builder b) {
        this.gpuBuffers = b.gpuBuffers;
        this.useMaterialColor = b.useMaterialColor;
        this.tintARGB = b.tintARGB;
        this.alpha = b.alpha;
        this.uvScrollU = b.uvScrollU;
        this.uvScrollV = b.uvScrollV;
        this.doubleSidedOverride = b.doubleSidedOverride;
        this.debugTransform = b.debugTransform;
        this.resolver = b.resolver == null ? ObjRenderTypes.DEFAULT_RESOLVER : b.resolver;
    }

    /** 是否优先走常驻 VBO 路径（false 时始终逐帧提交顶点）。 */
    public boolean gpuBuffers() {
        return this.gpuBuffers;
    }

    /** 是否把 MTL 的 Kd 写进顶点色；false 时顶点色恒为 {@code tintARGB}。 */
    public boolean useMaterialColor() {
        return this.useMaterialColor;
    }

    /** 与材质色相乘的整体着色（ARGB）。 */
    public int tintARGB() {
        return this.tintARGB;
    }

    /** 额外透明度乘数，1 表示沿用材质 alpha。 */
    public float alpha() {
        return this.alpha;
    }

    /** UV 滚动偏移 U（加法；默认 0，不改历史采样）。非零时禁用 VBO 路径。 */
    public float uvScrollU() {
        return this.uvScrollU;
    }

    /** UV 滚动偏移 V（加法；默认 0）。 */
    public float uvScrollV() {
        return this.uvScrollV;
    }

    /** 任一轴非零即视为启用 UV 动画。 */
    public boolean hasUvScroll() {
        return this.uvScrollU != 0.0F || this.uvScrollV != 0.0F;
    }

    /** {@code null} 表示沿用材质/MOD 设置；非空则强制开/关背面剔除。 */
    @Nullable
    public Boolean doubleSidedOverride() {
        return this.doubleSidedOverride;
    }

    /** 外部调试偏移/旋转/缩放；{@code null} 即不叠加。 */
    @Nullable
    public IDebugTransform debugTransform() {
        return this.debugTransform;
    }

    public RenderTypeResolver renderTypeResolver() {
        return this.resolver;
    }

    public Builder toBuilder() {
        return new Builder()
                .gpuBuffers(this.gpuBuffers)
                .useMaterialColor(this.useMaterialColor)
                .tint(this.tintARGB)
                .alpha(this.alpha)
                .uvScroll(this.uvScrollU, this.uvScrollV)
                .doubleSided(this.doubleSidedOverride)
                .debugTransform(this.debugTransform)
                .renderTypeResolver(this.resolver);
    }

    /** 只换调试变换，其余不变（渲染热路径里避免重新走一遍 builder）。 */
    public ObjRenderOptions withDebugTransform(@Nullable IDebugTransform transform) {
        if (transform == this.debugTransform) {
            return this;
        }
        return toBuilder().debugTransform(transform).build();
    }

    public static Builder builder() {
        return new Builder();
    }

    /** 链式构造器。 */
    public static final class Builder {
        private boolean gpuBuffers = true;
        private boolean useMaterialColor = true;
        private int tintARGB = 0xFF_FF_FF_FF;
        private float alpha = 1.0F;
        private float uvScrollU = 0.0F;
        private float uvScrollV = 0.0F;
        @Nullable
        private Boolean doubleSidedOverride;
        @Nullable
        private IDebugTransform debugTransform;
        @Nullable
        private RenderTypeResolver resolver;

        public Builder gpuBuffers(boolean v) {
            this.gpuBuffers = v;
            return this;
        }

        public Builder useMaterialColor(boolean v) {
            this.useMaterialColor = v;
            return this;
        }

        public Builder tint(int argb) {
            this.tintARGB = argb;
            return this;
        }

        /** 只调透明度（RGB 保持白），等价于 {@code tint(ARGB32.color(alpha, 0xFFFFFF))}。 */
        public Builder alpha(float alpha) {
            this.alpha = Math.clamp(alpha, 0.0F, 1.0F);
            return this;
        }

        /** 贴图 UV 滚动（流体/能量条等）；默认 (0,0)。 */
        public Builder uvScroll(float u, float v) {
            this.uvScrollU = u;
            this.uvScrollV = v;
            return this;
        }

        /** {@code null} 表示沿用材质设置。 */
        public Builder doubleSided(@Nullable Boolean v) {
            this.doubleSidedOverride = v;
            return this;
        }

        public Builder debugTransform(@Nullable IDebugTransform transform) {
            this.debugTransform = transform;
            return this;
        }

        public Builder renderTypeResolver(@Nullable RenderTypeResolver resolver) {
            this.resolver = resolver;
            return this;
        }

        public ObjRenderOptions build() {
            return new ObjRenderOptions(this);
        }
    }
}
