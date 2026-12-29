package net.objmeshlib.internal.bb;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.minecraft.resources.ResourceLocation;
import net.objmeshlib.api.ObjParseException;
import net.objmeshlib.api.ObjParseOptions;
import net.objmeshlib.api.anim.AnimationResource;
import net.objmeshlib.api.anim.Skeleton;
import net.objmeshlib.api.math.ObjMath;
import net.objmeshlib.api.mesh.ObjGeometry;
import net.objmeshlib.internal.util.ObjLog;
import org.jetbrains.annotations.Nullable;
import org.joml.Vector3f;

import java.io.IOException;
import java.io.Reader;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static net.objmeshlib.internal.bb.BbModelParser.*;
import org.jetbrains.annotations.ApiStatus;

/**
 * Bedrock / GeckoLib {@code .geo.json} 几何解析器（内部实现）。
 *
 * <p>解析 {@code minecraft:geometry[].bones[]} 的骨骼-立方体层级，
 * 产出与 {@link BbModelParser} 相同的 {@link RawFace} 列表，再走同一套
 * {@link BbModelParser#build} 发射管线得到 {@link ObjGeometry}。
 *
 * <p>同时把 {@code bones[]} 的父子层级与 {@code pivot}/{@code rotation} 导出成
 * {@link Skeleton}，以「只含骨架、不含剪辑」的 {@link AnimationResource} 形式挂到
 * {@link ObjGeometry#embeddedAnimation()}，供外部动画 JSON 按骨骼名嫁接剪辑；
 * 没有骨骼时不挂，静态件的语义不变。
 *
 * <h2>格式要点（format_version 1.12.0）</h2>
 * <ul>
 *     <li>{@code bones[]}：每根骨骼有 {@code name}、{@code parent}（可选）、
 *         {@code pivot}（变换锚点）、{@code rotation}（欧拉角，度，轴序 ZYX 且 x/z 取反，
 *         见 {@link #geoRotation}）。</li>
 *     <li>{@code cubes[]}：{@code origin}（最小角）+ {@code size}（尺寸）定义包围盒；
 *         可选 {@code pivot}/{@code rotation} 做逐 cube 旋转；可选 {@code inflate}
 *         （沿三个轴各外扩若干个 1/16 格，缺省时继承骨骼上的同名值）。</li>
 *     <li>{@code uv} 有两种形态：对象 {@code {"north":{"uv":[u,v],"uv_size":[w,h],"uv_rotation":n}}}
 *         是逐面矩形，负 w 表示 U 镜像、负 h 表示 V 镜像；数组 {@code [u,v]} 是
 *         <b>盒展开（box_uv）</b>，导出端只给一个偏移，六面矩形由消费方按
 *         {@link #boxRect} 的布局算出（与 GeckoLib {@code BakedModelFactory#buildQuad} 同表），
 *         缺 {@code uv} 时才退化成整张图。</li>
 *     <li>{@code mirror}：取的是 GeckoLib 的口径——只认 cube 上的显式值
 *         （{@code BakedModelFactory.Builtin#constructCube} 把骨骼的 {@code mirror} 存进
 *         {@code GeoBone} 后从未参与烘焙，Blockbench 自己重导入时却会继承骨骼级同名值，
 *         两者只在「骨骼 mirror 为真且 cube 未写 mirror」时分歧）。它不是「把矩形翻过来」，
 *         而是决定 west/east（逐面形态还外加 up/down）ring 落在哪个平面、以及 U 两端要不要互换，
 *         见 {@link #planeOfRing} 与 {@link #ringUv}。</li>
 *     <li>{@code uv_rotation}：只在逐面形态生效（盒展开分支 GeckoLib 硬写 {@code Rotation.NONE}），
 *         取值按 {@code value % 360 / 90} 映射到 0/90/180/270，越界时按绝对值向下取整到 90 的
 *         倍数重算，见 {@link #uvRotation}。</li>
 *     <li>坐标空间就是 {@code .geo.json} 自己的数值空间（16 单位 = 1 格），UV 单位为像素。
 *         GeckoLib 读同一份文件时会在烘焙期多做一次 X 镜像（{@code pivot}/{@code origin} 的 X
 *         取反 + 角度 {@code (-x,-y,+z)}），所以本库产物与 GeckoLib 产物差一个常量
 *         {@code MX = diag(-1,1,1)}；这一结论由 {@code .ref/probe/BoneSpaceProbe} 对真实 jar 定案，
 *         镜像由消费方施加（实体桥的 {@code ModelSpace}，见 {@code docs/ROADMAP.md} 1.4.0 §1.2）。
 *         与 {@link BbModelParser}（{@code .bbmodel} 存的是 Blockbench 内部值）因此左右相反，
 *         这是导出器差异而不是镜像 bug，详见教程 §7.1。</li>
 * </ul>
 *
 * <h2>贴图</h2>
 * geo.json 本身不嵌入像素；贴图文件由同目录 PNG 提供。
 * 解析器通过 {@link GeoTextureResolver} 回调获取磁盘上的贴图 id，
 * 若为 {@code null} 则所有面走白图。
 */
