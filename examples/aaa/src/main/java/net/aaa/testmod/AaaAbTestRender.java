package net.aaa.testmod;

import net.minecraft.client.renderer.entity.EntityRendererProvider;
import net.minecraft.resources.ResourceLocation;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.api.distmarker.OnlyIn;
import net.neoforged.neoforge.client.event.EntityRenderersEvent;
import net.objmeshlib.api.ObjInstance;
import net.objmeshlib.api.render.ObjLivingEntityRenderer;
import org.joml.Matrix4f;
import software.bernie.geckolib.model.GeoModel;
import software.bernie.geckolib.renderer.GeoEntityRenderer;

/**
 * A/B 对照的客户端侧：同一份 coffin 几何，一边交给 GeckoLib，一边交给本桥。
 *
 * <p>两边都刻意停在绑定姿态（{@link AbTestMob} 不注册控制器 / 本桥不绑动画资源），
 * 于是画面差异与矩阵差异只可能来自<b>实体变换矩阵链</b>本身。
 *
 * <p>矩阵对撞靠两个抓取点：GeckoLib 的 {@code GeoEntityRenderer#modelRenderTranslations}
 * 与本桥的 {@link ObjLivingEntityRenderer#lastModelMatrix()}，两者都取在
 * {@code scale → applyRotations → translate(0,0.01,0)} 之后、镜像与骨骼之前，
 * 位置一字不差，所以能直接按元素比。本桥另存了一份含镜像的
 * {@link ObjLivingEntityRenderer#lastRenderMatrix()}，用来看 {@code ModelSpace} 究竟加没加。
 * 取值与比对都在 {@link AbTestProbe} 里。
 */
@OnlyIn(Dist.CLIENT)
public final class AaaAbTestRender {
    /** 取证用：三类渲染器各自的实例（每种只有一只怪，实例唯一）。 */
    public static volatile GlRenderer lastGl;
    public static volatile ObjRenderer lastObj;
    public static volatile BbRenderer lastBb;

    private AaaAbTestRender() {
    }

    static void register(EntityRenderersEvent.RegisterRenderers event) {
        event.registerEntityRenderer(AaaAbTest.COFFIN_GL.get(), GlRenderer::new);
        event.registerEntityRenderer(AaaAbTest.COFFIN_OBJ.get(), ObjRenderer::new);
        event.registerEntityRenderer(AaaAbTest.BB_OBJ.get(), BbRenderer::new);
    }

    /** 不吃 GL 的默认命名规则（{@code geo/entity/<id>.geo.json}），几何与贴图各指各的。 */
    static final class CoffinGeoModel extends GeoModel<AbTestMob> {
        @Override
        @SuppressWarnings("deprecation")
        public ResourceLocation getModelResource(AbTestMob animatable) {
            return AaaAbTest.Assets.GL_GEO;
        }

        @Override
        @SuppressWarnings("deprecation")
        public ResourceLocation getTextureResource(AbTestMob animatable) {
            return AaaAbTest.Assets.TEXTURE;
        }

        @Override
        public ResourceLocation getAnimationResource(AbTestMob animatable) {
            return AaaAbTest.Assets.ANIMATION;
        }
    }

    /** 对照组：GeckoLib 官方实体渲染器，不改任何东西，用它自己的默认矩阵链。 */
    public static final class GlRenderer extends GeoEntityRenderer<AbTestMob> {
        GlRenderer(EntityRendererProvider.Context context) {
            super(context, new CoffinGeoModel());
            // 与 ObjRenderer 对齐，否则同位截图对比时脚下的阴影会先差一片
            this.shadowRadius = 0.9F;
            lastGl = this;
        }

        /** GL 把 X 镜像烘进了顶点与骨骼，这份矩阵<b>不含</b>那次镜像，与本桥抓取点同位。 */
        public Matrix4f lastModelMatrix() {
            return this.modelRenderTranslations;
        }
    }

    /** 实验组：本桥，geo 通路 → {@code GEO_EQUIVALENT}（补一次 {@code diag(-1,1,1)}）。 */
    public static final class ObjRenderer extends ObjLivingEntityRenderer<AbTestMob> {
        ObjRenderer(EntityRendererProvider.Context context) {
            super(context, AaaAbTest.Assets.OBJ_GEO, null, ModelSpace.GEO_EQUIVALENT);
            withTexture(AaaAbTest.Assets.TEXTURE);
            withShadowRadius(0.9F);
            useConventionalClips(false);
            lastObj = this;
        }
    }

    /** override 到另一空间：bbmodel 停在 Blockbench 预览空间，不能再补那次镜像。 */
    public static final class BbRenderer extends ObjLivingEntityRenderer<AbTestMob> {
        BbRenderer(EntityRendererProvider.Context context) {
            super(context, AaaAbTest.Assets.BB_MESH, null, ModelSpace.BLOCKBENCH_PROJECT);
            withShadowRadius(0.6F);
            useConventionalClips(false);
            lastBb = this;
        }

        /** 内嵌动画也别自动接上，保持绑定姿态才和另两组同口径。 */
        @Override
        protected String defaultClip(AbTestMob entity, ObjInstance instance) {
            return null;
        }
    }
}
