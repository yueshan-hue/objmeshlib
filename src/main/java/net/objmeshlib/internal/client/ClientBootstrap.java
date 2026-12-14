package net.objmeshlib.internal.client;

import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.TextureManager;
import net.minecraft.server.packs.resources.PreparableReloadListener;
import net.minecraft.server.packs.resources.ResourceManager;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.client.event.RegisterClientReloadListenersEvent;
import net.objmeshlib.api.ObjMeshLib;
import net.objmeshlib.api.ObjMeshManager;
import net.objmeshlib.internal.MeshManagerImpl;
import net.objmeshlib.internal.util.ObjLog;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.Nullable;

/**
 * 客户端装配（内部实现）：创建真管理器并挂进原版资源重载流水线。
 *
 * <p>刻意不用 {@code @EventBusSubscriber}：它在 NeoForge 21.1 上已把 {@code bus()}
 * 与 {@code Bus} 枚举标为「待删除」，本库显式拿到模组总线 {@code addListener}。
 * 入口见 {@code internal.ObjMeshLibMod} 的构造函数注入（仅 {@code Dist.CLIENT} 触达本类）。
 *
 * <p>本类是全库唯一引用 {@code net.minecraft.client.*} 静态入口的地方：
 * {@link #createManager()} 返回的管理器通过 {@code Supplier} 现场取
 * {@code ResourceManager} / {@code TextureManager}，因此换资源包、重载都拿不到陈旧引用。
 *
 * <p>{@code RegisterClientReloadListenersEvent} 在 {@code Minecraft} 构造期间触发，
 * 而 {@code Minecraft.instance = this} 的赋值更早，因此此刻创建管理器是安全的。
 *
 * <h2>库不做的事</h2>
 * 本装配不注册任何模型 id、不接管任何物品 / 方块渲染、不加命令与 GUI ——
 * 那些全部由使用方在自己的 mod 里调 {@code ObjMeshLib.register} 等入口完成。
 */
@ApiStatus.Internal
public final class ClientBootstrap {
    private static boolean registered;

    private ClientBootstrap() {
    }

    /** 幂等：即便被重复调用也只挂一次监听（重复挂载会导致同一个管理器被注册两遍）。 */
    public static synchronized void register(IEventBus modBus) {
        if (registered) {
            return;
        }
        registered = true;
        modBus.addListener(ClientBootstrap::onRegisterReloadListeners);
        ObjLog.info("客户端监听已挂载：管理器随原版资源重载 解析/烘焙/释放 VBO");
    }

    /** 造真管理器；{@code ResourceManager} 每次现场取，换资源包 / 重载都不会拿到陈旧引用。 */
    public static ObjMeshManager createManager() {
        MeshManagerImpl manager = new MeshManagerImpl(
                ClientBootstrap::resourceManager, ClientBootstrap::textureManager);
        ObjMeshLib.installClient(manager);
        return manager;
    }

    @Nullable
    private static ResourceManager resourceManager() {
        Minecraft mc = Minecraft.getInstance();
        return mc == null ? null : mc.getResourceManager();
    }

    /**
     * 原版纹理管理器。只在客户端已就绪时非空；注册 / 释放纹理必须在渲染线程调用
     * （{@code AbstractTexture#release()} 内部会自行 {@code recordRenderCall} 兜底）。
     */
    @Nullable
    private static TextureManager textureManager() {
        Minecraft mc = Minecraft.getInstance();
        return mc == null ? null : mc.getTextureManager();
    }

    private static void onRegisterReloadListeners(RegisterClientReloadListenersEvent event) {
        ObjMeshManager manager = ObjMeshLib.meshes();
        if (manager instanceof PreparableReloadListener listener) {
            event.registerReloadListener(listener);
            ObjLog.info("已注册资源重载监听器：准备阶段解析已注册模型/动画，应用阶段上传 VBO");
        } else {
            // 使用方通过 ObjMeshLib.install(...) 换上了自定义实现，且它不监听重载 —— 只提示不报错
            ObjLog.warn("管理器 {} 不是 PreparableReloadListener，资源重载时不会自动刷新", manager.getClass());
        }
    }
}