@ApiStatus.Internal
public final class GeoJsonParser {

    /** 用于从磁盘定位并注册 geo 对应的外置贴图。 */
    public interface GeoTextureResolver {
        /**
         * 给定几何标识符（如 {@code geometry.wpn_sword_0012}）和目录，
         * 返回已注册的贴图 ResourceLocation，或 {@code null} 表示无可用贴图。
         */
        @Nullable
        ResourceLocation resolve(@Nullable String identifier, @Nullable java.nio.file.Path directory);
    }

    @Nullable
    private final GeoTextureResolver texResolver;

    public GeoJsonParser() {
        this(null);
    }

    public GeoJsonParser(@Nullable GeoTextureResolver texResolver) {
        this.texResolver = texResolver;
    }

    @Nullable
    public ObjGeometry parse(ResourceLocation source, Reader reader, ObjParseOptions options) throws IOException {
        JsonElement root;
        try {
            root = JsonParser.parseReader(reader);
        } catch (RuntimeException e) {
            throw new ObjParseException("geo.json 不是合法 JSON", source, e);
        }
        if (!root.isJsonObject()) {
            throw new ObjParseException("geo.json 顶层不是对象", source);
        }
        return parse(source, root.getAsJsonObject(), options);
    }

    public ObjGeometry parse(ResourceLocation source, JsonObject root, ObjParseOptions options) {
        JsonObject geo = firstGeometry(root, source);
        if (geo == null) {
            throw new ObjParseException("geo.json 缺少 minecraft:geometry 数组（也不含旧版 geometry.<name> 顶层布局）", source);
        }
        // 骨骼表只解析一次，几何与骨架共用，避免两条路径对同一文件理解不一致
        Map<String, JsonObject> boneMap = readBones(geo, source);
        UvSpace uvSpace = readDescription(geo, source);
        List<RawFace> faces = collectFaces(boneMap, uvSpace);
        return build(source, options, faces, uvSpace, embedded(boneMap, source, options));
    }

    /**
     * 取出第一个几何条目。优先 {@code minecraft:geometry[]}；若缺失则兼容旧版顶层
     * {@code geometry.<identifier>} + {@code texturewidth/textureheight}（无 description 对象）。
     */
    @Nullable
    private static JsonObject firstGeometry(JsonObject root, ResourceLocation source) {
        JsonArray geometries = arrayOrNull(root, "minecraft:geometry");
        if (geometries != null && !geometries.isEmpty()) {
            JsonElement first = geometries.get(0);
            return first != null && first.isJsonObject() ? first.getAsJsonObject() : null;
        }
        // 旧版：根上直接挂 "geometry.foo": { texturewidth, bones, ... }
        for (Map.Entry<String, JsonElement> entry : root.entrySet()) {
            String key = entry.getKey();
            if (key == null || !key.startsWith("geometry.")) {
                continue;
            }
            if (!entry.getValue().isJsonObject()) {
                continue;
            }
            JsonObject legacy = entry.getValue().getAsJsonObject();
            return normalizeLegacyGeometry(key, legacy, source);
        }
        return null;
    }

