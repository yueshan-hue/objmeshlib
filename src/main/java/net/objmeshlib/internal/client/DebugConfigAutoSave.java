package net.objmeshlib.internal.client;

import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.objmeshlib.api.ObjMeshLib;
import net.objmeshlib.api.debug.DebugConfigStore;

/**
 * 调试配置节流落盘（内部实现，需求 5 的持久化部分）。
 *
 * <p>约定：外部 UI 只管改 {@link DebugConfigStore} 里的 {@code DebugTransform} 并调用
 * {@link DebugConfigStore#requestSave()}；真正写文件由本类按固定间隔执行，
 * 避免拖拽滑杆时每帧磁盘 IO。监听挂载由 {@link ClientBootstrap#register} 完成。
 *
 * <p>本类只在 {@code ObjMeshLib.debug()} 已经被调用过之后才会产生任何 IO
 * （用 {@link ObjMeshLib#debugIfPresent()} 而不是 {@link ObjMeshLib#debug()}），
 * 所以「没用调试功能」的场景下完全零开销。
 */
public final class DebugConfigAutoSave {
    /** 最快落盘间隔：2 秒（40 tick）；是否真的写由脏标记决定。 */
    private static final int SAVE_INTERVAL_TICKS = 40;

    private static int cooldown;

    private DebugConfigAutoSave() {
    }

    /** 由 {@code NeoForge.EVENT_BUS.addListener(DebugConfigAutoSave::onClientTick)} 驱动。 */
    static void onClientTick(ClientTickEvent.Post event) {
        if (cooldown > 0) {
            cooldown--;
            return;
        }
        DebugConfigStore store = ObjMeshLib.debugIfPresent();
        if (store == null || !store.isDirty()) {
            return;
        }
        cooldown = SAVE_INTERVAL_TICKS;
        store.save();
    }
}
