package net.objmeshlib.api;

import net.minecraft.resources.ResourceLocation;
import net.objmeshlib.api.anim.AnimationResource;
import net.objmeshlib.api.load.IModelParser;
import net.objmeshlib.api.load.IModelProvider;
import net.objmeshlib.api.mesh.ObjGeometry;
import org.jetbrains.annotations.Nullable;

import java.util.Collection;
import java.util.Set;

/**
 * 网格 / 动画资源的注册与缓存入口（需求 2「资源管理器」）。
 *
 * <p>通过 {@link ObjMeshLib#register} 系列静态入口注册（推荐，任何时刻任何侧可调），
 * 或直接对 {@link ObjMeshLib#meshes()} 返回的实例调用同名方法。实现类在
 * {@code net.objmeshlib.internal} 包内，使用方只面向本接口编程。
 *
 * <h2>标识约定（零隐式拼接）</h2>
 * 所有 {@code id} 就是资源包里的真实路径：{@code yourmod:models/block/foo.obj}
 * 读取 {@code assets/yourmod/models/block/foo.obj}。库不会补前缀、不会猜后缀，
 * 也不做字符串拼接；{@code id} 必须带扩展名，否则没有解析器会认领它
 * （归入 {@link #failedMeshes()} 并记 warn，不影响其它资源）。
 *
 * <h2>调用方注册模式</h2>
 * 本库自身不注册任何模型 / 方块 / 物品，也不扫描使用方的命名空间；
 * 所有 id 都由调用方在自己的客户端初始化里显式 {@code register}。
 * 格式分派完全由 {@link IModelParser} 链完成（见 {@link #registerParser}），
 * 动画侧同样由格式链分派（见内部 {@code anim.AnimationFormat}），
 * 核心管线里没有按文件名分支的逻辑。
 *
 * <h2>生命周期</h2>
 * <ol>
 *     <li><b>注册期</b>（模组构造 / 重载监听注册之前，主线程）：
 *         {@link #register}/{@link #registerAnimation} 只记录 id 与选项，不做 IO。</li>
 *     <li><b>准备阶段</b>（原版重载的 worker 线程）：按解析器链解析出不可变
 *         {@link ObjGeometry}；此时<b>不碰 GL</b>。</li>
 *     <li><b>应用阶段</b>（渲染线程）：把上一阶段的网格上传为 VBO，并释放上一代的 VBO。</li>
 *     <li><b>运行期</b>：{@link #geometry(ResourceLocation)} 直接命中缓存；
 *         未注册的资源按需懒加载（首次调用会同步解析，因此建议在注册期就登记）。</li>
 * </ol>
 *
 * <h2>失败处理</h2>
 * id 不存在、文件缺失、解析失败时：<b>绝不抛异常</b>。该键进入 {@link #failedMeshes()}
 * 并记一条 warn；{@link #geometry(ResourceLocation)} 返回 {@code null}，
 * {@link #geometryOrEmpty(ResourceLocation)} 返回 {@link ObjGeometry#missing} 占位
 * （渲染侧安静地什么都不画）。资源重载后失败集合同样重建，文件补回来即自动恢复。
 */
public interface ObjMeshManager {
    // ------------------------------------------------------------------
    // 注册期
    // ------------------------------------------------------------------

    /**
     * 注册一个模型 id：解析器链按 {@link IModelParser#supports} + priority 分派，
     * 解析选项取该解析器的 {@link IModelParser#defaults()}。
     */
    void register(ResourceLocation id);

    /**
     * 注册一个模型 id 并锁定解析选项（同一 id 重复注册以最后一次为准）。
     *
     * @param options {@code null} 表示「未指定」，由选中的解析器给出格式默认
     */
    void register(ResourceLocation id, @Nullable ObjParseOptions options);

    /**
     * 注册一个程序化模型（{@link IModelProvider}）：跳过解析器链，每次重载调用
     * provider 现场产出网格。同一 id 上 provider 优先于文件分派。
     */
    void register(ResourceLocation id, IModelProvider provider);

    /** 注册一个自带骨架的动画 JSON（本库自定义格式）。 */
    void registerAnimation(ResourceLocation animationJson);

    /**
     * 登记一份已在内存中的动画资源（代码构建，不必有对应 JSON 文件）。
     * 之后 {@link #animation(ResourceLocation)} 与 {@link net.objmeshlib.api.ObjInstance}
     * 的 animationLocation 都能命中它；资源重载后仍保留。
     * 传 {@code null} 删除该 id 的运行时登记。
     */
    void putAnimation(ResourceLocation id, @Nullable AnimationResource resource);

    /**
     * 注册一个动画并指明提供骨架的配对几何。
     *
     * <p>GeckoLib / Bedrock 的 {@code *.animation.json} 只写关键帧，骨骼在 {@code .geo.json}
     * 的 {@code bones[]} 里，因此这类文件必须配对；库不做「按同名猜几何」的隐式推导。
     * 配对时若 {@code modelId} 尚未注册，会顺带按该格式的默认选项登记它。
     *
     * @param modelId 配对几何的 id；{@code null} 表示动画文件自带骨架
     */
    default void registerAnimation(ResourceLocation animationJson, @Nullable ResourceLocation modelId) {
        registerAnimation(animationJson);
    }

    /**
     * 追加一个格式解析器（{@link IModelParser#priority()} 决定与内置解析器的先后）。
     * 新增文件格式只需实现接口并在这里登记，不改库核心。
     */
    void registerParser(IModelParser parser);