    /**
     * 把旧版顶层几何对象改写成带 {@code description} 的现代形态，后续 {@link #readDescription}/
     * {@link #readBones} 无需分叉。
     */
    private static JsonObject normalizeLegacyGeometry(String identifier, JsonObject legacy, ResourceLocation source) {
        JsonObject geo = new JsonObject();
        JsonObject desc = new JsonObject();
        desc.addProperty("identifier", identifier);
        float texW = floatOr(legacy, "texturewidth", floatOr(legacy, "texture_width", 16.0F));
        float texH = floatOr(legacy, "textureheight", floatOr(legacy, "texture_height", 16.0F));
        desc.addProperty("texture_width", Math.max(1.0F, texW));
        desc.addProperty("texture_height", Math.max(1.0F, texH));
        copyIfPresent(legacy, desc, "visible_bounds_width");
        copyIfPresent(legacy, desc, "visible_bounds_height");
        copyIfPresent(legacy, desc, "visible_bounds_offset");
        geo.add("description", desc);
        if (legacy.has("bones")) {
            geo.add("bones", legacy.get("bones"));
        }
        ObjLog.debug("geo.json {} 使用旧版顶层布局 {}，已归一成 minecraft:geometry 形态", source, identifier);
        return geo;
    }

    private static void copyIfPresent(JsonObject from, JsonObject to, String key) {
        if (from.has(key) && !from.get(key).isJsonNull()) {
            to.add(key, from.get(key));
        }
    }

    /**
     * 骨架包成「无剪辑」的内嵌动画：{@link ObjGeometry#hasAnimation()} 仍为 {@code false}，
     * 使用方接了动画 JSON 之后才真的动起来。
     */
    @Nullable
    private static AnimationResource embedded(Map<String, JsonObject> boneMap, ResourceLocation source, ObjParseOptions options) {
        Skeleton skeleton = buildSkeleton(boneMap, options);
        return skeleton == null ? null : new AnimationResource(source, skeleton, Map.of());
    }

    // ------------------------------------------------------------------
    // description → UvSpace
    // ------------------------------------------------------------------

    private UvSpace readDescription(JsonObject geo, ResourceLocation source) {
        UvSpace space = new UvSpace();
        JsonObject desc = objectOrNull(geo, "description");
        float texW = 16.0F;
        float texH = 16.0F;
        String identifier = null;
        if (desc != null) {
            texW = Math.max(1.0F, floatOr(desc, "texture_width", 16.0F));
            texH = Math.max(1.0F, floatOr(desc, "texture_height", 16.0F));
            identifier = text(desc, "identifier", null);
        }
        space.width = texW;
        space.height = texH;
        // geo.json 通常只有一张贴图（索引 0）
        space.textureNames.add(identifier == null ? "geo:tex0" : identifier);
        // 尝试通过 resolver 获取贴图 id
        ResourceLocation texId = null;
        if (texResolver != null) {
            texId = texResolver.resolve(identifier, null);
        }
        space.textureIds.add(texId);
        space.textureSizes.add(new float[]{texW, texH});
        return space;
    }

    // ------------------------------------------------------------------
    // bones 表
    // ------------------------------------------------------------------

    /** {@code bones[]} → 保序的「骨骼名 → JSON」；无骨骼返回空表（当作静态件处理）。 */
    private Map<String, JsonObject> readBones(JsonObject geo, ResourceLocation source) {
        JsonArray bones = arrayOrNull(geo, "bones");
        if (bones == null || bones.isEmpty()) {
            ObjLog.warn("geo.json {} 没有 bones 数组，按静态模型处理", source);
            return Map.of();
        }
        Map<String, JsonObject> boneMap = new LinkedHashMap<>();
        for (JsonElement be : bones) {
            if (!be.isJsonObject()) {
                continue;
            }
            JsonObject bone = be.getAsJsonObject();
            String name = text(bone, "name", null);
            if (name == null) {
                ObjLog.warn("geo.json {} 有条骨骼缺 name，已跳过", source);
                continue;
            }
            boneMap.put(name, bone);
        }
        return boneMap;
    }

    // ------------------------------------------------------------------
    // bones → faces
    // ------------------------------------------------------------------

    /** {@link BbModelParser#CUBE_FACES} 里各面的下标，只为把展开矩形按同序写回。 */
    private static final int FACE_DOWN = 0;
    private static final int FACE_UP = 1;
    private static final int FACE_NORTH = 2;
    private static final int FACE_SOUTH = 3;
    private static final int FACE_WEST = 4;
    private static final int FACE_EAST = 5;

