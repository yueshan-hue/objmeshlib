package net.objmeshlib.internal.bb;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import net.minecraft.resources.ResourceLocation;
import net.objmeshlib.api.ObjParseException;
import net.objmeshlib.api.ObjParseOptions;
import net.objmeshlib.api.math.ObjMath;
import net.objmeshlib.api.mesh.ObjGeometry;
import net.objmeshlib.api.mesh.ObjMaterial;
import net.objmeshlib.api.mesh.ObjMaterialGroup;
import net.objmeshlib.internal.mesh.VertexTable;
import net.objmeshlib.internal.util.ObjLog;
import org.jetbrains.annotations.Nullable;
import org.joml.Quaternionf;
import org.joml.Vector3f;

import java.io.IOException;
import java.io.Reader;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.jetbrains.annotations.ApiStatus;

/**
 * Blockbench {@code .bbmodel} 工程文件的几何加载器（内部实现）。
 *
 * <p>本类只做「几何 + 分组 + 贴图归属」，产出与 OBJ 完全一致的 {@link ObjGeometry}，
 * 因此下游的装箱 / VBO / 渲染提交一行都不用改。内嵌 base64 贴图的解码与注册在
 * {@link BbTextureStore}；内嵌动画（{@code animations[].animators}）由
 * {@link BbAnimationLoader} 在同一趟里解成骨骼 + 剪辑，挂在返回的 {@code ObjGeometry} 上。
 *
 * <h2>读过的真实字段（Blockbench 4.10 / 5.0，free 与 bedrock 工程混存）</h2>
 * <ul>
 *     <li>{@code resolution.width/height}：工程 UV 空间（像素）；
 *         {@code textures[].uv_width/uv_height} 存在时优先用它归一化。</li>
 *     <li>{@code elements[]}：{@code type:"cube"} 用 {@code from/to/origin/rotation/faces{方向}.uv}；
 *         {@code type:"mesh"}（多边形网格）用 {@code vertices{"v0":[x,y,z]}} +
 *         {@code faces{"f0":{vertices:["v19","v0","v1"],uv:{顶点名:[u,v]},texture:0}}}。</li>
 *     <li><b>层级在 {@code outliner} 里，不在 {@code groups} 里</b>：
 *         {@code groups[].children} 实测恒为空数组，父子关系只写在上层的
 *         {@code outliner} 树（子节点既可以是 uuid 字符串，也可以是内联对象）。</li>
 *     <li>{@code groups[]} 提供分组自身的 {@code origin / rotation / translate /
 *         bedrock_binding / visibility / export / shade}。</li>
 * </ul>
 *
 * <h2>容错</h2>
 * 字段缺失一律降级而不是报错：没有 {@code outliner} 就把所有元素当平铺；
 * 没有 {@code uv} 就给 (0.5, 0.5)；{@code box_uv:true}（盒展开 UV）无需自己展开——
 * Blockbench 存工程时会把展开结果写进 {@code faces[].uv}，这里直接采用并记 debug。{@code geo.json}
 * 一侧才需要真正展开（导出件只留 {@code uv:[u,v]} 偏移），见 {@code GeoJsonParser} 的 unfoldBoxUv。
 * 单个文件失败由 {@code MeshManagerImpl} 隔离。
 */
@ApiStatus.Internal
public final class BbModelParser {
    /** cube 的六个面名（与 Blockbench / 原版方块模型一致）。 */
    static final String[] CUBE_FACES = {"down", "up", "north", "south", "west", "east"};

    /** 一条待发射的面：BB 模型空间角点 + 像素 UV + 材质/骨骼归属。 */
    static final class RawFace {
        final float[] xyz;      // size * 3
        final float[] uv;       // size * 2，像素
        final int cornerCount;
        final int texture;
        final boolean smooth;
        final String groupKey;
        @Nullable
        final String bone;

        RawFace(float[] xyz, float[] uv, int cornerCount, int texture, boolean smooth, String groupKey, @Nullable String bone) {
            this.xyz = xyz;
            this.uv = uv;
            this.cornerCount = cornerCount;
            this.texture = texture;
            this.smooth = smooth;
            this.groupKey = groupKey;
            this.bone = bone;
        }
    }

    /**
     * 一层分组/元素变换。
     *
     * <p>Blockbench 的语义是「以 {@code origin} 为锚点做缩放与旋转，再整体平移」：
     * 元素上只有 {@code origin / rotation / stretch}（另有 {@code inflate}，此处忽略），
     * {@code translate} 只写在分组上（实测 4.10/5.0 的分组也不写 translate，仅有
     * {@code origin / rotation}，保留读取是为了兼容带骨骼位移的导出件）。
     *
     * <p>{@code rotationOrder}：Blockbench 里所有网格的 {@code THREE.Euler.order} 都是
     * {@code 'ZYX'}（已在运行时逐个确认 {@code Group.all[0].mesh.rotation.order} 与
     * {@code Cube} 的 mesh），而 {@code .bbmodel} 几乎从不写 {@code rotation_order}
     * （本地 645 个工程 0 处）。因此默认值是 {@code zyx}，不是本库 OBJ 路径用的 {@code xyz}；
     * 单轴旋转两者等价，多轴旋转不区分就会算错。
     */
    record GroupTransform(float[] origin, float[] rotation, float[] translate, float[] scale, String rotationOrder) {
        /** {@code .bbmodel} 的默认轴序。 */
        static final GroupTransform IDENTITY = new GroupTransform(
                new float[3], new float[3], new float[3], new float[]{1.0F, 1.0F, 1.0F}, ObjMath.ORDER_ZYX);

