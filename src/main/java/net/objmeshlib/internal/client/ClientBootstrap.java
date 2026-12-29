package net.objmeshlib.internal.client;

import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.TextureManager;
import net.minecraft.server.packs.resources.PreparableReloadListener;
import net.minecraft.server.packs.resources.ResourceManager;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.loading.FMLEnvironment;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RegisterClientReloadListenersEvent;
import net.neoforged.neoforge.client.event.RegisterKeyMappingsEvent;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.RegisterCommandsEvent;
import net.objmeshlib.api.ObjMeshLib;
import net.objmeshlib.api.ObjMeshManager;
import net.objmeshlib.internal.MeshManagerImpl;
import net.objmeshlib.internal.client.preview.ModelPreview;
import net.objmeshlib.internal.client.preview.PreviewCommands;
import net.objmeshlib.internal.client.preview.PreviewScreenBinding;
import net.objmeshlib.internal.client.preview.PreviewWebServer;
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
 * 本装配不注册任何模型 id、不接管任何物品 / 方块渲染、不加玩法 GUI ——
 * 那些全部由使用方在自己的 mod 里调 {@code ObjMeshLib.register} 等入口完成。
 * 例外 1：开发环境挂 {@code /objpreview} 世界内预览聊天命令（生产包不注册）。
 * 例外 2：dev 与生产包均挂模型预览操控界面（{@code O} 键游戏内 Screen + 本机回环网页面板），
 * 仅用于调试已注册模型，不是玩法 GUI；网页服务仅 {@code 127.0.0.1} + 随机令牌，可关闭。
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
        registerPreview(modBus);
        ObjLog.info("客户端监听已挂载：管理器随原版资源重载 解析/烘焙/释放 VBO");
    }

    /**
     * 挂载预览渲染、游戏内 Screen 操控界面（{@code O} 键）与本机回环网页控制面板；
     * {@code /objpreview} 聊天命令只在开发环境注册。
     * Web 服务首次客户端 tick 才启动，请求队列也在同一 tick 事件里排空。
     */
    private static void registerPreview(IEventBus modBus) {
        modBus.addListener(PreviewScreenBinding::register);
        NeoForge.EVENT_BUS.addListener(ModelPreview.INSTANCE::onRenderLevel);
        NeoForge.EVENT_BUS.addListener(PreviewScreenBinding::onTick);
        NeoForge.EVENT_BUS.addListener(PreviewWebServer.INSTANCE::onTick);
        if (!FMLEnvironment.production) {
            NeoForge.EVENT_BUS.addListener((RegisterCommandsEvent event) ->
                    PreviewCommands.register(event.getDispatcher()));
            ObjLog.info("开发环境：已挂载 /objpreview、O 键游戏内操控界面与本机网页控制面板（help 看用法）");
        } else {
            ObjLog.debug("生产环境：不注册 /objpreview 聊天命令，仅挂 O 键操控界面与本机回环网页控制面板");
        }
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