    private List<RawFace> collectFaces(Map<String, JsonObject> boneMap, UvSpace uvSpace) {
        List<RawFace> faces = new ArrayList<>();
        for (JsonObject bone : boneMap.values()) {
            String boneName = text(bone, "name", "bone");
            List<GroupTransform> chain = buildChain(boneName, bone, boneMap);
            JsonArray cubes = arrayOrNull(bone, "cubes");
            if (cubes == null) continue;
            for (JsonElement ce : cubes) {
                if (!ce.isJsonObject()) continue;
                readCube(ce.getAsJsonObject(), bone, boneName, chain, faces, uvSpace);
            }
        }
        return faces;
    }

    /** 从当前骨骼向上遍历 parent 链，构建从内到外的变换列表。 */
    private List<GroupTransform> buildChain(String boneName, JsonObject bone, Map<String, JsonObject> boneMap) {
        List<GroupTransform> chain = new ArrayList<>();
        // 当前骨骼自身的变换
        chain.add(boneTransform(bone));
        // 向上遍历 parent
        String parent = text(bone, "parent", null);
        int guard = 0;
        while (parent != null && guard++ < 64) {
            JsonObject parentBone = boneMap.get(parent);
            if (parentBone == null) break;
            chain.add(boneTransform(parentBone));
            parent = text(parentBone, "parent", null);
        }
        return chain;
    }

    /**
     * geo.json 的欧拉角轴序。Blockbench 导出用 {@code THREE.Euler} 的 {@code 'ZYX'}，
     * GeckoLib 烘焙时也是 {@code rotationZYX} / 连乘 {@code Rz·Ry·Rx}（{@code RenderUtil#rotateMatrixAroundBone}）。
     */
    private static final String GEO_ROTATION_ORDER = ObjMath.ORDER_ZYX;

    /**
     * 把 {@code .geo.json} 里写死的欧拉角换算成本库内部角度：{@code (-x, +y, -z)}，
     * 需与 {@link #GEO_ROTATION_ORDER} 一起使用。
     *
     * <p><b>依据</b>（不是推文档，是 {@code .ref/probe/BoneSpaceProbe} 对真实 GeckoLib 4.9.3 jar
     * 逐骨骼比对定案的）：GeckoLib 在烘焙期就把文件角度取了反
     * （{@code BakedModelFactory$Builtin#constructBone}：{@code updateRotation(-rx, -ry, +rz)}；
     * {@code #constructCube} 同表），并把骨骼的 {@code pivot} 与 {@code origin} 的 X 分量取反。
     * 取反后它的整条骨骼链恰好是本库链关于 {@code MX = diag(-1,1,1)} 的共轭：
     * {@code C_gl = MX · C_ours · MX}（探针输出 {@code 8 of 8 bone chains are the X-mirror conjugate}）。
     *
     * <p>本库把顶点停在 {@code .geo.json} 自己的数值空间（不做 X 镜像，见类注释），因此这里
     * <b>只</b>把角度按 GeckoLib 的符号取回，{@code pivot} / {@code origin} / {@code position} /
     * {@code scale} 一律保持文件原值；剩下那个常量 {@code MX} 由消费方（实体桥的
     * {@code ModelSpace}）施加。角度必须先经本方法再交给 {@link #GEO_ROTATION_ORDER}，
     * 两者缺一不可（只改轴序或只改符号都凑不出常量镜像）。
     *
     * @return 与入参同长的新数组；{@code null} 或全零时原样返回（保持「无旋转」的短路径）
     */
    @Nullable
    private static float[] geoRotation(@Nullable float[] fileDegrees) {
        if (fileDegrees == null
                || (fileDegrees[0] == 0.0F && fileDegrees[1] == 0.0F && fileDegrees[2] == 0.0F)) {
            return fileDegrees;
        }
        return new float[]{-fileDegrees[0], fileDegrees[1], -fileDegrees[2]};
    }

    private static GroupTransform boneTransform(JsonObject bone) {
        float[] pivot = floats(bone, "pivot", 3);
        float[] rotation = geoRotation(floats(bone, "rotation", 3));
        // geo.json 的 pivot 是旋转锚点，没有 translate/scale
        // 用 origin=pivot, rotation, translate=null, scale=null
        return new GroupTransform(
                pivot != null ? pivot : new float[]{0, 0, 0},
                rotation,
                null,
                null,
                GEO_ROTATION_ORDER
        );
    }