        static GroupTransform of(JsonObject o) {
            String order = text(o, "rotation_order", null);
            if (order == null) {
                order = text(o, "euler_order", ObjMath.ORDER_ZYX);
            }
            return new GroupTransform(floats(o, "origin", 3), floats(o, "rotation", 3),
                    floats(o, "translate", 3), floats(o, "scale", 3), order);
        }

        /**
         * 兼容旧的四参写法：{@code .geo.json} / Java model 沿用本库既有约定（XYZ），
         * 只有 {@code .bbmodel} 才需要显式给出 ZYX。
         */
        GroupTransform(float[] origin, float[] rotation, float[] translate, float[] scale) {
            this(origin, rotation, translate, scale, ObjMath.ORDER_XYZ);
        }

        boolean isIdentity() {
            return (origin == null || (origin[0] == 0.0F && origin[1] == 0.0F && origin[2] == 0.0F))
                    && (rotation == null || (rotation[0] == 0.0F && rotation[1] == 0.0F && rotation[2] == 0.0F))
                    && (translate == null || (translate[0] == 0.0F && translate[1] == 0.0F && translate[2] == 0.0F))
                    && (scale == null || (scale[0] == 1.0F && scale[1] == 1.0F && scale[2] == 1.0F));
        }
    }

    /** 贴图登记处；{@code null} 表示只要几何（贴图一律走白图），见 {@link BbTextureStore}。 */
    @Nullable
    private final BbTextureStore textures;

    public BbModelParser() {
        this(null);
    }

    public BbModelParser(@Nullable BbTextureStore textures) {
        this.textures = textures;
    }

    /**
     * 从 {@code .reader} 解析。
     *
     * @param source 缓存 key（磁盘加载时会是一个合成的 {@code objmeshlib:dev/...} id）
     */
    @Nullable
    public ObjGeometry parse(ResourceLocation source, Reader reader, ObjParseOptions options) throws IOException {
        JsonElement root;
        try {
            root = JsonParser.parseReader(reader);
        } catch (RuntimeException e) {
            throw new ObjParseException("bbmodel 不是合法 JSON", source, e);
        }
        if (!root.isJsonObject()) {
            throw new ObjParseException("bbmodel 顶层不是对象", source);
        }
        return parse(source, root.getAsJsonObject(), options);
    }

    public ObjGeometry parse(ResourceLocation source, JsonObject root, ObjParseOptions options) {
        UvSpace uvSpace = UvSpace.from(root, source, textures);
        Hierarchy hierarchy = Hierarchy.read(root);
        Map<String, JsonObject> elementIndex = indexElements(root);
        // 内嵌动画先扫一遍：它会给被直接动画的元素登记骨骼，几何收集要按同一套骨骼名绑面
        BbAnimationLoader.Result animation = BbAnimationLoader.load(root, hierarchy, elementIndex, options);
        List<RawFace> faces = collectFaces(root, hierarchy, uvSpace, animation.directElements());
        if (animation.isEmpty()) {
            return build(source, options, faces, uvSpace);
        }
        // 记录骨架所在的烘焙空间，供外部自定义动画 JSON 绑定到本模型时换算单位。
        ModelSpace.remember(animation.skeleton(), options);
        return build(source, options, faces, uvSpace, new net.objmeshlib.api.anim.AnimationResource(
                source, animation.skeleton(), animation.clips()));
    }

    /** 元素 {@code uuid -> 元素 JSON}，供动画装载器回查被直接动画的元素变换。 */
    private static Map<String, JsonObject> indexElements(JsonObject root) {
        Map<String, JsonObject> out = new LinkedHashMap<>();
        JsonArray elements = arrayOrNull(root, "elements");
        if (elements == null) {
            return out;
        }
        for (JsonElement element : elements) {
            if (!element.isJsonObject()) {
                continue;
            }
            JsonObject o = element.getAsJsonObject();
            String uuid = text(o, "uuid", null);
            if (uuid != null) {
                out.put(uuid, o);
            }
        }
        return out;
    }

    // ------------------------------------------------------------------
    // 收集面
    // ------------------------------------------------------------------

    private List<RawFace> collectFaces(JsonObject root, Hierarchy hierarchy, UvSpace uvSpace, Set<String> directBones) {
        List<RawFace> faces = new ArrayList<>();
        JsonArray elements = arrayOrNull(root, "elements");
        if (elements == null) {
            ObjLog.warn("bbmodel 没有 elements 数组，跳过：{}", root.has("name") ? root.get("name") : "?");
            return faces;
        }
        int skipped = 0;
        for (JsonElement element : elements) {
            if (!element.isJsonObject()) {
                continue;
            }
            JsonObject cube = element.getAsJsonObject();
            if (!isExported(cube)) {
                skipped++;
                continue;
            }
            String name = text(cube, "name", "element");
            String uuid = text(cube, "uuid", null);
            GroupTransform self = GroupTransform.of(cube);
            List<GroupTransform> chain = hierarchy.ancestors(uuid);
            // 从内到外：元素自身 → 父分组 → …… → 根分组
            List<GroupTransform> full = new ArrayList<>(chain.size() + 1);
            full.add(self);
            full.addAll(chain);
            boolean smooth = bool(cube, "shade", true);
            String bone = hierarchy.bone(uuid, directBones);

            if ("mesh".equals(text(cube, "type", "cube"))) {
                readMesh(cube, name, full, smooth, bone, faces, uvSpace);
            } else {
                readCube(cube, name, full, smooth, bone, faces, uvSpace);
            }
        }
        if (skipped > 0) {
            ObjLog.debug("bbmodel 跳过 {} 个不可见 / 不导出的元素", skipped);
        }
        return faces;
    }

