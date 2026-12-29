package net.objmeshlib.api.block;

import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.block.entity.BlockEntityType;
import org.jetbrains.annotations.Nullable;

import java.util.Collection;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 方块实体类型 → 网格声明 的登记表（客户端）。
 *
 * <p>使用方在客户端初始化里：
 * <pre>{@code
 * ObjBlockMeshes.bind(MY_BE.get(), ResourceLocation.fromNamespaceAndPath("mymod", "machine"));
 * // 读取 assets/mymod/objmeshlib/blockstates/machine.json
 * event.registerBlockEntityRenderer(MY_BE.get(), ObjBlockEntityRenderer::new);
 * }</pre>
 *
 * <p>声明在资源重载时刷新；绑定关系本身跨重载保留。
 */
public final class ObjBlockMeshes {
    private static final Map<BlockEntityType<?>, ResourceLocation> BINDINGS = new ConcurrentHashMap<>();
    private static final Map<ResourceLocation, ObjBlockMeshDeclaration> LOADED = new ConcurrentHashMap<>();

    private ObjBlockMeshes() {
    }

    /**
     * 把方块实体类型绑到一份声明 id。
     *
     * @param type          使用方自己注册的 BE 类型
     * @param declarationId 对应 {@code assets/<ns>/objmeshlib/blockstates/<path>.json}
     *                      的 id，即 {@code <ns>:<path>}（不含前缀目录）
     */
    public static void bind(BlockEntityType<?> type, ResourceLocation declarationId) {
        if (type == null || declarationId == null) {
            throw new IllegalArgumentException("type/declarationId");
        }
        BINDINGS.put(type, declarationId);
    }

    public static void unbind(BlockEntityType<?> type) {
        if (type != null) {
            BINDINGS.remove(type);
        }
    }

    @Nullable
    public static ResourceLocation bindingOf(BlockEntityType<?> type) {
        return type == null ? null : BINDINGS.get(type);
    }

    /** 供重载监听写入解析结果；使用方一般不必直接调用。 */
    public static void putLoaded(ResourceLocation id, ObjBlockMeshDeclaration declaration) {
        if (id != null && declaration != null) {
            LOADED.put(id, declaration);
        }
    }

    public static void clearLoaded() {
        LOADED.clear();
    }

    @Nullable
    public static ObjBlockMeshDeclaration loaded(ResourceLocation id) {
        return id == null ? null : LOADED.get(id);
    }

    @Nullable
    public static ObjBlockMeshDeclaration declarationFor(BlockEntityType<?> type) {
        ResourceLocation id = bindingOf(type);
        return id == null ? null : LOADED.get(id);
    }

    public static Collection<ResourceLocation> boundDeclarationIds() {
        return BINDINGS.values();
    }

    public static Map<BlockEntityType<?>, ResourceLocation> bindingsView() {
        return Map.copyOf(BINDINGS);
    }
}
