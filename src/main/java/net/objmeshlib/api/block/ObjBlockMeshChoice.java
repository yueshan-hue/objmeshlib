package net.objmeshlib.api.block;

import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.block.state.BlockState;
import org.jetbrains.annotations.Nullable;

/**
 * 一条方块状态 → 网格的映射结果（由声明 JSON 解析得出）。
 *
 * <p>{@code mesh} 必须是调用方已经 {@code ObjMeshLib.register(...)} 过的真实资源 id
 * （带扩展名，零隐式）。{@code animation}/{@code clip} 可选。
 */
public record ObjBlockMeshChoice(
        ResourceLocation mesh,
        @Nullable ResourceLocation animation,
        @Nullable String clip,
        int rotX,
        int rotY
) {
    public ObjBlockMeshChoice {
        if (mesh == null) {
            throw new IllegalArgumentException("mesh");
        }
        rotX = ((rotX % 360) + 360) % 360;
        rotY = ((rotY % 360) + 360) % 360;
    }

    public static ObjBlockMeshChoice of(ResourceLocation mesh) {
        return new ObjBlockMeshChoice(mesh, null, null, 0, 0);
    }
}