    /** 多边形网格：{@code vertices} 是名字→坐标的字典，{@code faces} 的名字顺序就是绕序。 */
    private static void readMesh(
            JsonObject element,
            String elementName,
            List<GroupTransform> chain,
            boolean shadeSmooth,
            @Nullable String bone,
            List<RawFace> out,
            UvSpace uvSpace
    ) {
        JsonObject vertexMap = objectOrNull(element, "vertices");
        JsonObject faceMap = objectOrNull(element, "faces");
        if (vertexMap == null || faceMap == null || vertexMap.size() == 0 || faceMap.size() == 0) {
            ObjLog.debug("元素 {} 没有可用的 vertices/faces，已跳过", elementName);
            return;
        }
        Map<String, float[]> positions = new LinkedHashMap<>();
        for (Map.Entry<String, JsonElement> entry : vertexMap.entrySet()) {
            float[] xyz = floatsOf(entry.getValue(), 3);
            if (xyz != null) {
                positions.put(entry.getKey(), xyz);
            }
        }
        for (Map.Entry<String, JsonElement> entry : faceMap.entrySet()) {
            if (!entry.getValue().isJsonObject()) {
                continue;
            }
            JsonObject face = entry.getValue().getAsJsonObject();
            JsonArray ring = arrayOrNull(face, "vertices");
            if (ring == null || ring.size() < 3) {
                continue;
            }
            JsonObject uv = objectOrNull(face, "uv");
            int size = ring.size();
            float[] xyz = new float[size * 3];
            float[] uvp = new float[size * 2];
            for (int i = 0; i < size; i++) {
                String key = ring.get(i).getAsString();
                float[] p = positions.get(key);
                if (p == null) {
                    ObjLog.warn("元素 {} 的面 {} 引用了不存在的顶点 {}", elementName, entry.getKey(), key);
                    return;
                }
                float[] dst = applyChain(p, chain);
                xyz[i * 3] = dst[0];
                xyz[i * 3 + 1] = dst[1];
                xyz[i * 3 + 2] = dst[2];
                float[] px = uv == null ? null : floatsOf(uv.get(key), 2);
                uvp[i * 2] = px == null ? uvSpace.midU() : px[0];
                uvp[i * 2 + 1] = px == null ? uvSpace.midV() : px[1];
            }
            out.add(new RawFace(xyz, uvp, size, intOr(face, "texture", -1),
                    bool(face, "shade", shadeSmooth), elementName, bone));
        }
    }

