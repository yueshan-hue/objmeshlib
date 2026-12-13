package net.objmeshlib.api;

import net.minecraft.resources.ResourceLocation;
import net.objmeshlib.api.attach.ObjAttachmentStore;
import net.objmeshlib.api.debug.DebugConfigStore;
import net.objmeshlib.api.render.ObjItemRenderHelper;
import net.objmeshlib.api.render.ObjMeshRenderer;
import org.jetbrains.annotations.Nullable;

import java.nio.file.Path;

/**
 * 库的统一入口（facade）。使用方只需要认这一个类：
 *
 * <pre>{@code
 * // 1) 模组初始化（客户端）里声明要预加载的资源
 * ObjMeshLib.meshes().declare( ResourceLocation.fromNamespaceAndPath("mymod", "models/item/cannon.obj"),
 *         ObjParseOptions.presetBlockbench());
 *
 * // 2) 渲染时取一个实例（可长期持有，每个物品/实体一份）
 * ObjInstance instance = ObjMeshLib.instance(OBJ_RL, ANIM_RL);
 * instance.play("fire");
 * instance.update(deltaSeconds);
 * instance.render(poseStack, bufferSource, light, OverlayTexture.NO_OVERLAY);
 * }</pre>
 *
 * <h2>包边界</h2>
 * {@code net.objmeshlib.api} 及其子包是对外契约：类名、方法签名、语义都会保持兼容。
 * {@code net.objmeshlib.internal} 是实现细节，随时可变，使用方不应引用（本库自己的
 * {@code internal} 代码除外）。
 *
 * <p>装配：{@link #meshes()} 首次被调用时惰性造出全局唯一管理器（依赖 {@code Minecraft}
 * 实例才可拿到 {@code ResourceManager}）。本库自己的 {@code ClientBootstrap} 会在
 * {@code RegisterClientReloadListenersEvent} 里把它注册为重载监听器，因此作为 mod 使用时
 * 天然跟随资源重载；在没有任何 NeoForge 事件的环境里（单元测试）它仍然可以懒加载，
 * 但需要自己调 {@code invalidateAll()} 才能重读改过的资源。
 */
public final class ObjMeshLib {
    /** 模组 modid，也是本库自带资源（如白色占位纹理）的命名空间。 */
    public static final String MOD_ID = "objmeshlib";

    private static final Object LOCK = new Object();
    @Nullable
    private static volatile ObjMeshManager meshes;
    @Nullable
    private static volatile DebugConfigStore debugStore;
    @Nullable
    private static volatile ObjAttachmentStore attachments;

    private ObjMeshLib() {
    }

    /** 内部装配用：注册真正的管理器实现。 */
    public static void install(ObjMeshManager manager, DebugConfigStore store) {
        synchronized (LOCK) {
            meshes = manager;
            debugStore = store;
        }
        // 管理器同时是显存句柄提供者，把它接管给渲染器（覆盖兼容惰性创建的独立实例）
        if (manager instanceof ObjMeshRenderer.GpuBuffers buffers) {
            ObjMeshRenderer.installGpuBuffers(buffers);
        }
    }

    /** 是否已由模组完成装配（装配后才会跟随原版资源重载）。 */
    public static boolean isInstalled() {
        return meshes != null;
    }

    /** 网格 / 动画管理器（需求 2 的外部接口）。 */
    public static ObjMeshManager meshes() {
        ObjMeshManager manager = meshes;
        if (manager != null) {
            return manager;
        }
        synchronized (LOCK) {
            if (meshes == null) {
                DebugConfigStore store = debugStore == null ? debugStore = new DebugConfigStore(defaultConfigDir()) : debugStore;
                meshes = net.objmeshlib.internal.Bootstrap.newManager(store);
            }
            return meshes;
        }
    }

    /**
     * 已经创建过的调试配置存储；没创建过返回 {@code null}（不会触发懒加载）。
     * 供轮询型代码（例如内部节流落盘）安全使用。
     */
    @Nullable
    public static DebugConfigStore debugIfPresent() {
        return debugStore;
    }