    // ------------------------------------------------------------------
    // bones → Skeleton
    // ------------------------------------------------------------------

    /**
     * 骨骼表 → 骨架。
     *
     * <p>绑定姿态逐骨骼取 {@code pivot} + {@code rotation}，与 {@link #boneTransform}
     * 烘焙顶点时用的变换同构（同为 {@link #GEO_ROTATION_ORDER} 轴序、同过 {@link #geoRotation}
     * 换符号、同为 {@code T(pivot)·R·S·T(-pivot)}），所以 {@link Skeleton} 算出的逆绑定矩阵能精确
     * 抵消已烘进顶点的绑定变换，动画不会错位。
     *
     * <p>{@link Skeleton.Builder} 要求「先父后子」，而 {@code bones[]} 不保证顺序，
     * 故先重排；自引用 / 环 / 父不存在的挂到根，不抛异常。
     *
     * @return 无可用骨骼时返回 {@code null}
     */
    @Nullable
    static Skeleton buildSkeleton(Map<String, JsonObject> boneMap, ObjParseOptions options) {
        if (boneMap.isEmpty()) {
            return null;
        }
        Skeleton.Builder builder = Skeleton.builder().rotationOrder(GEO_ROTATION_ORDER);
        Set<String> added = new HashSet<>();
        for (String name : orderParentsFirst(boneMap)) {
            JsonObject bone = boneMap.get(name);
            String parent = parentOf(bone, boneMap);
            if (parent != null && !added.contains(parent)) {
                // 环里的骨骼挂根：Builder 见「父尚未添加」会直接抛，宁可少一层父子关系也不能炸掉整副骨架
                parent = null;
            }
            float[] pivot = floats(bone, "pivot", 3);
            float[] rotation = geoRotation(floats(bone, "rotation", 3));
            // 顶点在 build() 里乘 options.scale()、加 offset，并在 convertToMinecraftSpace 时翻 Z。
            // pivot 是绝对锚点，必须进入同一空间，否则旋转会绕文件单位里的点，子骨骼脱离父骨骼。
            ModelSpace.Space space = ModelSpace.Space.of(options);
            Vector3f pivotModel = pivot == null ? null : space.point(pivot[0], pivot[1], pivot[2]);
            Vector3f rotEuler = rotation == null ? new Vector3f() : new Vector3f(rotation[0], rotation[1], rotation[2]);
            if (space.mirrorZ()) {
                rotEuler.x = -rotEuler.x;
                rotEuler.y = -rotEuler.y;
            }
            builder.bone(name, parent,
                    new Vector3f(),
                    rotEuler,
                    new Vector3f(1.0F, 1.0F, 1.0F),
                    pivotModel);
            added.add(name);
        }
        Skeleton skeleton = builder.build();
        ModelSpace.remember(skeleton, options);
        return skeleton;
    }

    /** 把骨骼重排成「先父后子」；环上的成员留到最后，由调用方挂根。 */
    private static List<String> orderParentsFirst(Map<String, JsonObject> boneMap) {
        List<String> ordered = new ArrayList<>(boneMap.size());
        Set<String> placed = new HashSet<>();
        boolean progress = true;
        while (progress && ordered.size() < boneMap.size()) {
            progress = false;
            for (String name : boneMap.keySet()) {
                if (placed.contains(name)) {
                    continue;
                }
                String parent = parentOf(boneMap.get(name), boneMap);
                if (parent == null || placed.contains(parent)) {
                    ordered.add(name);
                    placed.add(name);
                    progress = true;
                }
            }
        }
        for (String name : boneMap.keySet()) {
            if (!placed.contains(name)) {
                ordered.add(name);
            }
        }
        return ordered;
    }

    /** 有效父名；缺省、自引用、父不在表中的均返回 {@code null}（挂根）。 */
    @Nullable
    private static String parentOf(JsonObject bone, Map<String, JsonObject> boneMap) {
        String parent = text(bone, "parent", null);
        if (parent == null || parent.equals(text(bone, "name", null)) || !boneMap.containsKey(parent)) {
            return null;
        }
        return parent;
    }

    // ------------------------------------------------------------------
    // cube 解析
    // ------------------------------------------------------------------