    /**
     * 立方体：{@code from}/{@code to} 给对角，六个面各自一段像素 UV。
     *
     * <p>角点顺序与角点↔UV 的对应表照抄原版方块模型 {@code BlockPart.Face} 顶点表
     * （BB 的 java_block / geckolib 导出与它同构）：每个角点按 {@code BlockPart} 的
     * 规范 UV（0 或 16）映射到贴图矩形的对应角。矩形必须保留 Blockbench 存储的原始
     * 顺序（{@code x1>x2} 表示该面 U 向镜像），不能塌成 min/max，否则镜像面会全部错位。
     * 已用 {@code wpn_sword_0012_geo.bbmodel} 进游戏与 Blockbench 比对校准。
     */
    private static void readCube(
            JsonObject element,
            String elementName,
            List<GroupTransform> chain,
            boolean shadeSmooth,
            @Nullable String bone,
            List<RawFace> out,
            UvSpace uvSpace
    ) {
        float[] from = floats(element, "from", 3);
        float[] to = floats(element, "to", 3);
        if (from == null || to == null) {
            ObjLog.debug("cube 元素 {} 缺 from/to，已跳过", elementName);
            return;
        }
        float x0 = Math.min(from[0], to[0]);
        float y0 = Math.min(from[1], to[1]);
        float z0 = Math.min(from[2], to[2]);
        float x1 = Math.max(from[0], to[0]);
        float y1 = Math.max(from[1], to[1]);
        float z1 = Math.max(from[2], to[2]);
        if (bool(element, "box_uv", false)) {
            // Blockbench 保存工程时总会把盒展开后的每面矩形写进 faces[].uv（已用
            // RA3_Soviet_Reactor 这类 box_uv 工程逐面核对），所以下面的 uv 已经是展开结果，
            // 不需要再按 uv_offset + size 自己铺一次。
            ObjLog.debug("cube 元素 {} 使用 box_uv，直接采用已烘焙的 faces[].uv", elementName);
        }
        JsonObject faces = objectOrNull(element, "faces");
        for (int f = 0; f < CUBE_FACES.length; f++) {
            String dir = CUBE_FACES[f];
            JsonObject face = faces == null ? null : objectOrNull(faces, dir);
            if (face == null && faces != null) {
                continue;
            }
            float[] rect = face == null ? null : floats(face, "uv", 4);
            int texture = face == null ? -1 : intOr(face, "texture", -1);
            float u1;
            float v1;
            float u2;
            float v2;
            if (rect == null) {
                u1 = 0.0F;
                v1 = 0.0F;
                u2 = uvSpace.width;
                v2 = uvSpace.height;
            } else {
                // 保留 Blockbench 的原始矩形顺序：x1>x2 / y1>y2 是刻意的 UV 镜像，
                // 一旦取 min/max 就会把镜像面还原成正向，导致 java_block/geckolib 导出错位。
                u1 = rect[0];
                v1 = rect[1];
                u2 = rect[2];
                v2 = rect[3];
            }
            // 角点顺序 = 从外侧逆时针；UV 顺序与之逐项对应（原版 BlockPart 的表）
            float[] corners;
            float[] uvs;
            switch (dir) {
                case "down" -> {
                    corners = new float[]{x0, y0, z1, x0, y0, z0, x1, y0, z0, x1, y0, z1};
                    uvs = new float[]{u2, v2, u2, v1, u1, v1, u1, v2};
                }
                case "up" -> {
                    corners = new float[]{x0, y1, z0, x0, y1, z1, x1, y1, z1, x1, y1, z0};
                    uvs = new float[]{u2, v1, u2, v2, u1, v2, u1, v1};
                }
                case "north" -> {
                    corners = new float[]{x1, y1, z0, x1, y0, z0, x0, y0, z0, x0, y1, z0};
                    uvs = new float[]{u1, v1, u1, v2, u2, v2, u2, v1};
                }
                case "south" -> {
                    corners = new float[]{x0, y1, z1, x0, y0, z1, x1, y0, z1, x1, y1, z1};
                    uvs = new float[]{u1, v1, u1, v2, u2, v2, u2, v1};
                }
                case "west" -> {
                    corners = new float[]{x0, y1, z0, x0, y0, z0, x0, y0, z1, x0, y1, z1};
                    uvs = new float[]{u2, v1, u2, v2, u1, v2, u1, v1};
                }
                default -> {
                    corners = new float[]{x1, y1, z1, x1, y0, z1, x1, y0, z0, x1, y1, z0};
                    uvs = new float[]{u2, v1, u2, v2, u1, v2, u1, v1};
                }
            }
            float[] xyz = new float[12];
            for (int i = 0; i < 4; i++) {
                float[] dst = applyChain(new float[]{corners[i * 3], corners[i * 3 + 1], corners[i * 3 + 2]}, chain);
                xyz[i * 3] = dst[0];
                xyz[i * 3 + 1] = dst[1];
                xyz[i * 3 + 2] = dst[2];
            }
            out.add(new RawFace(xyz, uvs, 4, texture, shadeSmooth, elementName, bone));
        }
    }

    /** 依次套用「元素自身 → 父分组 → …… → 根分组」。 */
    static float[] applyChain(float[] p, List<GroupTransform> chain) {
        float x = p[0];
        float y = p[1];
        float z = p[2];
        for (GroupTransform g : chain) {
            float[] r = applyTransform(x, y, z, g);
            x = r[0];
            y = r[1];
            z = r[2];
        }
        return new float[]{x, y, z};
    }

    static float[] applyTransform(float x, float y, float z, GroupTransform g) {
        float[] o = g.origin();
        float[] rot = g.rotation();
        float[] scl = g.scale();
        boolean hasRotation = rot != null && (rot[0] != 0.0F || rot[1] != 0.0F || rot[2] != 0.0F);
        boolean hasScale = scl != null && (scl[0] != 1.0F || scl[1] != 1.0F || scl[2] != 1.0F);
        if (!hasRotation && !hasScale) {
            float[] t = g.translate();
            return t == null
                    ? new float[]{x, y, z}
                    : new float[]{x + t[0], y + t[1], z + t[2]};
        }
        float px = x;
        float py = y;
        float pz = z;
        if (o != null) {
            px -= o[0];
            py -= o[1];
            pz -= o[2];
        }
        if (hasScale) {
            px *= scl[0];
            py *= scl[1];
            pz *= scl[2];
        }
        if (hasRotation) {
            Quaternionf q = ObjMath.eulerDegreesToQuaternion(rot[0], rot[1], rot[2], g.rotationOrder());
            // JOML 的 Quaternionf 没有「原地旋转 float[]」的重载，走 transform(x,y,z,dest)
            Vector3f v = q.transform(px, py, pz, new Vector3f());
            px = v.x;
            py = v.y;
            pz = v.z;
        }
        if (o != null) {
            px += o[0];
            py += o[1];
            pz += o[2];
        }
        float[] t = g.translate();
        if (t != null) {
            px += t[0];
            py += t[1];
            pz += t[2];
        }
        return new float[]{px, py, pz};
    }

    // ------------------------------------------------------------------
    // 发射顶点
    // ------------------------------------------------------------------

    static ObjGeometry build(ResourceLocation source, ObjParseOptions options, List<RawFace> faces, UvSpace uvSpace) {
        return build(source, options, faces, uvSpace, null);
    }

