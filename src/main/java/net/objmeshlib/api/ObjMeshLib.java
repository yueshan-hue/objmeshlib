package net.objmeshlib.api;

import net.minecraft.resources.ResourceLocation;
import net.objmeshlib.api.anim.AnimationResource;
import net.objmeshlib.api.debug.DebugConfigStore;
import net.objmeshlib.api.load.IModelParser;
import net.objmeshlib.api.load.IModelProvider;
import net.objmeshlib.api.render.ObjItemRenderHelper;
import net.objmeshlib.api.render.ObjMeshRenderer;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.fml.loading.FMLEnvironment;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;

/**
 * 库的统一入口（facade）。使用方只需要认这一个类：
 *
 * <pre>{@code
 * // 1) 模组初始化（客户端侧）里注册自己的模型 id —— 库自身不带任何模型
 * // id 就是资源包里的真实路径（assets/yourmod/ 之后那段），必须带扩展名，库不补前后缀：
 * ObjMeshLib.register(ResourceLocation.fromNamespaceAndPath("yourmod", "models/block/foo.obj"));
 * ObjMeshLib.register(ResourceLocation.fromNamespaceAndPath("yourmod", "models/block/bar.json")); // 原版 elements
 *
 * // 2) 渲染时取一个实例（可长期持有，每个物品/方块实体一份）
 * ObjInstance instance = ObjMeshLib.instance(OBJ_RL, ANIM_RL);
 * instance.play("fire");
 * instance.update(deltaSeconds);
 * instance.render(poseStack, bufferSource, light, OverlayTexture.NO_OVERLAY);
 * }</pre>
 *
 * <h2>包边界与定位</h2>
 * {@code net.objmeshlib.api} 及其子包是对外契约：类名、方法签名、语义保持兼容。
 * {@code net.objmeshlib.internal} 是实现细节（{@code @ApiStatus.Internal}），
 * 使用方不应引用。本库是纯前置库：不含示例模型、不注册任何方块 / 物品、
 * 不替使用方自动挂渲染；所有注册都发生在调用方自己的初始化代码里。
 *
 * <h2>侧（side）约定</h2>
 * {@code register} 系列是侧安全的：只把 id / 选项 / 解析器记进并发安全的待发注册表，
 * 不做 IO、不触碰任何客户端类，服务端调用安全（数据留着，渲染侧永不消费）。
 * 真正的管理器只在逻辑客户端惰性创建（首帧资源重载之前），由本库的
 * {@code internal.client.ClientBootstrap} 挂进原版资源重载流水线；
 * 专用服务端上 {@link #meshes()} 返回一个只记一次 warn 的 no-op 实例，
 * 且整个启动过程不会加载任何客户端类。
 */
public final class ObjMeshLib {
    /** 模组 modid，也是本库自带工具资源（白色占位纹理、内嵌贴图合成 id）的命名空间。 */
    public static final String MOD_ID = "objmeshlib";

    private static final Object LOCK = new Object();
    /** 已装配的管理器（仅客户端会装配；测试可用 {@link #install} 注入替身）。 */
    @Nullable
    private static volatile ObjMeshManager installed;
    @Nullable
    private static volatile DebugConfigStore debugStore;

    /** 待发注册（管理器创建前的登记；创建时整体重放，之后 register 直接透传）。 */
    private static final List<Runnable> PENDING = new ArrayList<>();

    private ObjMeshLib() {
    }

    // ------------------------------------------------------------------
    // 注册入口（侧安全，任意线程）
    // ------------------------------------------------------------------

    /** 注册一个模型 id，格式由解析器链分派，解析选项取解析器的格式默认。 */
    public static void register(ResourceLocation id) {
        forward(m -> m.register(id), () -> {
            ObjMeshManager m = installed;
            if (m != null) {
                m.register(id);
            } else {
                PENDING.add(() -> meshes().register(id));
            }
        });
    }

    /**
     * 注册一个模型 id 并锁定解析选项。
     *
     * @param options {@code null} 表示由选中的解析器给出格式默认
     */
    public static void register(ResourceLocation id, @Nullable ObjParseOptions options) {
        forward(m -> m.register(id, options), () -> {
            ObjMeshManager m = installed;
            if (m != null) {
                m.register(id, options);
            } else {
                PENDING.add(() -> meshes().register(id, options));
            }
        });
    }

