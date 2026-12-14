package com.example.consumermod.client;

import net.minecraft.client.model.geom.EntityModelSet;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderDispatcher;
import net.minecraft.world.item.ItemDisplayContext;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.api.distmarker.OnlyIn;
import net.objmeshlib.api.render.ObjItemBlockEntityRenderer;
import net.objmeshlib.api.render.ObjItemPose;
import net.objmeshlib.api.render.ObjItemPose.FitAxis;

/**
 * 物品渲染器：直接复用 ObjMeshLib 的现成桥接 {@link ObjItemBlockEntityRenderer}。
 *
 * <p>父类的 {@code renderByItem} 已经把原版 {@code renderByItem} 的调用转交给 {@code resolve}
 * 返回的 {@code ObjInstance}，并正确处理了「原版已跑过相机变换 / -0.5 位移」这件事——
 * 我们只需要提供「这个物品栈该画哪个实例」以及「用什么显示姿态」两件事。
 *
 * <p><b>姿态全部走库的 {@link ObjItemPose}，不改模型文件、不写矩阵</b>：本例
 * {@code sword.bbmodel} 没写 {@code display}，模型被建成「剑柄在上、剑身朝下」，所以这里用
 * builder 声明「按最长边缩放到合适方块数 + 以顶端(握柄)为枢轴 + 沿 Z 翻 180° 让剑身朝上 +
 * 沿 X 轻倾像握持」，交给父类渲染器自动应用。手持与 GUI 图标各给一份姿态。
 * 若你的模型本就朝向正确且在 {@code [0,1]³} 内，把姿态传 {@code null} 即回退到原版行为。
 */
@OnlyIn(Dist.CLIENT)
public class SwordItemRenderer extends ObjItemBlockEntityRenderer {
    /**
     * 手持（第一人称）：原版 first-person 手持位本就在右下，空 {@code display} 下接近单位姿态
     * 即可落到位；只需小幅左上回拉、略缩小、轻倒角，把整把剑收回画面内。
     * （{@code offset} 的 +X 向右、-Y 向下都会把物品推出屏，方向相反才对。）
     */
    private static final ObjItemPose HAND = ObjItemPose.builder()
            .fitSize(0.55F, FitAxis.HEIGHT)
            .anchorCenter()
            .rotation(-12.0F, 0.0F, 180.0F)
            .offset(-0.12F, 0.06F, 0.0F)
            .build();

    /** GUI 图标：按最长边塞到 0.86 格、几何中心、只把剑身翻朝上。 */
    private static final ObjItemPose GUI = ObjItemPose.builder()
            .fitSize(0.86F, FitAxis.LONGEST)
            .rotation(0.0F, 0.0F, 180.0F)
            .build();

    public SwordItemRenderer(BlockEntityRenderDispatcher dispatcher, EntityModelSet models) {
        super(dispatcher, models, stack -> ConsumerModClient.shared(),
                (stack, context) -> context == ItemDisplayContext.GUI ? GUI : HAND);
    }
}