    static ObjGeometry build(
            ResourceLocation source,
            ObjParseOptions options,
            List<RawFace> faces,
            UvSpace uvSpace,
            @Nullable net.objmeshlib.api.anim.AnimationResource embeddedAnimation
    ) {
        boolean mirror = options.convertToMinecraftSpace();
        boolean flipV = options.flipUvV();
        float scale = options.scale();
        var offset = options.offset();

        // 1) 平滑法线：BB 的 shade:true 等价于 OBJ 的同一个平滑组（按位置平均）
        Long2ObjectOpenHashMap<Vector3f> smooth = null;
        Vector3f faceNormal = new Vector3f();
        for (RawFace face : faces) {
            if (!computeNormal(face, faceNormal)) {
                continue;
            }
            if (!face.smooth) {
                continue;
            }
            if (smooth == null) {
                smooth = new Long2ObjectOpenHashMap<>();
            }
            for (int i = 0; i < face.cornerCount; i++) {
                accumulate(smooth, posKey(face.xyz, i), faceNormal);
            }
        }

        VertexTable table = new VertexTable(options.deduplicate());
        Map<String, GroupAcc> accs = new LinkedHashMap<>();
        int rawPolygons = 0;
        for (RawFace face : faces) {
            if (face.cornerCount > 3) {
                rawPolygons++;
            }
            computeNormal(face, faceNormal);
            String key = face.groupKey + '\0' + face.texture + '\0' + face.bone;
            GroupAcc acc = accs.computeIfAbsent(key, k -> new GroupAcc(face.groupKey, face.texture, face.bone));

            int size = face.cornerCount;
            int[] ring = new int[size];
            for (int i = 0; i < size; i++) {
                float px = face.xyz[i * 3] * scale + offset.x;
                float py = face.xyz[i * 3 + 1] * scale + offset.y;
                float pz = face.xyz[i * 3 + 2] * scale + offset.z;
                Vector3f n;
                if (face.smooth && smooth != null) {
                    n = smooth.getOrDefault(posKey(face.xyz, i), faceNormal);
                } else {
                    n = faceNormal;
                }
                float nx = n.x;
                float ny = n.y;
                float nz = n.z;
                float length = (float) Math.sqrt(nx * nx + ny * ny + nz * nz);
                if (length > ObjMath.EPSILON) {
                    nx /= length;
                    ny /= length;
                    nz /= length;
                } else {
                    nx = 0.0F;
                    ny = 1.0F;
                    nz = 0.0F;
                }
                if (mirror) {
                    pz = -pz;
                    nz = -nz;
                }
                // 每张贴图可以有自己的 UV 尺度（padding / 不同分辨率时与工程级 resolution 分叉）
                float u = face.uv[i * 2] / uvSpace.widthFor(face.texture);
                float v = face.uv[i * 2 + 1] / uvSpace.heightFor(face.texture);
                if (flipV) {
                    v = 1.0F - v;
                }
                ring[i] = table.add(px, py, pz, nx, ny, nz, u, v);
            }
            for (int i = 2; i < size; i++) {
                acc.indices.add(ring[0]);
                if (mirror) {
                    acc.indices.add(ring[i]);
                    acc.indices.add(ring[i - 1]);
                } else {
                    acc.indices.add(ring[i - 1]);
                    acc.indices.add(ring[i]);
                }
            }
        }

        // 2) 材质按 texture 索引共享；内嵌 base64 的像素由 BbTextureStore 登记，这里只挂 id
        int textureCount = uvSpace.textureNames.size();
        Map<Integer, ObjMaterial> materials = new LinkedHashMap<>();
        for (int i = 0; i < textureCount; i++) {
            materials.put(i, bbMaterial(uvSpace.textureNames.get(i), options, uvSpace.idFor(i)));
        }
        ObjMaterial fallback = bbMaterial(null, options, null);

        List<ObjMaterialGroup> groups = new ArrayList<>();
        List<String> used = new ArrayList<>();
        int triangles = 0;
        for (GroupAcc acc : accs.values()) {
            if (acc.indices.size() == 0) {
                continue;
            }
            int[] indices = new int[acc.indices.size()];
            for (int i = 0; i < indices.length; i++) {
                indices[i] = acc.indices.get(i);
            }
            ObjMaterial material = acc.texture >= 0 ? materials.getOrDefault(acc.texture, fallback) : fallback;
            groups.add(new ObjMaterialGroup(uniqueName(used, acc.groupKey, acc.texture), material, indices, acc.bone));
            triangles += indices.length / 3;
        }
        float[] vertices = table.toFloatArray();
        ObjGeometry.Stats stats = new ObjGeometry.Stats(
                faces.size(), rawPolygons, triangles, table.vertexCount(), table.reused(), textureCount);
        if (groups.isEmpty()) {
            ObjLog.debug("bbmodel {} 未产生三角形（元素面 {} 条）", source, faces.size());
        }
        return new ObjGeometry(source, vertices, groups, VertexTable.computeBounds(vertices), stats, embeddedAnimation);
    }