    /** 注册一个程序化模型（每次重载现场产出网格），不走文件格式分派。 */
    public static void register(ResourceLocation id, IModelProvider provider) {
        forward(m -> m.register(id, provider), () -> {
            ObjMeshManager m = installed;
            if (m != null) {
                m.register(id, provider);
            } else {
                PENDING.add(() -> meshes().register(id, provider));
            }
        });
    }

    /** 注册一个骨骼动画 JSON id。 */
    public static void registerAnimation(ResourceLocation id) {
        forward(m -> m.registerAnimation(id), () -> {
            ObjMeshManager m = installed;
            if (m != null) {
                m.registerAnimation(id);
            } else {
                PENDING.add(() -> meshes().registerAnimation(id));
            }
        });
    }

    /**
     * 注册一个动画并指明提供骨架的配对几何（GeckoLib 的 {@code *.animation.json} + {@code *.geo.json}）。
     *
     * @param modelId 配对几何 id；{@code null} 表示动画文件自带骨架
     */
    public static void registerAnimation(ResourceLocation id, @Nullable ResourceLocation modelId) {
        forward(m -> m.registerAnimation(id, modelId), () -> {
            ObjMeshManager m = installed;
            if (m != null) {
                m.registerAnimation(id, modelId);
            } else {
                PENDING.add(() -> meshes().registerAnimation(id, modelId));
            }
        });
    }

    /**
     * 登记一份代码构建的动画资源（无对应 JSON 文件亦可）。
     * 资源重载后仍保留；传 {@code null} 删除。
     */
    public static void putAnimation(ResourceLocation id, @Nullable AnimationResource resource) {
        forward(m -> m.putAnimation(id, resource), () -> {
            ObjMeshManager m = installed;
            if (m != null) {
                m.putAnimation(id, resource);
            } else {
                PENDING.add(() -> meshes().putAnimation(id, resource));
            }
        });
    }

    /** 追加一个自定义格式解析器（见 {@link IModelParser}）。 */
    public static void registerParser(IModelParser parser) {
        forward(m -> m.registerParser(parser), () -> {
            ObjMeshManager m = installed;
            if (m != null) {
                m.registerParser(parser);
            } else {
                PENDING.add(() -> meshes().registerParser(parser));
            }
        });
    }

    /** 先透传到已装配的管理器；未装配则记入待发队列（侧安全，不会触发管理器创建）。 */
    private static void forward(java.util.function.Consumer<ObjMeshManager> onManager, Runnable pending) {
        ObjMeshManager manager = installed;
        if (manager == null) {
            synchronized (LOCK) {
                if (installed == null) {
                    PENDING.add(pending);
                    return;
                }
            }
            onManager.accept(installed);
            return;
        }
        onManager.accept(manager);
    }

    // ------------------------------------------------------------------
    // 运行期
    // ------------------------------------------------------------------

    /**
     * 网格 / 动画管理器。逻辑客户端：惰性创建真实现并把待发注册重放进去；
     * 专用服务端：返回 no-op 实例（只 warn 一次），不会加载任何客户端类。
     */
    public static ObjMeshManager meshes() {
        ObjMeshManager manager = installed;
        if (manager != null) {
            return manager;
        }
        if (FMLEnvironment.dist != Dist.CLIENT) {
            return net.objmeshlib.internal.ServerNoopMeshManager.INSTANCE;
        }
        synchronized (LOCK) {
            if (installed == null) {
                installed = net.objmeshlib.internal.client.ClientBootstrap.createManager();
                replayPending();
            }
            return installed;
        }
    }

    /** 是否已装配真管理器（客户端且已创建，或测试注入）。 */
    public static boolean isInstalled() {
        return installed != null;
    }

