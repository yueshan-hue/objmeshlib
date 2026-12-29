package net.objmeshlib.tools;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import net.minecraft.ResourceLocationException;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.PackResources;
import net.minecraft.server.packs.PackType;
import net.minecraft.server.packs.PathPackResources;
import net.minecraft.server.packs.PackLocationInfo;
import net.minecraft.server.packs.repository.PackSource;
import net.minecraft.server.packs.resources.MultiPackResourceManager;
import net.minecraft.server.packs.resources.ResourceManager;
import net.objmeshlib.api.ObjParseOptions;
import net.objmeshlib.api.ObjParseException;
import net.objmeshlib.api.anim.AnimationResource;
import net.objmeshlib.api.anim.Skeleton;
import net.objmeshlib.api.load.IModelContext;
import net.objmeshlib.api.load.IModelParser;
import net.objmeshlib.api.mesh.ObjGeometry;
import net.objmeshlib.internal.anim.AnimationFormat;
import net.objmeshlib.internal.bb.BbTextureStore;
import net.objmeshlib.internal.load.BuiltinModelParsers;
import org.jetbrains.annotations.Nullable;

/**
 * 无头运行环境：不启动游戏，就把解析器链与动画格式链跑起来。
 *
 * <h2>为什么不复用 {@code MeshManagerImpl}</h2>
 * 管理器同时是原版重载监听器和 {@code ObjMeshRenderer.GpuBuffers}，构造即把显存句柄交出去，
 * 无头进程拿不到也无需 {@code TextureManager}。这里刻意只做「解析」这一半：
 * 用原版真实的 {@link PathPackResources} + {@link MultiPackResourceManager} 读目录，
 * 用 {@link BuiltinModelParsers} 与 {@link AnimationFormat} 的原样分派，
 * 于是跑的是与游戏内完全同一条代码路径，而不是为工具重写一遍判定逻辑。
 *
 * <h2>id 与磁盘路径的对应</h2>
 * 解析 id 就是资源包内路径，所以一个散装模型文件必须先落到某个 pack root 下才能拿到 id。
 * 两条通路（见 {@link #locate}）：文件本身已在 {@code assets/<ns>/} 树里就直接用；
 * 否则把所在目录镜像到暂存 pack（硬链接优先），保证同目录的 {@code .mtl} / {@code .png} 一起可达。
 */
final class HeadlessEnv implements IModelContext, AnimationFormat.Source {
    /** 暂存 pack 使用的命名空间；只影响合成贴图 id 的可读性。 */
    static final String STAGE_NS = "objmeshlib";

    private final MultiPackResourceManager resources;
    private final BbTextureStore textures;
    private final List<IModelParser> chain;
    private final List<AnimationFormat> animChain = AnimationFormat.builtIn();
    private final Map<ResourceLocation, ObjGeometry> cache = new LinkedHashMap<>();
    private final Map<ResourceLocation, ResourceLocation> pairs = new LinkedHashMap<>();

    private HeadlessEnv(List<PackResources> packs) {
        this.resources = new MultiPackResourceManager(PackType.CLIENT_RESOURCES, packs);
        this.textures = new BbTextureStore();
        List<IModelParser> parsers = new ArrayList<>(BuiltinModelParsers.create(this.textures));
        // 与 MeshManagerImpl 一致：priority 降序，第一个 supports 命中的负责该 id
        parsers.sort(Comparator.comparingInt(IModelParser::priority).reversed());
        this.chain = List.copyOf(parsers);
    }

    /** 以 {@code root} 为资源包根（其下应直接是 {@code assets/}）。 */
    static HeadlessEnv over(Path root) {
        return new HeadlessEnv(List.of(pack(root)));
    }

    static HeadlessEnv over(List<Path> roots) {
        List<PackResources> packs = new ArrayList<>();
        for (Path root : roots) {
            packs.add(pack(root));
        }
        return new HeadlessEnv(packs);
    }

    private static PackResources pack(Path root) {
        String id = root.getFileName() == null ? root.toString() : root.getFileName().toString();
        PackLocationInfo info = new PackLocationInfo(id, Component.empty(), PackSource.BUILT_IN, Optional.empty());
        return new PathPackResources(info, root);
    }

    // ------------------------------------------------------------------
    // IModelContext / AnimationFormat.Source
    // ------------------------------------------------------------------

    @Override
    public ResourceManager resources() {
        return this.resources;
    }

    @Override
    public BbTextureStore textures() {
        return this.textures;
    }

