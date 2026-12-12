package net.objmeshlib.internal;

import net.minecraft.client.Minecraft;
import net.objmeshlib.api.debug.DebugConfigStore;
import net.objmeshlib.api.ObjMeshManager;
import org.jetbrains.annotations.Nullable;

import java.nio.file.Path;

/**
 * 装配辅助（内部实现）。
 *
 * <p>职责：把「惰性造出全局唯一管理器」与「从哪里拿 {@code ResourceManager} / 配置目录」
 * 这些依赖 {@code Minecraft} 启动时序的琐碎细节集中在这里，{@code api.ObjMeshLib} 只负责持有单例。
 *
 * <p>{@link #newManager(DebugConfigStore)} 造的实例本身就是完整的：能懒加载、能缓存、能提供显存句柄。
 * 唯一需要额外动作的是「跟随原版资源重载」，那由
 * {@code internal.client.ClientBootstrap} 把它注册进
 * {@code RegisterClientReloadListenersEvent} 完成。
 */
public final class Bootstrap {
    private Bootstrap() {
    }

    /** 造管理器；{@code ResourceManager} 每次现场取，因此换资源包 / 重载都不会拿到陈引用。 */
    public static ObjMeshManager newManager(DebugConfigStore debugStore) {
        return new MeshManagerImpl(Bootstrap::resourceManager, debugStore);
    }

    /** 游戏根目录下的 {@code config}；拿不到 Minecraft 实例时退回当前工作目录。 */
    public static Path configDir() {
        Minecraft mc = instance();
        if (mc != null && mc.gameDirectory != null) {
            return mc.gameDirectory.toPath().resolve("config");
        }
        return Path.of("config");
    }

    @Nullable
    public static Minecraft instance() {
        try {
            return Minecraft.getInstance();
        } catch (RuntimeException | Error e) {
            // 客户端尚未启动（例如服务端侧误用）
            return null;
        }
    }

    @Nullable
    public static net.minecraft.server.packs.resources.ResourceManager resourceManager() {
        Minecraft mc = instance();
        return mc == null ? null : mc.getResourceManager();
    }

    /**
     * 原版纹理管理器。只在客户端已就绪时非空；注册 / 释放纹理必须在渲染线程调用
     * （{@code AbstractTexture#release()} 内部会自行 {@code recordRenderCall} 兜底）。
     */
    @Nullable
    public static net.minecraft.client.renderer.texture.TextureManager textureManager() {
        Minecraft mc = instance();
        return mc == null ? null : mc.getTextureManager();
    }
}
