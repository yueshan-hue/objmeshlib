package net.objmeshlib.api.render;

import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.Minecraft;
import net.minecraft.client.model.geom.EntityModelSet;
import net.minecraft.client.renderer.BlockEntityWithoutLevelRenderer;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderDispatcher;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;
import net.objmeshlib.api.ObjInstance;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.api.distmarker.OnlyIn;
import org.jetbrains.annotations.Nullable;

import java.util.function.BiFunction;
import java.util.function.Function;

/**
 * 物品自定义渲染的现成桥接（需求 4）：把 {@code ItemRenderer} 的调用转交给一个
 * {@link ObjInstance}。使用方继承或直接用它的便捷工厂即可。
 *
 * <h2>接入方式（NeoForge 1.21.1）</h2>
 * 两步缺一不可：
 * <ol>
 *     <li>让物品使用 {@code IClientItemExtensions}：在 {@code Item} 里覆写
 *         {@code initializeClient(Consumer<IClientItemExtensions>)}，或在
 *         {@code RegisterClientExtensionsEvent} 里 {@code registerItem(extensions, item)}；
 *         而 {@code getCustomRenderer()} 必须返回本类实例。</li>
 *     <li>物品的模型 JSON 里 {@code "gui_light"} 之类随意，但模型必须
 *         {@code isCustomRenderer() == true}（用 {@code "parent": "builtin/generated"} 是
 *         <b>不</b>满足的；需要一张把 {@code textures} 指向自身、或显式覆写
 *         {@code isCustomRenderer} 的 {@code IBakedModel}）。原版
 *         {@code ItemRenderer.render} 只有在这个条件成立时才会调 {@code renderByItem}。</li>
 * </ol>
 *
 * <h2>变换链</h2>
 * 进入 {@link #renderByItem} 时，原版已经跑过 {@code handleCameraTransforms} 与
 * {@code translate(-0.5, -0.5, -0.5)}，所以这里只调用
 * {@link ObjInstance#renderAsItemInItemRenderer}（调试变换 + 骨骼动画），
 * 绝不能再叠一次 display 变换。
 *
 * <p>如果你的模型不需要 {@code ItemTransforms}（想完全自己控制位置），
 * 覆写 {@link #resolve(ItemStack, ItemDisplayContext)} 返回 {@code null} 以外的东西，
 * 并改为在自己的 {@code renderByItem} 里用 {@link ObjItemRenderHelper#renderItem}。
 *
 * <h2>物品显示姿态</h2>
 * 若模型没有 {@code display}（或你想用代码统一控制），传入一份 {@link ObjItemPose}（或按
 * {@link ItemDisplayContext} 分别给手 / GUI 不同姿态），本类会按包围盒自动居中、自适应缩放、
 * 锚定握持点并应用旋转——使用方无需改模型文件、也无需自己写矩阵。不传姿态时保持旧行为
 * （直接走 {@link ObjInstance#renderAsItemInItemRenderer}）。
 */
@OnlyIn(Dist.CLIENT)
public class ObjItemBlockEntityRenderer extends BlockEntityWithoutLevelRenderer {
    private final Function<ItemStack, @Nullable ObjInstance> provider;
    private final BiFunction<ItemStack, ItemDisplayContext, @Nullable ObjItemPose> poseResolver;

    /**
     * @param dispatcher 原版 BEWLR 需要，直接透传构造参数
     * @param models     同上（本类不建原版模型，仅为满足父类构造）
     * @param provider   由物品栈决定要画哪个实例；返回 {@code null} 即什么都不画
     */
    public ObjItemBlockEntityRenderer(
            BlockEntityRenderDispatcher dispatcher,
            EntityModelSet models,
            Function<ItemStack, @Nullable ObjInstance> provider
    ) {
        this(dispatcher, models, provider, (BiFunction<ItemStack, ItemDisplayContext, ObjItemPose>) null);
    }

    /** 所有显示场景共用一份 {@link ObjItemPose}。 */
    public ObjItemBlockEntityRenderer(
            BlockEntityRenderDispatcher dispatcher,
            EntityModelSet models,
            Function<ItemStack, @Nullable ObjInstance> provider,
            @Nullable ObjItemPose pose
    ) {
        this(dispatcher, models, provider, (stack, context) -> pose);
    }

    /**
     * 按显示场景解析姿态（典型：手持一套、GUI 图标一套）；解析返回 {@code null} 的场景走旧行为。
     */
    public ObjItemBlockEntityRenderer(
            BlockEntityRenderDispatcher dispatcher,
            EntityModelSet models,
            Function<ItemStack, @Nullable ObjInstance> provider,
            @Nullable BiFunction<ItemStack, ItemDisplayContext, @Nullable ObjItemPose> poseResolver
    ) {
        super(dispatcher, models);
        this.provider = provider;
        this.poseResolver = poseResolver == null ? (stack, context) -> null : poseResolver;
    }

    /** 所有物品栈共用一个实例（静态展示模型常用）。 */
    public static ObjItemBlockEntityRenderer fixed(
            BlockEntityRenderDispatcher dispatcher,
            EntityModelSet models,
            ObjInstance instance
    ) {
        return new ObjItemBlockEntityRenderer(dispatcher, models, stack -> instance);
    }

    /** 同 {@link #fixed}，附带一份统一的 {@link ObjItemPose}。 */
    public static ObjItemBlockEntityRenderer fixed(
            BlockEntityRenderDispatcher dispatcher,
            EntityModelSet models,
            ObjInstance instance,
            @Nullable ObjItemPose pose
    ) {
        return new ObjItemBlockEntityRenderer(dispatcher, models, stack -> instance, pose);
    }

    @Override
    public void renderByItem(
            ItemStack stack,
            ItemDisplayContext context,
            PoseStack poseStack,
            MultiBufferSource bufferSource,
            int packedLight,
            int packedOverlay
    ) {
        ObjInstance instance = resolve(stack, context);
        if (instance == null) {
            return;
        }
        ObjItemPose pose = this.poseResolver.apply(stack, context);
        if (pose == null) {
            // 旧行为：交给原版已应用过相机/display 变换的链，只叠动画与调试变换。
            instance.renderAsItemInItemRenderer(poseStack, bufferSource, packedLight, packedOverlay);
            return;
        }
        poseStack.pushPose();
        pose.apply(poseStack, instance.bounds());
        // 有动画时按帧内比例插值；无动画的模型设不设都一样（默认 1.0 = 直接用当前姿态）。
        instance.setInterpolation(partialTick());
        instance.render(poseStack, bufferSource, packedLight, packedOverlay);
        poseStack.popPose();
    }

    /** 子类可覆写：按物品栈 / 显示场景挑不同的模型或动画。 */
    @Nullable
    protected ObjInstance resolve(ItemStack stack, ItemDisplayContext context) {
        return this.provider.apply(stack);
    }

    private static float partialTick() {
        Minecraft mc = Minecraft.getInstance();
        return mc == null ? 1.0F : mc.getTimer().getGameTimeDeltaPartialTick(false);
    }
}