    private static void readCube(JsonObject cube, JsonObject bone, String boneName, List<GroupTransform> chain,
                                 List<RawFace> out, UvSpace uvSpace) {
        float[] origin = floats(cube, "origin", 3);
        float[] size = floats(cube, "size", 3);
        if (origin == null || size == null) {
            ObjLog.debug("geo.json cube 缺 origin/size，跳过");
            return;
        }
        // inflate：单位为 1/16 格，三个轴同值各向外扩；cube 缺省时继承骨骼上的同名值。
        // 它只动几何，不参与 UV 展开（Bedrock 语义：贴图矩形按原始 size 算）。
        float inflate = floatOr(cube, "inflate", floatOr(bone, "inflate", 0.0F));
        float x0 = origin[0] - inflate;
        float y0 = origin[1] - inflate;
        float z0 = origin[2] - inflate;
        float x1 = origin[0] + size[0] + inflate;
        float y1 = origin[1] + size[1] + inflate;
        float z1 = origin[2] + size[2] + inflate;

        // 逐 cube 旋转（可选）
        List<GroupTransform> fullChain = chain;
        float[] cubePivot = floats(cube, "pivot", 3);
        float[] cubeRot = geoRotation(floats(cube, "rotation", 3));
        if (cubeRot != null && (cubeRot[0] != 0 || cubeRot[1] != 0 || cubeRot[2] != 0)) {
            fullChain = new ArrayList<>(chain.size() + 1);
            // 缺 pivot 时取未 inflate 的盒中心，免得锚点随 inflate 漂移
            float[] p = cubePivot != null ? cubePivot : new float[]{
                    origin[0] + size[0] * 0.5F, origin[1] + size[1] * 0.5F, origin[2] + size[2] * 0.5F};
            fullChain.add(new GroupTransform(p, cubeRot, null, null, GEO_ROTATION_ORDER));
            fullChain.addAll(chain);
        }

        // uv 三态：数组＝盒展开（导出端只写一个偏移，六面矩形由消费方算）；
        // 对象＝逐面矩形；缺省＝整张贴图
        JsonElement uvElement = cube.get("uv");
        boolean boxUv = uvElement != null && uvElement.isJsonArray();
        float[] boxOffset = boxUv ? floatsOf(uvElement, 2) : null;
        if (boxUv && boxOffset == null) {
            ObjLog.debug("geo.json cube 的 uv 数组读不出 [u,v]，按整张图处理");
            boxUv = false;
        }
        JsonObject faceUv = uvElement != null && uvElement.isJsonObject() ? uvElement.getAsJsonObject() : null;
        // mirror 只取 cube 上写死的值（骨骼级那份 GeckoLib 存下后从未参与烘焙）。它并不「把矩形
        // 翻过来」，而是决定「要不要把 GeckoLib 默认的 U 端互换抹掉」，顺带换 west/east ring。
        boolean mirror = booleanFlag(cube, "mirror", false);
        float sx = floorSize(size[0]);
        float sy = floorSize(size[1]);
        float sz = floorSize(size[2]);

        for (int fi = 0; fi < CUBE_FACES.length; fi++) {
            String dir = CUBE_FACES[fi];
            float u0;
            float v0;
            float uSize;
            float vSize;
            int rotation = ROT_NONE;
            if (boxUv) {
                float[] rect = boxRect(fi, boxOffset[0], boxOffset[1], sx, sy, sz);
                if (rect == null) {
                    // 展开后面积为 0（薄板的侧面），本来就采不到像素
                    continue;
                }
                u0 = rect[0];
                v0 = rect[1];
                uSize = rect[2];
                vSize = rect[3];
            } else if (faceUv != null) {
                JsonObject faceUvObj = objectOrNull(faceUv, dir);
                if (faceUvObj == null) {
                    // 该面没有 UV 定义，跳过（不渲染）
                    continue;
                }
                float[] pos = floats(faceUvObj, "uv", 2);
                float[] faceSize = floats(faceUvObj, "uv_size", 2);
                if (pos != null && faceSize != null) {
                    u0 = pos[0];
                    v0 = pos[1];
                    uSize = faceSize[0];
                    vSize = faceSize[1];
                } else {
                    u0 = 0.0F;
                    v0 = 0.0F;
                    uSize = uvSpace.width;
                    vSize = uvSpace.height;
                }
                rotation = uvRotation(faceUvObj);
            } else {
                u0 = 0.0F;
                v0 = 0.0F;
                uSize = uvSpace.width;
                vSize = uvSpace.height;
            }
            if (uSize == 0.0F || vSize == 0.0F) {
                continue;
            }

            // GeckoLib 的 ring 落在哪个平面 + 四个槽位的 UV，见 planeOfRing / ringUv
            int plane = planeOfRing(fi, mirror, boxUv);
            float[] corners = cornersOf(plane, x0, y0, z0, x1, y1, z1);
            float[] slots = ringUv(rotation, u0, v0, uSize, vSize, mirror);
            int[] perm = RING_PERM[plane];
            float[] uvs = new float[8];
            for (int i = 0; i < 4; i++) {
                uvs[i * 2] = slots[perm[i] * 2];
                uvs[i * 2 + 1] = slots[perm[i] * 2 + 1];
            }
            float[] xyz = new float[12];
            for (int i = 0; i < 4; i++) {
                float[] dst = applyChain(new float[]{corners[i * 3], corners[i * 3 + 1], corners[i * 3 + 2]}, fullChain);
                xyz[i * 3] = dst[0];
                xyz[i * 3 + 1] = dst[1];
                xyz[i * 3 + 2] = dst[2];
            }
            out.add(new RawFace(xyz, uvs, 4, 0, false, boneName, boneName));
        }
    }