    static ObjMaterial bbMaterial(@Nullable String name, ObjParseOptions options, @Nullable ResourceLocation colorTexture) {
        return new ObjMaterial(
                name == null || name.isEmpty() ? "bb:missing" : name,
                new org.joml.Vector4f(1.0F, 1.0F, 1.0F, 1.0F),
                new org.joml.Vector4f(0.0F, 0.0F, 0.0F, 1.0F),
                0.0F, 1.0F, colorTexture, null, options.doubleSided()
        );
    }

    static String uniqueName(List<String> used, String elementName, int texture) {
        String base = elementName == null || elementName.isEmpty() ? "tex" + texture : elementName + '#' + texture;
        String name = base;
        int suffix = 1;
        while (used.contains(name)) {
            name = base + '+' + suffix++;
        }
        used.add(name);
        return name;
    }

    /** 前三个角点叉积；退化面写入 (0,1,0) 并返回 false。 */
    static boolean computeNormal(RawFace face, Vector3f out) {
        if (face.cornerCount < 3) {
            out.set(0.0F, 1.0F, 0.0F);
            return false;
        }
        float ax = face.xyz[0];
        float ay = face.xyz[1];
        float az = face.xyz[2];
        float bx = face.xyz[3] - ax;
        float by = face.xyz[4] - ay;
        float bz = face.xyz[5] - az;
        float cx = face.xyz[6] - ax;
        float cy = face.xyz[7] - ay;
        float cz = face.xyz[8] - az;
        out.set(by * cz - bz * cy, bz * cx - bx * cz, bx * cy - by * cx);
        if (out.lengthSquared() < ObjMath.EPSILON) {
            out.set(0.0F, 1.0F, 0.0F);
            return false;
        }
        return out.normalize().lengthSquared() > 0.5F;
    }

    static void accumulate(Long2ObjectOpenHashMap<Vector3f> map, long key, Vector3f normal) {
        Vector3f acc = map.get(key);
        if (acc == null) {
            map.put(key, new Vector3f(normal));
        } else {
            acc.add(normal);
        }
    }

    /** 三个坐标各取 21 位打包成一个 long（模型尺度在 1/16 缩放后远够用）。 */
    static long posKey(float[] xyz, int corner) {
        int o = corner * 3;
        long x = (long) Math.round(xyz[o] * 1000.0F) & 0x1F_FFFFL;
        long y = (long) Math.round(xyz[o + 1] * 1000.0F) & 0x1F_FFFFL;
        long z = (long) Math.round(xyz[o + 2] * 1000.0F) & 0x1F_FFFFL;
        return (x << 42) | (y << 21) | z;
    }

    // ------------------------------------------------------------------
    // JSON 小工具
    // ------------------------------------------------------------------

    /** UV 空间（归一化除数）+ 逐贴图的尺寸与 id。 */
    static final class UvSpace {
        float width = 16.0F;
        float height = 16.0F;
        final List<String> textureNames = new ArrayList<>();
        /** 与 {@link #textureNames} 等长；元素是 {@code null} 表示该下标没有可用贴图。 */
        final List<ResourceLocation> textureIds = new ArrayList<>();
        /** 与 {@link #textureNames} 等长；{@code null} 表示该贴图没写 uv_*，退回工程级尺寸。 */
        final List<float[]> textureSizes = new ArrayList<>();

        float midU() {
            return this.width * 0.5F;
        }

        float midV() {
            return this.height * 0.5F;
        }

        /** 面引用的贴图越界 / 没登记时一律用工程级 resolution，不抛异常。 */
        float widthFor(int index) {
            float[] size = sizeFor(index);
            return size == null ? this.width : size[0];
        }

        float heightFor(int index) {
            float[] size = sizeFor(index);
            return size == null ? this.height : size[1];
        }

        @Nullable
        float[] sizeFor(int index) {
            return index >= 0 && index < this.textureSizes.size() ? this.textureSizes.get(index) : null;
        }

        @Nullable
        ResourceLocation idFor(int index) {
            return index >= 0 && index < this.textureIds.size() ? this.textureIds.get(index) : null;
        }

        static UvSpace from(JsonObject root, @Nullable ResourceLocation source, @Nullable BbTextureStore store) {
            UvSpace space = new UvSpace();
            JsonObject resolution = objectOrNull(root, "resolution");
            if (resolution != null) {
                space.width = Math.max(1.0F, floatOr(resolution, "width", 16.0F));
                space.height = Math.max(1.0F, floatOr(resolution, "height", 16.0F));
            }
            JsonArray textures = arrayOrNull(root, "textures");
            if (textures != null) {
                for (JsonElement texture : textures) {
                    int index = space.textureNames.size();
                    if (texture.isJsonObject()) {
                        JsonObject o = texture.getAsJsonObject();
                        // 贴图自身的 uv_width/uv_height 才是该面的 UV 真实尺度（padding 时两者会分叉）
                        if (o.has("uv_width") && o.has("uv_height")) {
                            float uw = Math.max(1.0F, floatOr(o, "uv_width", space.width));
                            float vh = Math.max(1.0F, floatOr(o, "uv_height", space.height));
                            space.textureSizes.add(new float[]{uw, vh});
                            // 同时更新工程级默认：保持与旧行为一致（多贴图尺寸不同时以最后一条为准）
                            space.width = uw;
                            space.height = vh;
                        } else {
                            space.textureSizes.add(null);
                        }
                        space.textureNames.add(text(o, "name", "tex" + index));
                        space.textureIds.add(store == null ? null : store.resolve(source, index, o));
                    } else {
                        space.textureSizes.add(null);
                        space.textureNames.add("tex" + index);
                        space.textureIds.add(null);
                    }
                }
            }
            return space;
        }
    }