    @Override
    @Nullable
    public Skeleton partnerSkeleton(ResourceLocation animationId) {
        ResourceLocation model = this.pairs.get(animationId);
        if (model == null) {
            return null;
        }
        ObjGeometry geometry = this.cache.get(model);
        if (geometry == null) {
            try {
                geometry = loadModel(model, null);
            } catch (RuntimeException e) {
                return null;
            }
        }
        AnimationResource embedded = geometry.embeddedAnimation();
        return embedded == null ? null : embedded.skeleton();
    }

    /** 声明「这个动画的骨架去那个几何拿」，等价于游戏内的配对注册。 */
    void pair(ResourceLocation animationId, @Nullable ResourceLocation modelId) {
        if (modelId == null) {
            this.pairs.remove(animationId);
        } else {
            this.pairs.put(animationId, modelId);
        }
    }

    // ------------------------------------------------------------------
    // 模型 / 动画
    // ------------------------------------------------------------------

    /** 按 id 选中负责它的解析器；没有任何解析器认领时返回 {@code null}。 */
    @Nullable
    IModelParser select(ResourceLocation id) {
        for (IModelParser parser : this.chain) {
            if (parser.supports(id)) {
                return parser;
            }
        }
        return null;
    }

    List<IModelParser> parsers() {
        return this.chain;
    }

    /**
     * 解析模型并缓存。
     *
     * @param options {@code null} 表示交给选中解析器的格式默认（与 {@code register(id)} 同语义）
     * @throws ObjParseException 没有解析器认领、文件缺失或内容非法
     */
    ObjGeometry loadModel(ResourceLocation id, @Nullable ObjParseOptions options) {
        ObjGeometry hit = this.cache.get(id);
        if (hit != null) {
            return hit;
        }
        IModelParser parser = select(id);
        if (parser == null) {
            throw new ObjParseException("没有解析器认领该 id（后缀不在受支持格式内）", id);
        }
        ObjGeometry geometry = parser.parse(id, this, options == null ? parser.defaults() : options);
        if (geometry == null) {
            throw new ObjParseException("解析器返回 null", id);
        }
        this.cache.put(id, geometry);
        return geometry;
    }

    /** 加载动画；文件缺失返回 {@code null}，格式错误由库记日志后同样返回 {@code null}。 */
    @Nullable
    AnimationResource loadAnimation(ResourceLocation id) throws IOException {
        for (AnimationFormat format : this.animChain) {
            if (format.supports(id)) {
                return format.load(id, this);
            }
        }
        return null;
    }

    void close() {
        this.resources.close();
    }

    // ------------------------------------------------------------------
    // 路径 → id
    // ------------------------------------------------------------------

    /** 一个磁盘文件在资源包语义下的位置。 */
    record Located(ResourceLocation id, Path packRoot, boolean staged) {
    }

    /**
     * 磁盘名字存在，但转不出合法的 {@link ResourceLocation}。
     *
     * <p>单独开一个类型而不是让它顶着 {@code ResourceLocationException} 往外跑：批量校核需要
     * 能精确地只跳过这一类文件。真实语料里确实有（{@code E:\BR_RP} 下一件名为
     * {@code steel_pickaxe,animation.json} 的文件），而逗号不在 {@code [a-z0-9/._-]} 里，
     * 一个这种文件就能把整批扫带崩。
     */
    static final class Unaddressable extends IOException {
        private Unaddressable(String detail, ResourceLocationException cause) {
            super("无法转成资源 id：" + detail + "（MC 报：" + cause.getMessage() + "）", cause);
        }
    }

    /**
     * 把磁盘文件换算成解析 id。
     *
     * @param file       模型 / 动画文件
     * @param packOverride 显式指定的资源包根（含 {@code assets/}）；为空则自动向上找 {@code assets}
     * @param stageDir   自动兜底用的暂存目录
     */
    static Located locate(Path file, @Nullable Path packOverride, Path stageDir) throws IOException {
        Path absolute = file.toAbsolutePath().normalize();
        Path packRoot = packOverride != null ? packOverride.toAbsolutePath().normalize() : findAssetsParent(absolute);
        if (packRoot != null) {
            Path assets = packRoot.resolve("assets");
            Path relative = assets.relativize(absolute).normalize();
            String flat = relative.toString().replace('\\', '/');
            // assets 下必须至少还有「命名空间 / 路径」两段，否则这棵树不是资源包布局
            int slash = flat.indexOf('/');
            if (slash > 0) {
                String namespace = flat.substring(0, slash);
                return located(namespace, flat.substring(slash + 1), packRoot, false);
            }
        }
        // 散装文件：镜像整个所在目录树，同目录的 .mtl / .png 才跟着可达。
        // 暂存键带上目录名与路径哈希，否则批量扫目录时不同目录里的同名文件会互相覆盖 id。
        Path sourceRoot = absolute.getParent();
        if (sourceRoot == null) {
            throw new IOException("文件没有上级目录，无法建暂存 pack: " + absolute);
        }
        String key = stagingKey(sourceRoot);
        String fileName = absolute.getFileName().toString();
        // 先把 id 建出来再镜像：名字不合法时根本不该往暂存 pack 里多写一份副本
        Located located = located(STAGE_NS, key + "/" + fileName, stageDir.toAbsolutePath().normalize(), true);
        mirrorTree(sourceRoot, located.packRoot().resolve("assets").resolve(STAGE_NS).resolve(key));
        return located;
    }

