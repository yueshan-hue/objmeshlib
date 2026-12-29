package net.objmeshlib.internal;

import com.mojang.blaze3d.systems.RenderSystem;
import net.minecraft.client.renderer.ShaderInstance;
import net.minecraft.client.renderer.texture.TextureManager;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.server.packs.resources.SimplePreparableReloadListener;
import net.minecraft.util.profiling.ProfilerFiller;
import net.objmeshlib.api.ObjMeshManager;
import net.objmeshlib.api.ObjParseOptions;
import net.objmeshlib.api.anim.AnimationResource;
import net.objmeshlib.api.anim.Skeleton;
import net.objmeshlib.api.load.IModelContext;
import net.objmeshlib.api.load.IModelParser;
import net.objmeshlib.api.load.IModelProvider;
import net.objmeshlib.api.load.IModelTextures;
import net.objmeshlib.api.mesh.ObjGeometry;
import net.objmeshlib.api.mesh.ObjMaterialGroup;
import net.objmeshlib.api.render.ObjMeshRenderer;
import net.objmeshlib.api.render.ObjRenderTypes;
import net.objmeshlib.internal.anim.AnimationFormat;
import net.objmeshlib.internal.bb.BbTextureStore;
import net.objmeshlib.internal.block.BlockMeshDeclarationLoader;
import net.objmeshlib.internal.gpu.CachedMeshBuffers;
import net.objmeshlib.internal.gpu.MeshBufferManager;
import net.objmeshlib.internal.load.BuiltinModelParsers;
import net.objmeshlib.internal.util.ObjLog;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.Nullable;
import org.joml.Matrix4f;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Supplier;

/**
 * {@link ObjMeshManager} 的实现（内部实现，逻辑客户端专用类，服务端永不加载），
 * 同时是原版资源重载监听器与显存句柄提供者。
 *
 * <h2>三个身份</h2>
 * <ul>
 *     <li>{@link ObjMeshManager}：使用方面向的唯一管理器契约。</li>
 *     <li>{@link SimplePreparableReloadListener}：注册进
 *         {@code RegisterClientReloadListenersEvent}，随原版重载一起走
 *         prepare（worker 线程解析）→ apply（渲染线程上传）。</li>
 *     <li>{@link ObjMeshRenderer.GpuBuffers}：让渲染 API 不必直接依赖 {@code internal.gpu}。</li>
 * </ul>
 *
 * <h2>格式分派：纯解析器链，零硬编码</h2>
 * 本类不含任何按文件后缀 / 名字分支的逻辑。每个注册 id 先查
 * {@link IModelProvider}（程序化模型优先），否则按 {@link IModelParser#priority()}
 * 降序取第一个 {@code supports} 命中的解析器；内置解析器在
 * {@link BuiltinModelParsers} 组装，新格式由 {@link #registerParser} 追加即可，
 * 本类不需要改动。动画侧同理，由 {@link AnimationFormat} 链分派（见 {@link #pickAnimationFormat}）。
 *
 * <h2>为什么要先攒一代再整体换</h2>
 * prepare 阶段把解析结果与装箱缓冲写进 {@link Snapshot}，只有 apply（渲染线程）才替换
 * 当前数据并释放上一代 VBO。这样重载进行中正在渲染的帧仍然读到完整、一致的旧数据，
 * 不会出现「半份新资源包」；重载后也不存在仍然有效的旧解析结果（验收点：缓存按
 * {@link ResourceLocation} 键、重载即失效重烘焙）。
 *
 * <h2>懒加载与重载的一致性</h2>
 * {@link #geometry(ResourceLocation)} 现场解析到的资源会顺带登记进注册表，
 * 因此下一次重载同样会重新解析它 —— 缓存不会跨资源包版本变脏。
 *
 * <h2>失败处理</h2>
 * id 不存在 / 文件缺失 / 解析失败：记一条 warn、进 {@link #failedMeshes()}、
 * 渲染侧拿 {@code null} 或 {@link ObjGeometry#missing} 占位，绝不抛出异常。
 * 下一次重载会重新尝试（文件补回来即自动恢复）。
 */