    /** {@code outliner} 树 + {@code groups[]} 变换表，同时负责骨骼命名与层级顺序。 */
    static final class Hierarchy {
        private final Map<String, String> parentOf = new LinkedHashMap<>();
        private final Map<String, GroupTransform> transformOf = new LinkedHashMap<>();
        /** uuid → 分组显示名（{@code bedrock_binding} 优先，否则 {@code name}）。 */
        private final Map<String, String> displayOf = new LinkedHashMap<>();
        /** uuid → 唯一骨骼名（保证非空且不重复，动画轨道按它索引）。 */
        private final Map<String, String> boneOf = new LinkedHashMap<>();
        private final Set<String> groupUuids = new LinkedHashSet<>();
        /** 父先于子（与 {@code Skeleton.Builder} 的硬约束一致）。 */
        private final List<String> orderedGroups = new ArrayList<>();
        private final List<String> usedBones = new ArrayList<>();

        static Hierarchy read(JsonObject root) {
            Hierarchy h = new Hierarchy();
            JsonArray groups = arrayOrNull(root, "groups");
            if (groups != null) {
                for (JsonElement group : groups) {
                    if (!group.isJsonObject()) {
                        continue;
                    }
                    JsonObject o = group.getAsJsonObject();
                    String uuid = text(o, "uuid", null);
                    if (uuid == null) {
                        continue;
                    }
                    h.groupUuids.add(uuid);
                    h.transformOf.put(uuid, GroupTransform.of(o));
                    String binding = text(o, "bedrock_binding", "");
                    String name = binding.isEmpty() ? text(o, "name", "") : binding;
                    h.displayOf.put(uuid, name == null ? "" : name);
                }
            }
            JsonArray outliner = arrayOrNull(root, "outliner");
            if (outliner != null) {
                h.walk(outliner, null);
            } else if (!h.groupUuids.isEmpty()) {
                ObjLog.debug("bbmodel 没有 outliner，分组层级退化为平铺");
            }
            // groups[] 里可能出现没被 outliner 引用的分组，补到末尾，避免动画轨道找不到骨骼
            for (String uuid : h.groupUuids) {
                if (!h.orderedGroups.contains(uuid)) {
                    h.orderedGroups.add(uuid);
                }
            }
            for (String uuid : h.groupUuids) {
                h.boneOf.put(uuid, uniqueBone(h.usedBones, h.displayName(uuid), uuid));
            }
            return h;
        }

        private void walk(JsonArray nodes, @Nullable String parent) {
            for (JsonElement node : nodes) {
                if (node.isJsonPrimitive()) {
                    this.parentOf.putIfAbsent(node.getAsString(), parent);
                    continue;
                }
                if (!node.isJsonObject()) {
                    continue;
                }
                JsonObject o = node.getAsJsonObject();
                String uuid = text(o, "uuid", null);
                if (uuid == null) {
                    continue;
                }
                this.parentOf.putIfAbsent(uuid, parent);
                JsonArray children = arrayOrNull(o, "children");
                if (children != null || this.groupUuids.contains(uuid)) {
                    this.groupUuids.add(uuid);
                    if (!this.transformOf.containsKey(uuid)) {
                        this.transformOf.put(uuid, GroupTransform.of(o));
                    }
                    if (!this.displayOf.containsKey(uuid)) {
                        String name = text(o, "name", "");
                        this.displayOf.put(uuid, name == null ? "" : name);
                    }
                    // outliner 深度优先，父天然先于子，直接记下顺序
                    if (!this.orderedGroups.contains(uuid)) {
                        this.orderedGroups.add(uuid);
                    }
                }
                if (children != null) {
                    walk(children, uuid);
                }
            }
        }

        /** 父先于子的分组 uuid 列表。 */
        List<String> orderedGroupUuids() {
            return this.orderedGroups;
        }

        boolean isGroup(String uuid) {
            return this.groupUuids.contains(uuid);
        }

        @Nullable
        String parent(String uuid) {
            return this.parentOf.get(uuid);
        }

        @Nullable
        GroupTransform transform(String uuid) {
            return this.transformOf.get(uuid);
        }

        String displayName(String uuid) {
            String name = this.displayOf.get(uuid);
            return name == null || name.isEmpty() ? "bone_" + shortUuid(uuid) : name;
        }

        /** 分组 uuid → 唯一骨骼名；非分组返回 {@code null}。 */
        @Nullable
        String boneName(String uuid) {
            return this.boneOf.get(uuid);
        }

        /** 注册一个非分组目标（被动画直接引用的元素）的骨骼名。 */
        String registerBone(String uuid, String suggested) {
            return this.boneOf.computeIfAbsent(uuid, k -> uniqueBone(this.usedBones, suggested, k));
        }

        /**
         * 给「合成根」预留一个不冲突的名字。
         * 必须在 {@link #read} 之后调用（分组名此时已经分配完）。
         */
        String reserveRootBone() {
            return uniqueBone(this.usedBones, "root", "root");
        }

