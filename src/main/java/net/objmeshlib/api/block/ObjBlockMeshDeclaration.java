package net.objmeshlib.api.block;

import net.minecraft.world.level.block.state.BlockState;
import org.jetbrains.annotations.Nullable;

/**
 * 一份方块网格声明：按原版 blockstates 的 {@code variants} / {@code multipart}
 * 语义，把 {@link BlockState} 解析成 {@link ObjBlockMeshChoice}。
 *
 * <p>声明文件放在 {@code assets/<ns>/objmeshlib/blockstates/<path>.json}，
 * 由 {@link ObjBlockMeshes#bind} 显式绑定到方块实体类型——库不扫描、不猜。
 */
public interface ObjBlockMeshDeclaration {
    /** 当前方块状态应使用的网格；无匹配时返回 {@code null}（渲染器静默跳过）。 */
    @Nullable
    ObjBlockMeshChoice resolve(BlockState state);
}