    /**
     * 扫描 {@code directory} 目录（{@code assets/<ns>/} 下的相对路径）并逐个
     * {@link #register(ResourceLocation)}。只认领 {@link IModelParser#supports} 命中
     * 且 {@link IModelParser#bulkDiscoverable()} 为真的格式；后缀有歧义的原版
     * Java model {@code .json} 需要逐个显式注册。
     *
     * @param directory 目录 id，例如 {@code yourmod:models/block}；不含前导 / 尾随斜杠
     * @return 本次新增注册的数量
     */
    int discover(ResourceLocation directory);

    /** 已注册的模型 id 集合（只读）。 */
    Set<ResourceLocation> registeredMeshes();

    /** 已注册的动画 id 集合（只读）。 */
    Set<ResourceLocation> registeredAnimations();

    // ------------------------------------------------------------------
    // 旧 API 兼容层（请使用上方 register / registered*）
    // ------------------------------------------------------------------

    /** @deprecated 用 {@link #register(ResourceLocation)}。 */
    @Deprecated
    default void declare(ResourceLocation obj) {
        register(obj);
    }

    /** @deprecated 用 {@link #register(ResourceLocation, ObjParseOptions)}。 */
    @Deprecated
    default void declare(ResourceLocation obj, ObjParseOptions options) {
        register(obj, options);
    }

    /** @deprecated 用 {@link #registerAnimation(ResourceLocation)}。 */
    @Deprecated
    default void declareAnimation(ResourceLocation animationJson) {
        registerAnimation(animationJson);
    }

    /** @deprecated 用 {@link #discover(ResourceLocation)}，标识参数必须是 {@link ResourceLocation}。 */
    @Deprecated
    default int discoverMeshes(String namespace, String directory) {
        return discover(ResourceLocation.fromNamespaceAndPath(namespace, directory));
    }

    /** @deprecated 用 {@link #discoverAnimations(ResourceLocation)}。 */
    @Deprecated
    default int discoverAnimations(String namespace, String directory) {
        return discoverAnimations(ResourceLocation.fromNamespaceAndPath(namespace, directory));
    }

    /**
     * 扫描目录下的 {@code .json} 动画文件并逐个 {@link #registerAnimation}。
     * GeckoLib 的 {@code *.animation.json} 也会被扫到，但批量扫描无法得知配对关系，
     * 它们仍需使用方显式 {@link #registerAnimation(ResourceLocation, ResourceLocation)}。
     */
    int discoverAnimations(ResourceLocation directory);

    /** @deprecated 用 {@link #registeredMeshes()}。 */
    @Deprecated
    default Set<ResourceLocation> declaredMeshes() {
        return registeredMeshes();
    }

    /** @deprecated 用 {@link #registeredAnimations()}。 */
    @Deprecated
    default Set<ResourceLocation> declaredAnimations() {
        return registeredAnimations();
    }

    // ------------------------------------------------------------------
    // 运行期读取
    // ------------------------------------------------------------------

    /**
     * 取网格：命中缓存直接返回；未缓存则当场解析（可能触发文件读取）。
     *
     * @return 解析失败或文件不存在时返回 {@code null}（missing model，已记 warn）
     */
    @Nullable
    ObjGeometry geometry(ResourceLocation obj);

    /** 与 {@link #geometry} 相同，但失败时返回 {@link ObjGeometry#missing} 占位而不是 {@code null}。 */
    ObjGeometry geometryOrEmpty(ResourceLocation obj);

    /** 取动画资源；不存在或解析失败返回 {@code null}。 */
    @Nullable
    AnimationResource animation(ResourceLocation animationJson);

    /** 查询某个模型当前生效的解析选项；未注册或「未指定」返回 {@code null}。 */
    @Nullable
    ObjParseOptions optionsOf(ResourceLocation obj);

    /** 已成功加载的网格（只读快照）。 */
    Collection<ObjGeometry> loadedMeshes();

    /** 已成功加载的动画（只读快照）。 */
    Collection<AnimationResource> loadedAnimations();

    /** 解析失败 / 文件缺失的资源，供使用方在日志 / 调试面板里提示。 */
    Set<ResourceLocation> failedMeshes();

    /** 缓存里是否已有该网格（不会触发解析）。 */
    boolean isLoaded(ResourceLocation obj);

    /**
     * 快照代数：每次资源重载（或 {@link #invalidateAll()}）+1。
     *
     * <p>使用方可以用它做自己的派生缓存键：代数变了，旧引用一律作废。
     * 默认实现返回常量，适用于不做重载换代的管理器替身。
     */
    default long generation() {
        return 0L;
    }

    // ------------------------------------------------------------------
    // GPU 缓存与失效
    // ------------------------------------------------------------------

    /**
     * 是否把网格常驻为 VBO（默认开启）。
     * 关闭后 {@code net.objmeshlib.api.render.ObjMeshRenderer} 一律走 CPU 提交，
     * 兼容需要每帧改顶点的使用方。
     */
    void setGpuCacheEnabled(boolean enabled);

    boolean isGpuCacheEnabled();

    /** 清空网格 + 动画缓存并释放全部 VBO；下一次访问时重新解析。 */
    void invalidateAll();

    /** 只释放 VBO，不丢解析结果（GL 上下文丢失 / 需要重传时）。 */
    void invalidateBuffers();

    /** 当前驻留显存的网格数。 */
    int uploadedMeshCount();

    /** 当前驻留显存的三角形总数。 */
    long uploadedTriangles();

    /** 当前驻留显存的顶点字节数估算值。 */
    long uploadedBytes();
}
