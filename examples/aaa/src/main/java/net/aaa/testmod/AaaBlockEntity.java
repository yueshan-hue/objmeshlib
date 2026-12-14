package net.aaa.testmod;

import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;

/** 纯占位方块实体：只为给库渲染器提供挂载点，无逻辑、无同步。 */
public final class AaaBlockEntity extends BlockEntity {
    public AaaBlockEntity(BlockPos pos, BlockState state) {
        super(AaaMod.FOO_BE.get(), pos, state);
    }
}