    /**
     * 立即把调试配置写盘。外部 UI 的「保存」按钮可以直接调这里，
     * 否则改动会由内部的 tick 节流自动落盘。
     */
    public static void flushDebugConfig() {
        DebugConfigStore store = debugStore;
        if (store != null) {
            store.save();
        }
    }

    /**
     * 调试配置存储（需求 5）：外部 UI 写这里，渲染器每帧读。
     * 落盘位置是 {@code <游戏根目录>/config/objmeshlib_debug_transforms.json}。
     */
    public static DebugConfigStore debug() {
        DebugConfigStore store = debugStore;
        if (store != null) {
            return store;
        }
        // 走 meshes() 是为了让「先拿 store 再拿 manager」与「反过来」两种顺序共用同一份
        meshes();
        synchronized (LOCK) {
            if (debugStore == null) {
                debugStore = new DebugConfigStore(defaultConfigDir());
            }
            return debugStore;
        }
    }

    /**
     * 武器 / 护甲挂点表（对应 {@code config/objmeshlib_attachments.json}）。
     *
     * <p>使用方零 Java 代码：把模型放进资源包、往这张表里写一条规则即可让网格挂到手上或
     * 身体骨骼上；游戏内的挂点编辑器与 {@code /objattach} 命令改的都是这同一份对象。
     */
    public static ObjAttachmentStore attachments() {
        ObjAttachmentStore store = attachments;
        if (store != null) {
            return store;
        }
        synchronized (LOCK) {
            if (attachments == null) {
                attachments = new ObjAttachmentStore(defaultConfigDir());
            }
            return attachments;
        }
    }

    /** 已经创建过的挂点表；没创建过返回 {@code null}（不触发懒加载）。 */
    @Nullable
    public static ObjAttachmentStore attachmentsIfPresent() {
        return attachments;
    }

    /**
     * 挂点表有未落盘的改动时立即写盘。
     * 内部的 tick 节流与本方法共用 {@link ObjAttachmentStore#save()}，重复调用无副作用。
     */
    public static void flushAttachmentsIfDirty() {
        ObjAttachmentStore store = attachments;
        if (store != null && store.isDirty()) {
            store.save();
        }
    }

    /** {@code "mymod:path/with/slash"} → {@link ResourceLocation}。 */
    public static ResourceLocation id(String path) {
        return ResourceLocation.parse(path);
    }

    /** 本库自带资源 id（{@code objmeshlib:...}）。 */
    public static ResourceLocation own(String path) {
        return ResourceLocation.fromNamespaceAndPath(MOD_ID, path);
    }

    /** 网格渲染器（需求 4 的底层部分）。 */
    public static ObjMeshRenderer renderer() {
        return ObjMeshRenderer.INSTANCE;
    }

    /** 物品渲染辅助（需求 4 的 display 变换叠加）。 */
    public static ObjItemRenderHelper itemHelper() {
        return ObjItemRenderHelper.INSTANCE;
    }

    /** 建一个实例；网格若自带内嵌动画（{@code .bbmodel} 的 {@code animations[]}）会自动接管。 */
    public static ObjInstance instance(ResourceLocation mesh) {
        return ObjInstance.of(mesh, null);
    }

    /**
     * 建一个带骨骼动画的实例。
     * {@code animation} 为 {@code null} 或对应文件缺失时，回退到网格自带的内嵌动画。
     */
    public static ObjInstance instance(ResourceLocation mesh, @Nullable ResourceLocation animation) {
        return ObjInstance.of(mesh, animation);
    }

    /** 建实例并立即播放某个动画。 */
    public static ObjInstance instance(ResourceLocation mesh, @Nullable ResourceLocation animation, @Nullable String clip) {
        ObjInstance instance = ObjInstance.of(mesh, animation);
        if (clip != null) {
            instance.play(clip);
        }
        return instance;
    }

    private static Path defaultConfigDir() {
        return net.objmeshlib.internal.Bootstrap.configDir();
    }
}