        private static String uniqueBone(List<String> used, String base, String uuid) {
            String trimmed = base == null ? "" : base.trim();
            String stem = trimmed.isEmpty() ? "bone_" + shortUuid(uuid) : trimmed;
            String name = stem;
            int suffix = 1;
            while (used.contains(name)) {
                name = stem + '#' + suffix++;
            }
            used.add(name);
            return name;
        }

        private static String shortUuid(String uuid) {
            if (uuid == null) {
                return "0";
            }
            int dash = uuid.indexOf('-');
            return dash > 0 ? uuid.substring(0, dash) : uuid;
        }

        /** 从直接父分组一路到根（内 → 外）。 */
        List<GroupTransform> ancestors(@Nullable String elementUuid) {
            List<GroupTransform> out = new ArrayList<>();
            if (elementUuid == null) {
                return out;
            }
            String cursor = this.parentOf.get(elementUuid);
            int guard = 0;
            while (cursor != null && guard++ < 256) {
                GroupTransform transform = this.transformOf.get(cursor);
                if (transform != null) {
                    out.add(transform);
                }
                cursor = this.parentOf.get(cursor);
            }
            return out;
        }

        /**
         * 元素应该绑到哪根骨骼：{@code directBones} 里的元素拥有自己的骨骼（它自己就是
         * 动画目标），否则绑到最近的祖先分组。祖先分组都没有时返回 {@code null}，
         * 该分组在渲染时走静态路径。
         */
        @Nullable
        String bone(@Nullable String elementUuid, Set<String> directBones) {
            if (elementUuid == null) {
                return null;
            }
            if (directBones.contains(elementUuid)) {
                return this.boneOf.get(elementUuid);
            }
            String cursor = this.parentOf.get(elementUuid);
            int guard = 0;
            while (cursor != null && guard++ < 256) {
                String bone = this.boneOf.get(cursor);
                if (bone != null) {
                    return bone;
                }
                cursor = this.parentOf.get(cursor);
            }
            return null;
        }

        /** 兼容旧调用：没有元素级骨骼时等价于 {@code bone(uuid, Set.of())}。 */
        @Nullable
        String bone(@Nullable String elementUuid) {
            return bone(elementUuid, Set.of());
        }
    }

    /** 一个「元素名 + 贴图 + 骨骼」组合的索引累加器。 */
    static final class GroupAcc {
        final String groupKey;
        final int texture;
        @Nullable
        final String bone;
        final List<Integer> indices = new ArrayList<>();

        GroupAcc(String groupKey, int texture, @Nullable String bone) {
            this.groupKey = groupKey;
            this.texture = texture;
            this.bone = bone;
        }
    }

    static boolean isExported(JsonObject element) {
        return bool(element, "export", true) && bool(element, "visibility", true);
    }

    @Nullable
    static JsonArray arrayOrNull(JsonObject o, String key) {
        JsonElement e = o.get(key);
        return e != null && e.isJsonArray() ? e.getAsJsonArray() : null;
    }

    @Nullable
    static JsonObject objectOrNull(JsonObject o, String key) {
        JsonElement e = o.get(key);
        return e != null && e.isJsonObject() ? e.getAsJsonObject() : null;
    }

    static String text(JsonObject o, String key, @Nullable String fallback) {
        JsonElement e = o.get(key);
        return e != null && e.isJsonPrimitive() && e.getAsJsonPrimitive().isString() ? e.getAsString() : fallback;
    }

    static float floatOr(JsonObject o, String key, float fallback) {
        JsonElement e = o.get(key);
        return e != null && e.isJsonPrimitive() && e.getAsJsonPrimitive().isNumber() ? e.getAsFloat() : fallback;
    }

    static int intOr(JsonObject o, String key, int fallback) {
        JsonElement e = o.get(key);
        if (e == null || !e.isJsonPrimitive()) {
            return fallback;
        }
        try {
            return e.getAsInt();
        } catch (RuntimeException num) {
            return fallback;
        }
    }

    static boolean bool(JsonObject o, String key, boolean fallback) {
        JsonElement e = o.get(key);
        return e != null && e.isJsonPrimitive() ? e.getAsBoolean() : fallback;
    }

    @Nullable
    static float[] floats(JsonObject o, String key, int size) {
        return floatsOf(o.get(key), size);
    }

    /** 读 {@code [a,b,c]}；长度不足补 0，非法返回 {@code null}。 */
    @Nullable
    static float[] floatsOf(@Nullable JsonElement e, int size) {
        if (e == null || !e.isJsonArray() || e.getAsJsonArray().size() < size) {
            return null;
        }
        JsonArray arr = e.getAsJsonArray();
        float[] out = new float[size];
        for (int i = 0; i < size; i++) {
            JsonElement v = arr.get(i);
            out[i] = v != null && v.isJsonPrimitive() ? safeFloat(v, 0.0F) : 0.0F;
        }
        return out;
    }

    static float safeFloat(JsonElement e, float fallback) {
        if (e == null || !e.isJsonPrimitive()) {
            return fallback;
        }
        try {
            return e.getAsFloat();
        } catch (NumberFormatException text) {
            // Blockbench 某些工程里数字写成字符串
            try {
                return Float.parseFloat(e.getAsString().trim());
            } catch (RuntimeException stillBad) {
                return fallback;
            }
        }
    }
}
