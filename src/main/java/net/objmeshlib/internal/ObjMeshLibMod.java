package net.objmeshlib.internal;

import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.common.Mod;
import net.objmeshlib.api.ObjMeshLib;
import net.objmeshlib.internal.client.ClientBootstrap;
import net.objmeshlib.internal.util.ObjLog;
import org.jetbrains.annotations.ApiStatus;

/**
 * 模组入口（内部实现，使用方不需要引用）。
 *
 * <p>职责只有一件：在客户端把 {@code net.objmeshlib.api.ObjMeshLib#meshes()} 返回的管理器
 * 挂进原版资源重载流水线。具体注册在 {@link ClientBootstrap#register(IEventBus)} 里做。
 *
 * <p>本库刻意<b>不</b>在构造期创建管理器、读配置目录或触碰 GL：
 * <ul>
 *     <li>{@code ObjMeshLib.meshes()} 是惰性的，因此服务端、单元测试、
 *         以及「使用方在自己 {@code @Mod} 构造之前就调用 API」都不会踩到初始化顺序问题；</li>
 *     <li>构造函数使用 FML 支持的注入类型（{@link IEventBus} 与 {@link Dist}），
 *         靠 {@code dist} 分支保证服务端根本不会加载客户端类。</li>
 * </ul>
 *
 * <p>另外这个类的存在本身是必需的：{@code META-INF/neoforge.mods.toml} 用了
 * {@code modLoader="javafml"}，加载器要扫到一个带 {@code @Mod} 注解的入口类才会接纳本模组。
 */
@Mod(ObjMeshLib.MOD_ID)
@ApiStatus.Internal
public final class ObjMeshLibMod {
    /**
     * @param modBus 本模组的事件总线（{@code RegisterClientReloadListenersEvent} 等在此触发）
     * @param dist   物理侧；服务端为 {@link Dist#DEDICATED_SERVER}
     */
    public ObjMeshLibMod(IEventBus modBus, Dist dist) {
        ObjLog.info("ObjMeshLib 已加载（{}）：对外入口 net.objmeshlib.api.ObjMeshLib", dist);
        if (dist == Dist.CLIENT) {
            ClientBootstrap.register(modBus);
        }
    }
}