    /**
     * 构造 id，把 MC 自己的字符校验当唯一口径（这里不另抄一份正则，否则两边的约定一旦漂移，
     * 工具就会放行一些游戏里取不到的名字）。
     */
    private static Located located(String namespace, String path, Path packRoot, boolean staged)
            throws Unaddressable {
        try {
            return new Located(ResourceLocation.fromNamespaceAndPath(namespace, path), packRoot, staged);
        } catch (ResourceLocationException e) {
            throw new Unaddressable(namespace + ":" + path, e);
        }
    }

    /** 可读前缀 + 稳定哈希：同一台机器上同一路径每次运行得到同一个 id，便于逐轮 diff。 */
    private static String stagingKey(Path sourceRoot) {
        String name = sourceRoot.getFileName() == null ? "" : sourceRoot.getFileName().toString();
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < name.length() && sb.length() < 16; i++) {
            char c = Character.toLowerCase(name.charAt(i));
            if (c >= 'a' && c <= 'z' || c >= '0' && c <= '9') {
                sb.append(c);
            }
        }
        String prefix = sb.length() == 0 ? "d" : sb.toString();
        return prefix + "-" + Integer.toHexString(sourceRoot.toAbsolutePath().normalize().toString()
                .toLowerCase(java.util.Locale.ROOT).hashCode());
    }

    /**
     * 批量场景：把 {@code sourceRoot} 整棵树镜像进暂存 pack，之后按相对路径直接算 id。
     *
     * @return 可直接交给 {@link #over(Path)} 的暂存根目录
     */
    static Path stageTree(Path sourceRoot, Path stageRoot) throws IOException {
        Path normalizedSource = sourceRoot.toAbsolutePath().normalize();
        Path normalizedStage = stageRoot.toAbsolutePath().normalize();
        mirrorTree(normalizedSource, normalizedStage.resolve("assets").resolve(STAGE_NS));
        return normalizedStage;
    }

    /** 暂存树内某个文件相对 {@code sourceRoot} 的 id。 */
    static ResourceLocation stagedId(Path sourceRoot, Path file) {
        String relative = sourceRoot.toAbsolutePath().normalize()
                .relativize(file.toAbsolutePath().normalize()).toString().replace('\\', '/');
        return ResourceLocation.fromNamespaceAndPath(STAGE_NS, relative);
    }

    /** pack root 是 {@code assets} 的父目录（即 mod 的 resources 根）。 */
    @Nullable
    static Path findAssetsParent(Path file) {
        Path cursor = file.getParent();
        while (cursor != null) {
            Path parent = cursor.getParent();
            if (parent != null && "assets".equals(cursor.getFileName().toString())) {
                return parent;
            }
            cursor = parent;
        }
        return null;
    }

    /** 目录树镜像：优先硬链接（零拷贝），跨卷或权限受限时退回复制。 */
    static void mirrorTree(Path source, Path target) throws IOException {
        try (var stream = Files.walk(source)) {
            List<Path> entries = stream.sorted().toList();
            for (Path entry : entries) {
                Path dest = target.resolve(source.relativize(entry).toString());
                if (Files.isDirectory(entry)) {
                    Files.createDirectories(dest);
                    continue;
                }
                if (Files.exists(dest)) {
                    continue;
                }
                Files.createDirectories(dest.getParent());
                try {
                    Files.createLink(dest, entry);
                } catch (IOException | UnsupportedOperationException linkUnavailable) {
                    Files.copy(entry, dest, StandardCopyOption.REPLACE_EXISTING);
                }
            }
        }
    }
}