    /** GeckoLib {@code FaceUV.Rotation} 的四个枚举值，按下标直接查表。 */
    private static final int ROT_NONE = 0;
    private static final int ROT_CW90 = 1;
    private static final int ROT_CW180 = 2;
    private static final int ROT_CW270 = 3;

    /**
     * 我们的角点表（按平面）里第 i 个角对应 GeckoLib ring 的第几个槽位。
     * 侧面 ring（西 / 东 / 前 / 后）与顶底 ring 的起算角不同，各自一种置换。
     */
    private static final int[][] RING_PERM = {
            {2, 1, 0, 3}, // down
            {2, 1, 0, 3}, // up
            {0, 3, 2, 1}, // north
            {0, 3, 2, 1}, // south
            {0, 3, 2, 1}, // west（x0 平面）
            {0, 3, 2, 1}, // east（x1 平面）
    };

    /**
     * GeckoLib 烘焙 cube 时先把整个盒沿 X 镜像（{@code origin.x = -(origin.x + size.x) / 16}），
     * 于是它 WEST ring 落在盒的模型 -X 面，换回文件数值就是 +X 面。顶点位置我们照原值取，
     * 因此只需把 ring 换到对应平面；顶 / 底 ring 只在「逐面 uv + mirror」时互换（盒展开分支不换）。
     */
    private static int planeOfRing(int slot, boolean mirror, boolean boxUv) {
        return switch (slot) {
            case FACE_WEST -> mirror ? FACE_WEST : FACE_EAST;
            case FACE_EAST -> mirror ? FACE_EAST : FACE_WEST;
            case FACE_UP -> mirror && !boxUv ? FACE_DOWN : FACE_UP;
            case FACE_DOWN -> mirror && !boxUv ? FACE_UP : FACE_DOWN;
            default -> slot;
        };
    }

    /** 某个平面的四个角点（顺序与绕序跟 {@link BbModelParser} 的 cube 面一致）。 */
    private static float[] cornersOf(int plane, float x0, float y0, float z0, float x1, float y1, float z1) {
        return switch (plane) {
            case FACE_DOWN -> new float[]{x0, y0, z1, x0, y0, z0, x1, y0, z0, x1, y0, z1};
            case FACE_UP -> new float[]{x0, y1, z0, x0, y1, z1, x1, y1, z1, x1, y1, z0};
            case FACE_NORTH -> new float[]{x1, y1, z0, x1, y0, z0, x0, y0, z0, x0, y1, z0};
            case FACE_SOUTH -> new float[]{x0, y1, z1, x0, y0, z1, x1, y0, z1, x1, y1, z1};
            case FACE_WEST -> new float[]{x0, y1, z0, x0, y0, z0, x0, y0, z1, x0, y1, z1};
            default -> new float[]{x1, y1, z1, x1, y0, z1, x1, y0, z0, x1, y1, z0};
        };
    }

