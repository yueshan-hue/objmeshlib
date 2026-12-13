package net.objmeshlib.internal.client;

import net.minecraft.server.packs.resources.PreparableReloadListener;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.loading.FMLEnvironment;
import net.neoforged.neoforge.client.event.RegisterClientReloadListenersEvent;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.RegisterCommandsEvent;
import net.objmeshlib.api.ObjMeshLib;
import net.objmeshlib.api.ObjMeshManager;
import net.objmeshlib.internal.client.attach.AttachmentClient;
import net.objmeshlib.internal.client.preview.ModelPreview;
import net.objmeshlib.internal.client.preview.PreviewCommands;
import net.objmeshlib.internal.util.ObjLog;

/**
 * 客户端装配（内部实现）：把管理器挂进原版资源重载流水线（需求 2 的「模组资源重载时加载 / 释放 VBO」）。
 *
 * <p>刻意不用 {@code @EventBusSubscriber}：它在 NeoForge 21.1 上已经把 {@code bus()} 与
 * {@code Bus} 枚举标为「待删除」，而本库需要同时挂模组总线（重载监听）与游戏总线（tick 节流），
 * 显式拿到两条总线分别 {@code addListener} 更清楚也更耐久。入口见
 * {@code internal.ObjMeshLibMod} 的构造函数注入。
 *
 * <p>{@code RegisterClientReloadListenersEvent} 在 {@code Minecraft} 构造期间触发，
 * 而 {@code Minecraft.instance = this} 的赋值更早，因此此刻 {@code ObjMeshLib.meshes()}
 * 惰性创建时能拿到真实游戏根目录作为 config 落盘位置。
 *
 * <h2>开发期预览通路</h2>
 * 本库对外<b>不</b>提供任何 GUI，但「模型画得对不对」必须进游戏用眼睛判。所以
 * {@code internal.client.preview} 下留了一套只走命令的预览（{@code /objpreview}），
 * 并用 {@link FMLEnvironment#production} 门控：打成发布版后这两个监听根本不会挂上，
 * 命令与世界内渲染对正式使用方完全不存在。
 */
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
        NeoForge.EVENT_BUS.addListener(DebugConfigAutoSave::onClientTick);
        AttachmentClient.register(modBus);
        registerPreview();
        ObjLog.info("客户端监听已挂载：资源重载 + 调试配置节流落盘 + 挂点通路");
    }

    /** 只在开发环境挂 {@code /objpreview}：命令 + 世界内渲染时机。 */
    private static void registerPreview() {
        if (FMLEnvironment.production) {
            ObjLog.debug("生产环境：不挂载模型预览通路");
            return;
        }
        NeoForge.EVENT_BUS.addListener((RegisterCommandsEvent event) ->
                PreviewCommands.register(event.getDispatcher()));
        NeoForge.EVENT_BUS.addListener(ModelPreview.INSTANCE::onRenderLevel);
        ObjLog.info("开发环境：已挂载 /objpreview 世界内预览（help 看用法）");
    }

    private static void onRegisterReloadListeners(RegisterClientReloadListenersEvent event) {
        ObjMeshManager manager = ObjMeshLib.meshes();
        if (manager instanceof PreparableReloadListener listener) {
            event.registerReloadListener(listener);
            ObjLog.info("已注册资源重载监听器：准备阶段解析 OBJ/动画，应用阶段上传 VBO");
        } else {
            // 使用方通过 ObjMeshLib.install(...) 换上了自定义实现，且它不监听重载 —— 只提示不报错
            ObjLog.warn("管理器 {} 不是 PreparableReloadListener，资源重载时不会自动刷新", manager.getClass());
        }
        // 挂点表引用的网格要赶在第一趟重载前登记，否则进世界时还是空的
        AttachmentClient.declareAssets(manager);
    }
}
