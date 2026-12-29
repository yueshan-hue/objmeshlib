package com.example.consumermod.client;

import net.minecraft.client.model.geom.EntityModelSet;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderDispatcher;
import net.minecraft.world.item.ItemDisplayContext;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.api.distmarker.OnlyIn;
import net.objmeshlib.api.ObjInstance;
import net.objmeshlib.api.mesh.ObjBounds;
import net.objmeshlib.api.render.ObjItemBlockEntityRenderer;
import net.objmeshlib.api.render.ObjItemPose;

/**
 * 示例：用 {@link ObjItemBlockEntityRenderer} 把 {@link ConsumerModClient#shared()}
 * 画成手持 / GUI 物品。姿态走库的 {@link ObjItemPose#forDisplay} 自动适配，
 * 不再手填 fitSize / rotation / offset。
 *
 * <p>本例 {@code sword.bbmodel} 柄在 +Y、刃朝 -Y，故握柄端取 {@link ObjItemPose.GripEnd#MAX_Y}
 * （与 {@link ObjItemPose.GripEnd#AUTO} 对本模型等价）。若你的模型柄在另一端，改 GripEnd 即可。
 */
@OnlyIn(Dist.CLIENT)
public class SwordItemRenderer extends ObjItemBlockEntityRenderer {
    /** 握柄在包围盒 +Y 端。 */
    private static final ObjItemPose.GripEnd GRIP = ObjItemPose.GripEnd.MAX_Y;

    public SwordItemRenderer(BlockEntityRenderDispatcher dispatcher, EntityModelSet models) {
        super(dispatcher, models,
                stack -> ConsumerModClient.shared(),
                (stack, context) -> autoPose(context));
    }

    private static ObjItemPose autoPose(ItemDisplayContext context) {
        ObjInstance inst = ConsumerModClient.shared();
        ObjBounds bounds = inst == null ? null : inst.bounds();
        if (bounds == null) {
            return ObjItemPose.IDENTITY;
        }
        return ObjItemPose.forDisplay(context, bounds, GRIP);
    }
}