    /**
     * 一个 ring 四个槽位的 UV（像素，顺序 t0..t3）。GeckoLib 的排布是
     * {@code (u,v) (uWidth,v) (uWidth,vHeight) (u,vHeight)}，并且只有 {@code mirror == true}
     * 才按矩形原序给 U——不 mirror 时先把 U 的两端互换（等于把整个盒 X 镜像后还保持贴图跟面走）。
     * {@code uv_rotation} 在此基础上再置换一次，只在逐面形态里生效。
     */
    private static float[] ringUv(int rotation, float u0, float v0, float uSize, float vSize, boolean mirror) {
        float nearU = u0;
        float farU = u0 + uSize;
        if (!mirror) {
            float swap = nearU;
            nearU = farU;
            farU = swap;
        }
        float nearV = v0;
        float farV = v0 + vSize;
        return switch (rotation) {
            case ROT_CW90 -> new float[]{farU, nearV, farU, farV, nearU, farV, nearU, nearV};
            case ROT_CW180 -> new float[]{farU, farV, nearU, farV, nearU, nearV, farU, nearV};
            case ROT_CW270 -> new float[]{nearU, farV, nearU, nearV, farU, nearV, farU, farV};
            default -> new float[]{nearU, nearV, farU, nearV, farU, farV, nearU, farV};
        };
    }

    /**
     * 盒展开（box_uv）某个面槽位的矩形，照搬 {@code BakedModelFactory.Builtin#buildQuad} 的
     * switch（它跟 Blockbench {@code Cube.updateUV} 的 face_list 逐矩形等价）：
     * <pre>
     * [     ][ up ][ down ][      ]   ← 第一行，高 sz
     * [east ][north][ west ][south]   ← 第二行，高 sy
     * </pre>
     * 尺寸先向下取整（{@code Format.box_uv_float_size} 对 Bedrock 格式未开，GeckoLib 侧
     * 同样无条件 {@code Math.floor}）；down 的 v 轴从远端起算，所以 {@code vSize} 为负。
     * 面积为 0 时返回 {@code null}，由调用方跳过。
     */
    @Nullable
    private static float[] boxRect(int slot, float u, float v, float sx, float sy, float sz) {
        return switch (slot) {
            case FACE_WEST -> new float[]{u + sz + sx, v + sz, sz, sy};
            case FACE_EAST -> new float[]{u, v + sz, sz, sy};
            case FACE_NORTH -> new float[]{u + sz, v + sz, sx, sy};
            case FACE_SOUTH -> new float[]{u + sz + sx + sz, v + sz, sx, sy};
            case FACE_UP -> new float[]{u + sz, v, sx, sz};
            case FACE_DOWN -> new float[]{u + sz + sx, v + sz, sx, -sz};
            default -> null;
        };
    }

    /**
     * GeckoLib {@code FaceUV.Rotation.fromValue}：先按 {@code value % 360 / 90} 取（Java 的取余
     * 保留符号），越界就当脏值——记一条 error 后按绝对值向下取整到 90 的倍数重算。
     */
    private static int uvRotation(JsonObject face) {
        int value = intOr(face, "uv_rotation", 0);
        int index = value % 360 / 90;
        if (index >= ROT_NONE && index <= ROT_CW270) {
            return index;
        }
        int rounded = (int) Math.floor(Math.abs((float) value) / 90.0F) * 90;
        ObjLog.debug("geo.json 面给了非法的 uv_rotation " + value + "，按 GeckoLib 的容错取 " + rounded);
        return rounded % 360 / 90;
    }

    /** Bedrock 的盒展开尺寸只取整（Blockbench 额外加了一个 1e-7 兼容浮点误差）。 */
    private static float floorSize(float v) {
        return (float) Math.floor(v + 1.0E-7F);
    }

    /** 只接布尔与数字的取值开关；写成别的类型当缺省，不让一个脏字段弄挂整个解析。 */
    private static boolean booleanFlag(JsonObject holder, String key, boolean fallback) {
        JsonElement e = holder.get(key);
        if (e == null || !e.isJsonPrimitive()) {
            return fallback;
        }
        try {
            return e.getAsBoolean();
        } catch (RuntimeException malformed) {
            return fallback;
        }
    }
}