@ApiStatus.Internal
public final class MeshManagerImpl extends SimplePreparableReloadListener<MeshManagerImpl.Snapshot>
        implements ObjMeshManager, ObjMeshRenderer.GpuBuffers {
    private final Supplier<ResourceManager> resourceSupplier;
    private final Supplier<TextureManager> textureSupplier;
    private final MeshBufferManager buffers = new MeshBufferManager();

    /** 注册期登记的资源 → 解析选项（{@code null} 值 = 未指定，走解析器格式默认）。 */
    private final Map<ResourceLocation, ObjParseOptions> registered = new LinkedHashMap<>();
    private final Map<ResourceLocation, IModelProvider> providers = new LinkedHashMap<>();
    private final Set<ResourceLocation> registeredAnimations = new LinkedHashSet<>();
    /** 动画 → 提供骨架的配对几何（GeckoLib 的骨骼写在 {@code .geo.json} 的 bones[] 里）。 */
    private final Map<ResourceLocation, ResourceLocation> animationPartners = new LinkedHashMap<>();

    /** 解析器链，按 priority 降序；读多写极少，写发生在注册期主线程。 */
    private final List<IModelParser> parsers = new CopyOnWriteArrayList<>();

    /** 动画格式链，表序即分派优先级；自定义格式靠 {@code supports} 恒真占住链尾。 */
    private final List<AnimationFormat> animationFormats = AnimationFormat.builtIn();

    /** 运行期可见的当前一代数据（apply 时整体替换）。 */
    private final Map<ResourceLocation, ObjGeometry> meshes = new ConcurrentHashMap<>();
    private final Map<ResourceLocation, AnimationResource> animations = new ConcurrentHashMap<>();
    /** 代码 {@link #putAnimation} 登记的动画；资源重载后写回 {@link #animations}。 */
    private final Map<ResourceLocation, AnimationResource> runtimeAnimations = new ConcurrentHashMap<>();
    private final Set<ResourceLocation> failed = ConcurrentHashMap.newKeySet();

    /**
     * 外部注入的网格（见 {@link #putLoose(ObjGeometry)}），跨重载保留。
     * 供开发期 {@code /objpreview} 把磁盘直读的 .bbmodel 等塞进同一套装箱 / VBO 链路。
     */
    private final Map<ResourceLocation, ObjGeometry> loose = new ConcurrentHashMap<>();

    /** 快照代数；每次换代 / 全量失效 +1，供实例侧丢弃派生引用。 */
    private final java.util.concurrent.atomic.AtomicLong generation = new java.util.concurrent.atomic.AtomicLong();

    /**
     * bbmodel 内嵌 base64 贴图的登记表。像素不在资源包里，原版 {@code TextureManager}
     * 按路径加载不到，必须由它合成 id 并在渲染线程注册，见 {@link BbTextureStore}。
     */
    private final BbTextureStore bbTextures = new BbTextureStore();

    public MeshManagerImpl(Supplier<ResourceManager> resourceSupplier, Supplier<TextureManager> textureSupplier) {
        this.resourceSupplier = resourceSupplier;
        this.textureSupplier = textureSupplier;
        for (IModelParser parser : BuiltinModelParsers.create(bbTextures)) {
            insertParserOrdered(parser);
        }
        // 本类是客户端唯一实现，构造即把显存句柄交给渲染 API
        ObjMeshRenderer.installGpuBuffers(this);
        // 绘制前补装懒加载出来的内嵌贴图（见 installPendingEmbeddedTexturesBeforeDraw）
        ObjMeshRenderer.installBeforeDraw(this::installPendingEmbeddedTexturesBeforeDraw);
    }

    // ------------------------------------------------------------------
    // 注册期
    // ------------------------------------------------------------------

    @Override
    public void register(ResourceLocation id) {
        register(id, (ObjParseOptions) null);
    }

    @Override
    public synchronized void register(ResourceLocation id, @Nullable ObjParseOptions options) {
        this.registered.put(id, options);
    }

    @Override
    public synchronized void register(ResourceLocation id, IModelProvider provider) {
        this.providers.put(id, provider);
    }

    @Override
    public void registerAnimation(ResourceLocation animationJson) {
        registerAnimation(animationJson, null);
    }

    @Override
    public synchronized void registerAnimation(ResourceLocation animationJson, @Nullable ResourceLocation modelId) {
        this.registeredAnimations.add(animationJson);
        if (modelId == null) {
            // 重新注册为「自带骨架」：把旧的配对关系一并清掉，避免换个文件覆盖时仍套用旧骨架
            this.animationPartners.remove(animationJson);
            return;
        }
        this.animationPartners.put(animationJson, modelId);
        // 配对的几何没注册的话动画永远拿不到骨架，这里代登；putIfAbsent 以免覆盖
        // 使用方已经显式指定的解析选项（register(id, options) 仍然以它为准）
        this.registered.putIfAbsent(modelId, null);
    }

    @Override
    public void putAnimation(ResourceLocation id, @Nullable AnimationResource resource) {
        if (id == null) {
            return;
        }
        if (resource == null) {
            this.runtimeAnimations.remove(id);
            this.animations.remove(id);
            synchronized (this) {
                this.registeredAnimations.remove(id);
            }
            return;
        }
        this.runtimeAnimations.put(id, resource);
        this.animations.put(id, resource);
        this.failed.remove(id);
        synchronized (this) {
            this.registeredAnimations.add(id);
        }
    }

    /**
     * 把「不在资源包里的网格」（例如 {@code /objpreview} 从磁盘直读的 .bbmodel）
     * 塞进当前一代缓存，复用装箱 / VBO / RenderType 链路。
     * 它们不参与注册表，因此不会被下一次重载覆盖掉（apply 末尾会重放）。
     */
    public void putLoose(ObjGeometry geometry) {
        if (geometry == null) {
            return;
        }
        ResourceLocation key = geometry.source();
        ObjGeometry old = this.loose.put(key, geometry);
        if (old != null && old != geometry) {
            this.buffers.discard(key);
        }
        this.meshes.put(key, geometry);
        this.failed.remove(key);
        if (this.buffers.isEnabled()) {
            this.buffers.stage(geometry);
        }
    }

    /** 移除外注网格并释放它的显存。 */
    public void removeLoose(ResourceLocation key) {
        if (key == null) {
            return;
        }
        this.loose.remove(key);
        this.meshes.remove(key);
        this.buffers.discard(key);
    }

    /** 当前外注的网格 key（只读快照）。 */
    public Collection<ResourceLocation> looseKeys() {
        return List.copyOf(this.loose.keySet());
    }

    /** 内嵌贴图登记表（供 dev 预览在注入外注网格后补装贴图）。 */
    public BbTextureStore bbTextures() {
        return this.bbTextures;
    }

    @Override
    public void registerParser(IModelParser parser) {
        synchronized (this) {
            if (!this.parsers.contains(parser)) {
                insertParserOrdered(parser);
            }
        }
    }

    /** 在 {@link #parsers}（写锁内）按 priority 降序插入；同优先级保持注册先后。 */
    private void insertParserOrdered(IModelParser parser) {
        // CopyOnWriteArrayList 的 add(index) 是原子快照操作，插入位置在锁内计算
        int at = this.parsers.size();
        for (int i = 0; i < this.parsers.size(); i++) {
            if (this.parsers.get(i).priority() < parser.priority()) {
                at = i;
                break;
            }
        }
        this.parsers.add(at, parser);
    }

    @Override
    public synchronized int discover(ResourceLocation directory) {
        ResourceManager manager = resources();
        if (manager == null) {
            return 0;
        }
        String namespace = directory.getNamespace();
        String prefix = trimSlashes(directory.getPath());
        if (prefix.isEmpty()) {
            ObjLog.warn("discover 需要一个具体目录 id（收到 {}），已跳过", directory);
            return 0;
        }
        int added = 0;
        // listResources 的 path 参数只到目录第一段（assets 布局），更深层靠谓词过滤
        for (ResourceLocation rl : manager.listResources(firstSegment(prefix),
                candidate -> namespace.equals(candidate.getNamespace())
                        && candidate.getPath().startsWith(prefix + "/")
                        && hasExtension(candidate.getPath())).keySet()) {
            IModelParser parser = pickParser(rl);
            if (parser == null || !parser.bulkDiscoverable()) {
                continue;
            }
            boolean isNew;
            synchronized (this) {
                isNew = !this.registered.containsKey(rl) && !this.providers.containsKey(rl);
                this.registered.put(rl, null);
            }
            if (isNew) {
                added++;
            }
        }
        ObjLog.debug("discover({}) → 新增 {} 个注册", directory, added);
        return added;
    }

    @Override
    public synchronized int discoverAnimations(ResourceLocation directory) {
        ResourceManager manager = resources();
        if (manager == null) {
            return 0;
        }
        String namespace = directory.getNamespace();
        String prefix = trimSlashes(directory.getPath());
        int added = 0;
        for (ResourceLocation rl : manager.listResources(firstSegment(prefix),
                candidate -> namespace.equals(candidate.getNamespace())
                        && candidate.getPath().startsWith(prefix + "/")
                        && candidate.getPath().endsWith(".json")).keySet()) {
            boolean isNew = !this.registeredAnimations.contains(rl);
            this.registeredAnimations.add(rl);
            if (isNew) {
                added++;
            }
        }
        return added;
    }

    @Override
    public synchronized Set<ResourceLocation> registeredMeshes() {
        Set<ResourceLocation> all = new LinkedHashSet<>(this.registered.keySet());
        all.addAll(this.providers.keySet());
        return Set.copyOf(all);
    }

    @Override
    public synchronized Set<ResourceLocation> registeredAnimations() {
        return Set.copyOf(this.registeredAnimations);
    }

    // ------------------------------------------------------------------
    // 运行期读取
    // ------------------------------------------------------------------

    @Override
    @Nullable
    public ObjGeometry geometry(ResourceLocation obj) {
        ObjGeometry cached = this.meshes.get(obj);
        if (cached != null) {
            return cached;
        }
        if (this.failed.contains(obj)) {
            return null;
        }
        // 懒加载：未登记的资源当场解析，并补登记，保证下次重载也会刷新它
        ResourceManager manager = resources();
        if (manager == null) {
            return null;
        }
        IModelContext ctx = new Ctx(manager);
        ObjGeometry parsed;
        synchronized (this) {
            parsed = resolveQuietly(ctx, obj, this.registered.get(obj));
        }
        if (parsed == null) {
            this.failed.add(obj);
            return null;
        }
        this.meshes.put(obj, parsed);
        synchronized (this) {
            if (!this.registered.containsKey(obj) && !this.providers.containsKey(obj)) {
                this.registered.put(obj, null);
            }
        }
        if (this.buffers.isEnabled()) {
            this.buffers.stage(parsed);
        }
        // 重载之后才注册 / 首次懒加载的 bbmodel：解析时已经把内嵌 PNG 字节登记进 bbTextures，
        // 但注册进 TextureManager 原本只发生在 apply。这里补一次安装，否则绘制时按合成 id
        // 去资源包找文件，得到紫黑缺图。
        requestEmbeddedTextureInstall();
        return parsed;
    }

    private final java.util.concurrent.atomic.AtomicBoolean embeddedInstallScheduled =
            new java.util.concurrent.atomic.AtomicBoolean();

    /**
     * 懒加载后请求安装待装的内嵌贴图。渲染线程上直接装；其他线程只排队到渲染线程，
     * 若排队来不及，绘制前的 {@link #installPendingEmbeddedTexturesBeforeDraw} 兜底。
     * 只安装、不回收，回收仍只在重载的 {@link #refreshEmbeddedTextures} 里做。
     */
    private void requestEmbeddedTextureInstall() {
        if (!this.bbTextures.hasPendingInstall()) {
            return;
        }
        if (RenderSystem.isOnRenderThread()) {
            installPendingEmbeddedTextures();
            return;
        }
        if (this.embeddedInstallScheduled.compareAndSet(false, true)) {
            try {
                RenderSystem.recordRenderCall(() -> {
                    this.embeddedInstallScheduled.set(false);
                    if (RenderSystem.isOnRenderThread()) {
                        installPendingEmbeddedTextures();
                    }
                });
            } catch (RuntimeException e) {
                // 渲染系统尚未就绪：留给绘制前补装
                this.embeddedInstallScheduled.set(false);
            }
        }
    }

    /** 渲染线程：把已登记但未注册的内嵌贴图装进纹理管理器；不触碰回收。 */
    private void installPendingEmbeddedTextures() {
        if (!this.bbTextures.hasPendingInstall()) {
            return;
        }
        TextureManager textures;
        try {
            textures = this.textureSupplier.get();
        } catch (IllegalStateException | NullPointerException e) {
            return;
        }
        if (textures == null) {
            return;
        }
        int added = this.bbTextures.install(textures);
        if (added > 0) {
            ObjLog.debug("懒加载的 bbmodel 内嵌贴图：补装 {} 个", added);
        }
    }

    /** {@link ObjMeshRenderer} 每次绘制前调用（渲染线程）；没有待装贴图时只读一个标记。 */
    private void installPendingEmbeddedTexturesBeforeDraw() {
        if (this.bbTextures.hasPendingInstall() && RenderSystem.isOnRenderThread()) {
            installPendingEmbeddedTextures();
        }
    }

    @Override
    public ObjGeometry geometryOrEmpty(ResourceLocation obj) {
        ObjGeometry geometry = geometry(obj);
        return geometry == null ? ObjGeometry.missing(obj) : geometry;
    }

    @Override
    @Nullable
    public AnimationResource animation(ResourceLocation animationJson) {
        AnimationResource cached = this.animations.get(animationJson);
        if (cached != null) {
            return cached;
        }
        if (this.failed.contains(animationJson)) {
            return null;
        }
        ResourceManager manager = resources();
        if (manager == null) {
            return null;
        }
        try {
            AnimationResource loaded = loadQuietly(new AnimationSource(manager, null), animationJson);
            if (loaded == null) {
                this.failed.add(animationJson);
                return null;
            }
            this.animations.put(animationJson, loaded);
            synchronized (this) {
                this.registeredAnimations.add(animationJson);
            }
            return loaded;
        } catch (Exception e) {
            this.failed.add(animationJson);
            ObjLog.warn("动画资源解析失败 {}: {}", animationJson, e.getMessage());
            return null;
        }
    }

    @Override
    @Nullable
    public synchronized ObjParseOptions optionsOf(ResourceLocation obj) {
        return this.registered.get(obj);
    }

    @Override
    public Collection<ObjGeometry> loadedMeshes() {
        return List.copyOf(this.meshes.values());
    }

    @Override
    public Collection<AnimationResource> loadedAnimations() {
        return List.copyOf(this.animations.values());
    }

    @Override
    public Set<ResourceLocation> failedMeshes() {
        return Set.copyOf(this.failed);
    }

    @Override
    public boolean isLoaded(ResourceLocation obj) {
        return this.meshes.containsKey(obj);
    }

    // ------------------------------------------------------------------
    // GPU 缓存与失效
    // ------------------------------------------------------------------

    @Override
    public void setGpuCacheEnabled(boolean enabled) {
        this.buffers.setEnabled(enabled);
    }

    @Override
    public boolean isGpuCacheEnabled() {
        return this.buffers.isEnabled();
    }

    @Override
    public void invalidateAll() {
        this.buffers.clear();
        this.meshes.clear();
        this.animations.clear();
        this.animations.putAll(this.runtimeAnimations);
        this.failed.clear();
        this.generation.incrementAndGet();
    }

    @Override
    public long generation() {
        return this.generation.get();
    }

    @Override
    public void invalidateBuffers() {
        this.buffers.clear();
    }

    @Override
    public int uploadedMeshCount() {
        int n = 0;
        for (CachedMeshBuffers cached : this.buffers.cached()) {
            if (cached.ready()) {
                n++;
            }
        }
        return n;
    }

    @Override
    public long uploadedTriangles() {
        return this.buffers.uploadedTriangles();
    }

    @Override
    public long uploadedBytes() {
        return this.buffers.uploadedBytes();
    }

    // ------------------------------------------------------------------
    // 解析器链分派（核心管线里唯一「选谁来解析」的决策点）
    // ------------------------------------------------------------------

    /** 按 priority 降序取第一个 supports 命中的解析器；没有返回 null。 */
    @Nullable
    private IModelParser pickParser(ResourceLocation id) {
        for (IModelParser parser : this.parsers) {
            try {
                if (parser.supports(id)) {
                    return parser;
                }
            } catch (RuntimeException e) {
                ObjLog.warn("解析器 {} 的 supports({}) 抛异常，已跳过：{}", parser.getClass(), id, e.toString());
            }
        }
        return null;
    }

    /**
     * 解析一个 id：provider 优先，其次解析器链。失败记 warn 并返回 {@code null}，
     * 调用方负责进失败集合。须在 {@code synchronized (this)} 内调用（读注册表快照语义）。
     */
    @Nullable
    private ObjGeometry resolveQuietly(IModelContext ctx, ResourceLocation id, @Nullable ObjParseOptions options) {
        IModelProvider provider = this.providers.get(id);
        if (provider != null) {
            try {
                ObjGeometry geometry = provider.provide(id, ctx);
                if (geometry == null) {
                    ObjLog.warn("模型 provider {} 对 {} 返回 null，已降级为 missing model",
                            provider.getClass().getSimpleName(), id);
                }
                return geometry;
            } catch (Exception e) {
                ObjLog.warn("模型 provider 解析失败 {}（已降级 missing model，不影响其他资源）：{}", id, e.toString());
                return null;
            }
        }
        IModelParser parser = pickParser(id);
        if (parser == null) {
            ObjLog.warn("没有任何解析器支持 {}（已降级 missing model）；自定义格式请经 registerParser 登记", id);
            return null;
        }
        ObjParseOptions effective = options == null ? parser.defaults() : options;
        try {
            ObjGeometry geometry = parser.parse(id, ctx, effective);
            if (geometry == null) {
                ObjLog.warn("解析器 {} 对 {} 返回 null（已降级 missing model）", parser.getClass().getSimpleName(), id);
            }
            return geometry;
        } catch (Exception e) {
            ObjLog.warn("模型加载失败 {}（{}，已降级 missing model，不影响其他资源）：{}",
                    id, parser.getClass().getSimpleName(), e.toString());
            return null;
        }
    }

    // ------------------------------------------------------------------
    // 动画格式链分派
    // ------------------------------------------------------------------

    /** 取第一个 {@code supports} 命中的动画格式；自定义格式兜底，理论上不会返回 null。 */
    @Nullable
    private AnimationFormat pickAnimationFormat(ResourceLocation id) {
        for (AnimationFormat format : this.animationFormats) {
            try {
                if (format.supports(id)) {
                    return format;
                }
            } catch (RuntimeException e) {
                ObjLog.warn("动画格式 {} 的 supports({}) 抛异常，已跳过：{}", format.getClass(), id, e.toString());
            }
        }
        return null;
    }

    /**
     * 分派并加载一个动画；失败只记日志并返回 {@code null}，由调用方归入失败集合，
     * 绝不抛出异常（失败隔离口径与 {@link #resolveQuietly} 一致）。
     */
    @Nullable
    private AnimationResource loadQuietly(AnimationSource source, ResourceLocation id) {
        AnimationFormat format = pickAnimationFormat(id);
        if (format == null) {
            ObjLog.warn("没有任何动画格式认领 {}（已降级为无动画）", id);
            return null;
        }
        try {
            AnimationResource loaded = format.load(id, source);
            if (loaded == null) {
                ObjLog.warn("动画 {} 未能加载（文件缺失，或拿不到配对几何的骨架），已降级为无动画", id);
            }
            return loaded;
        } catch (Exception e) {
            ObjLog.warn("动画资源解析失败 {}: {}", id, e.getMessage());
            return null;
        }
    }

    // ------------------------------------------------------------------
    // 重载：prepare（worker 线程解析） / apply（渲染线程上传）
    // ------------------------------------------------------------------

    @Override
    protected Snapshot prepare(ResourceManager manager, ProfilerFiller profiler) {
        Snapshot snapshot = new Snapshot();
        IModelContext ctx = new Ctx(manager);
        profiler.push("objmeshlib:parse_meshes");
        for (Map.Entry<ResourceLocation, ObjParseOptions> entry : registrationSnapshot()) {
            ObjGeometry geometry;
            synchronized (this) {
                geometry = resolveQuietly(ctx, entry.getKey(), entry.getValue());
            }
            if (geometry == null) {
                snapshot.failed.add(entry.getKey());
                continue;
            }
            snapshot.meshes.put(entry.getKey(), geometry);
            if (this.buffers.isEnabled()) {
                // 只装箱（堆外内存），不建 GL 对象；解析结果不跨代复用，
                // 因为资源包可能已经改了同一个路径的内容
                snapshot.staged.put(entry.getKey(), CachedMeshBuffers.prebuild(geometry));
            }
        }
        // 只注册了 provider（未同时走选项表）的 id：同一趟 worker 线程补解析
        for (ResourceLocation id : providerOnlyKeys()) {
            if (snapshot.meshes.containsKey(id) || snapshot.failed.contains(id)) {
                continue;
            }
            ObjGeometry geometry;
            synchronized (this) {
                geometry = resolveQuietly(ctx, id, null);
            }
            if (geometry == null) {
                snapshot.failed.add(id);
                continue;
            }
            snapshot.meshes.put(id, geometry);
            if (this.buffers.isEnabled()) {
                snapshot.staged.put(id, CachedMeshBuffers.prebuild(geometry));
            }
        }
        profiler.pop();

        profiler.push("objmeshlib:parse_animations");
        // 网格已在上面两道循环解析完，这里能直接从本代快照取到配对几何的骨架
        AnimationSource source = new AnimationSource(manager, snapshot.meshes);
        for (ResourceLocation rl : animationRegistrationSnapshot()) {
            AnimationResource resource = loadQuietly(source, rl);
            if (resource == null) {
                snapshot.failed.add(rl);
            } else {
                snapshot.animations.put(rl, resource);
            }
        }
        profiler.pop();
        return snapshot;
    }

    private synchronized List<Map.Entry<ResourceLocation, ObjParseOptions>> registrationSnapshot() {
        return new ArrayList<>(this.registered.entrySet());
    }

    private synchronized List<ResourceLocation> animationRegistrationSnapshot() {
        return new ArrayList<>(this.registeredAnimations);
    }

    /** 只走了 {@code register(id, provider)} 而没进选项表的 id。 */
    private synchronized List<ResourceLocation> providerOnlyKeys() {
        List<ResourceLocation> out = new ArrayList<>();
        for (ResourceLocation id : this.providers.keySet()) {
            if (!this.registered.containsKey(id)) {
                out.add(id);
            }
        }
        return out;
    }

    @Override
    protected void apply(Snapshot prepared, ResourceManager manager, ProfilerFiller profiler) {
        profiler.push("objmeshlib:apply");
        // 整体替换为新一代：重载后不存在「仍然有效的旧解析结果」
        this.generation.incrementAndGet();
        this.meshes.clear();
        this.meshes.putAll(prepared.meshes);
        this.animations.clear();
        this.animations.putAll(prepared.animations);
        // 代码登记的动画没有资源文件，重载后写回，避免被清空
        this.animations.putAll(this.runtimeAnimations);
        this.failed.clear();
        this.failed.addAll(prepared.failed);
        if (this.buffers.isEnabled()) {
            this.buffers.replaceAll(prepared.staged);
            this.buffers.uploadStaged();
        } else {
            this.buffers.clear();
        }
        ObjRenderTypes.clearCache();
        refreshEmbeddedTextures();
        // 外注网格不在注册表里，整代替换后重新重放，否则重载一次就看不到了
        for (ObjGeometry geometry : this.loose.values()) {
            this.meshes.put(geometry.source(), geometry);
            if (this.buffers.isEnabled()) {
                this.buffers.stage(geometry);
            }
        }
        BlockMeshDeclarationLoader.reload(manager);
        profiler.pop();
        if (!prepared.meshes.isEmpty() || !prepared.failed.isEmpty()) {
            ObjLog.debug("重载完成：网格 {} 个，动画 {} 个，失败 {} 个，VBO {} 个",
                    this.meshes.size(), this.animations.size(), this.failed.size(), uploadedMeshCount());
        }
    }

    /**
     * 把当前代用到的内嵌贴图装进原版纹理管理器，并释放没人用的上一代残留。
     *
     * <p>必须在渲染线程调用（会创建 / 删除 GL 对象）。重载的 {@link #apply} 与 dev 预览
     * 注入外注网格后都走这里，保证「几何先进缓存、贴图同步跟上」。
     */
    public void refreshEmbeddedTextures() {
        TextureManager textures = textureSupplier.get();
        this.bbTextures.install(textures);
        this.bbTextures.prune(textures, liveTextures());
    }

    /** 当前代所有材质用到的贴图 id，供 {@link BbTextureStore#prune} 判定谁已经没人用了。 */
    private Set<ResourceLocation> liveTextures() {
        Set<ResourceLocation> live = new HashSet<>();
        for (ObjGeometry geometry : this.meshes.values()) {
            for (ObjMaterialGroup group : geometry.groups()) {
                ResourceLocation tex = group.material().colorTexture();
                if (tex != null) {
                    live.add(tex);
                }
            }
        }
        return live;
    }

    @Override
    public String getName() {
        return "ObjMeshLib mesh manager";
    }

    // ------------------------------------------------------------------
    // ObjMeshRenderer.GpuBuffers
    // ------------------------------------------------------------------

    @Override
    public boolean has(ResourceLocation source) {
        if (!this.buffers.isEnabled()) {
            return false;
        }
        if (this.buffers.get(source) != null) {
            return true;
        }
        ObjGeometry geometry = this.meshes.get(source);
        return geometry != null && this.buffers.stage(geometry) != null;
    }

    @Override
    public void ensureUploaded(ResourceLocation source) {
        CachedMeshBuffers cached = this.buffers.get(source);
        if (cached == null) {
            return;
        }
        if (cached.isLost()) {
            // GL 对象已被释放（上下文丢失 / 手动 invalidate）：按当前解析结果重新装箱
            ObjGeometry geometry = this.meshes.get(source);
            if (geometry == null) {
                return;
            }
            cached = this.buffers.put(geometry);
            if (cached == null) {
                return;
            }
        }
        this.buffers.uploadNow(cached);
    }

    @Override
    public boolean draw(ResourceLocation source, int groupIndex, ShaderInstance shader, Matrix4f modelView, Matrix4f projection) {
        CachedMeshBuffers cached = this.buffers.get(source);
        return cached != null && cached.drawGroup(groupIndex, shader, modelView, projection);
    }

    @Nullable
    private ResourceManager resources() {
        try {
            return this.resourceSupplier.get();
        } catch (IllegalStateException | NullPointerException e) {
            // Minecraft 实例尚未就绪（例如在模组构造阶段调用）
            return null;
        }
    }

    /** 一次 prepare 的产物；只在 apply 线程被消费。 */
    public static final class Snapshot {
        final Map<ResourceLocation, ObjGeometry> meshes = new LinkedHashMap<>();
        final Map<ResourceLocation, AnimationResource> animations = new LinkedHashMap<>();
        final Map<ResourceLocation, CachedMeshBuffers> staged = new LinkedHashMap<>();
        final Set<ResourceLocation> failed = new LinkedHashSet<>();
    }

    /** 传给 {@link IModelParser} 的解析环境；每代重载 / 每次懒加载现场构造。 */
    private final class Ctx implements IModelContext {
        private final ResourceManager resources;

        Ctx(ResourceManager resources) {
            this.resources = resources;
        }

        @Override
        public ResourceManager resources() {
            return this.resources;
        }

        @Override
        public IModelTextures textures() {
            return MeshManagerImpl.this.bbTextures;
        }
    }

    /**
     * 传给 {@link AnimationFormat} 的加载环境。
     *
     * <p>{@code staged} 非空表示正处于 prepare 阶段：骨架只从本代快照（其次上一代缓存）取，
     * 不在 worker 线程额外触发一次解析；为空表示运行期懒加载，可以走 {@link #geometry} 补解析。
     */
    private final class AnimationSource implements AnimationFormat.Source {
        private final ResourceManager resources;
        @Nullable
        private final Map<ResourceLocation, ObjGeometry> staged;

        AnimationSource(ResourceManager resources, @Nullable Map<ResourceLocation, ObjGeometry> staged) {
            this.resources = resources;
            this.staged = staged;
        }

        @Override
        public ResourceManager resources() {
            return this.resources;
        }

        @Override
        @Nullable
        public Skeleton partnerSkeleton(ResourceLocation animationId) {
            ResourceLocation modelId;
            synchronized (MeshManagerImpl.this) {
                modelId = MeshManagerImpl.this.animationPartners.get(animationId);
            }
            if (modelId == null) {
                return null;
            }
            ObjGeometry geometry = this.staged == null
                    ? MeshManagerImpl.this.geometry(modelId)
                    : stagedOrCurrent(this.staged, modelId);
            AnimationResource embedded = geometry == null ? null : geometry.embeddedAnimation();
            return embedded == null ? null : embedded.skeleton();
        }
    }

    /** prepare 阶段的取用口径：本代快照优先，否则回退到当前代缓存，都不触发新解析。 */
    @Nullable
    private ObjGeometry stagedOrCurrent(Map<ResourceLocation, ObjGeometry> staged, ResourceLocation id) {
        ObjGeometry geometry = staged.get(id);
        return geometry != null ? geometry : this.meshes.get(id);
    }

    private static String trimSlashes(String path) {
        int s = 0;
        int e = path.length();
        while (s < e && path.charAt(s) == '/') {
            s++;
        }
        while (e > s && path.charAt(e - 1) == '/') {
            e--;
        }
        return path.substring(s, e);
    }

    private static String firstSegment(String path) {
        int slash = path.indexOf('/');
        return slash < 0 ? path : path.substring(0, slash);
    }

    private static boolean hasExtension(String path) {
        int slash = path.lastIndexOf('/');
        return path.indexOf('.', slash + 1) > slash;
    }
}
