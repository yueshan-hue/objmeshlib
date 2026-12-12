package net.objmeshlib.api.render;

import com.mojang.blaze3d.vertex.PoseStack;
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
 */
@OnlyIn(Dist.CLIENT)
public class ObjItemBlockEntityRenderer extends BlockEntityWithoutLevelRenderer {
    private final Function<ItemStack, @Nullable ObjInstance> provider;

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
        super(dispatcher, models);
        this.provider = provider;
    }

    /** 所有物品栈共用一个实例（静态展示模型常用）。 */
    public static ObjItemBlockEntityRenderer fixed(
            BlockEntityRenderDispatcher dispatcher,
            EntityModelSet models,
            ObjInstance instance
    ) {
        return new ObjItemBlockEntityRenderer(dispatcher, models, stack -> instance);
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
        instance.renderAsItemInItemRenderer(poseStack, bufferSource, packedLight, packedOverlay);
    }

    /** 子类可覆写：按物品栈 / 显示场景挑不同的模型或动画。 */
    @Nullable
    protected ObjInstance resolve(ItemStack stack, ItemDisplayContext context) {
        return this.provider.apply(stack);
    }
}