    /**
     * 测试 / 特殊装配注入替身管理器；注入时同样重放待发注册。
     *
     * @deprecated 正常使用方只需要 {@code register} + {@code meshes()}；
     *             {@code store} 参数已不再需要（调试存储由 {@link #debug()} 自取）。
     */
    @Deprecated
    public static void install(ObjMeshManager manager, @Nullable DebugConfigStore store) {
        synchronized (LOCK) {
            installed = manager;
            if (store != null) {
                debugStore = store;
            }
            replayPending();
        }
        if (manager instanceof ObjMeshRenderer.GpuBuffers buffers) {
            ObjMeshRenderer.installGpuBuffers(buffers);
        }
    }

    /** 内部装配：客户端引导创建真管理器时调用。 */
    @org.jetbrains.annotations.ApiStatus.Internal
    public static void installClient(ObjMeshManager manager) {
        synchronized (LOCK) {
            installed = manager;
            replayPending();
        }
    }

    /** 把管理器创建前登记的 id / provider / 解析器按原顺序重放（须在 LOCK 内调用）。 */
    private static void replayPending() {
        ObjMeshManager manager = installed;
        if (manager == null || PENDING.isEmpty()) {
            return;
        }
        List<Runnable> snapshot = new ArrayList<>(PENDING);
        PENDING.clear();
        for (Runnable r : snapshot) {
            r.run();
        }
        // 管理器可能在重放前已挂好重载监听，这里整体失效一次，保证新登记项立刻参与解析
        manager.invalidateAll();
    }

    // ------------------------------------------------------------------
    // 旧 API 兼容层
    // ------------------------------------------------------------------

    /** @deprecated 用 {@link #register(ResourceLocation)}。 */
    @Deprecated
    public static void declare(ResourceLocation id) {
        register(id);
    }

    /** @deprecated 用 {@link #register(ResourceLocation, ObjParseOptions)}。 */
    @Deprecated
    public static void declare(ResourceLocation id, ObjParseOptions options) {
        register(id, options);
    }

    /** @deprecated 用 {@link #registerAnimation(ResourceLocation)}。 */
    @Deprecated
    public static void declareAnimation(ResourceLocation id) {
        registerAnimation(id);
    }

    // ------------------------------------------------------------------
    // 调试存储（可选能力，客户端 UI 对接用）
    // ------------------------------------------------------------------

    /**
     * 已经创建过的调试配置存储；没创建过返回 {@code null}（不会触发懒加载）。
     * 供轮询型代码安全使用。
     */
    @Nullable
    public static DebugConfigStore debugIfPresent() {
        return debugStore;
    }

    /**
     * 立即把调试配置写盘。外部 UI 的「保存」按钮可以直接调这里；
     * 不调用则仅内存生效，重启丢失。
     */
    public static void flushDebugConfig() {
        DebugConfigStore store = debugStore;
        if (store != null) {
            store.save();
        }
    }

    /**
     * 调试变换存储：外部 UI 写这里，渲染器每帧读。
     * 落盘位置是 {@code <config>/objmeshlib_debug_transforms.json}，
     * 需要持久化时自行调用 {@link #flushDebugConfig()}。
     */
    public static DebugConfigStore debug() {
        DebugConfigStore store = debugStore;
        if (store != null) {
            return store;
        }
        synchronized (LOCK) {
            if (debugStore == null) {
                debugStore = new DebugConfigStore(net.objmeshlib.internal.Bootstrap.configDir());
            }
            return debugStore;
        }
    }

    // ------------------------------------------------------------------
    // 渲染 / 实例入口
    // ------------------------------------------------------------------

    /** {@code "mymod:path/with/slash"} → {@link ResourceLocation}（仅解析完整 id，不做隐式补全）。 */
    public static ResourceLocation id(String fullId) {
        return ResourceLocation.parse(fullId);
    }

    /** 公开的自带工具资源 id（{@code objmeshlib:...}），仅供库内部机制使用：
     * 白色占位纹理、内嵌贴图合成 id；使用方不应借此拼自己的模型路径。 */
    public static ResourceLocation owned(String path) {
        return ResourceLocation.fromNamespaceAndPath(MOD_ID, path);
    }

    /** 网格渲染器（底层绘制入口）。 */
    public static ObjMeshRenderer renderer() {
        return ObjMeshRenderer.INSTANCE;
    }

    /** 物品渲染辅助（display 变换叠加）。 */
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
}
