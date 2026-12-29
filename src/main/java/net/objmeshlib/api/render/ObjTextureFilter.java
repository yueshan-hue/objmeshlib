package net.objmeshlib.api.render;

import com.mojang.blaze3d.platform.GlStateManager;
import com.mojang.blaze3d.systems.RenderSystem;
import net.minecraft.client.renderer.texture.AbstractTexture;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.api.distmarker.OnlyIn;
import org.lwjgl.opengl.EXTTextureFilterAnisotropic;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL;

/**
 * 纹理采样开关（加法 API，默认保持历史行为）。
 *
 * <ul>
 *   <li>{@link #generateMipmaps()} 默认 {@code false}：内嵌 bbmodel 贴图仍按 NEAREST、无 mipmap 上传。</li>
 *   <li>{@link #maxAnisotropy()} 默认 {@code 1}：不请求各向异性；{@code >1} 时在支持扩展的情况下夹到驱动上限。</li>
 * </ul>
 *
 * <p>作用范围：
 * <ul>
 *   <li>本库 {@code BbTextureStore} 内嵌贴图（上传后立即应用）；</li>
 *   <li>使用方对自己的 {@link AbstractTexture} 调用 {@link #applyToBoundTexture()} /
 *       {@link #apply(AbstractTexture)}。</li>
 * </ul>
 * 原版图集（terrain/atlas）不在此改写——那是资源包 / 原版管线的契约，强行改会牵动全游戏贴图。
 */
@OnlyIn(Dist.CLIENT)
public final class ObjTextureFilter {
    private static volatile boolean generateMipmaps = false;
    private static volatile float maxAnisotropy = 1.0F;

    private ObjTextureFilter() {
    }

    public static boolean generateMipmaps() {
        return generateMipmaps;
    }

    /** {@code true} 时内嵌贴图上传走线性 mipmap 过滤；默认 {@code false}。 */
    public static void setGenerateMipmaps(boolean enabled) {
        generateMipmaps = enabled;
    }

    public static float maxAnisotropy() {
        return maxAnisotropy;
    }

    /**
     * 设置期望的各向异性上限。{@code 1} 表示关闭（默认）；更大的值在
     * {@link #applyToBoundTexture()} 时夹到 {@code GL_MAX_TEXTURE_MAX_ANISOTROPY_EXT}。
     */
    public static void setMaxAnisotropy(float value) {
        if (!(value >= 1.0F)) {
            maxAnisotropy = 1.0F;
        } else {
            maxAnisotropy = value;
        }
    }

    /** 重置为默认（无 mipmap、无各向异性）。 */
    public static void reset() {
        generateMipmaps = false;
        maxAnisotropy = 1.0F;
    }

    /**
     * 绑定 {@code texture} 后对其当前 GL 纹理对象应用本开关。
     * 可在任意已上传的自定义纹理上调用；对原版图集请自行评估副作用。
     */
    public static void apply(AbstractTexture texture) {
        if (texture == null) {
            return;
        }
        RenderSystem.assertOnRenderThreadOrInit();
        texture.bind();
        applyToBoundTexture();
    }

    /**
     * 假定 {@code GL_TEXTURE_2D} 已绑定。按当前开关设置 min/mag 与各向异性。
     */
    public static void applyToBoundTexture() {
        RenderSystem.assertOnRenderThreadOrInit();
        boolean mip = generateMipmaps;
        // blur=mip 时用线性；关闭 mipmap 时保持像素风 NEAREST，与历史 EmbeddedTexture 一致
        GlStateManager._texParameter(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER,
                mip ? GL11.GL_LINEAR_MIPMAP_LINEAR : GL11.GL_NEAREST);
        GlStateManager._texParameter(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER,
                mip ? GL11.GL_LINEAR : GL11.GL_NEAREST);
        float want = maxAnisotropy;
        if (want > 1.0F && GL.getCapabilities().GL_EXT_texture_filter_anisotropic) {
            float hwMax = GL11.glGetFloat(EXTTextureFilterAnisotropic.GL_MAX_TEXTURE_MAX_ANISOTROPY_EXT);
            float applied = Math.min(want, hwMax);
            GlStateManager._texParameter(GL11.GL_TEXTURE_2D,
                    EXTTextureFilterAnisotropic.GL_TEXTURE_MAX_ANISOTROPY_EXT, applied);
        }
    }
}
