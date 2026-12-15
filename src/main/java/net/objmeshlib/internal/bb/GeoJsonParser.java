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
 *         {@code pivot}（变换锚点）、{@code rotation}（欧拉角，度）。</li>
 *     <li>{@code cubes[]}：{@code origin}（最小角）+ {@code size}（尺寸）定义包围盒；
 *         可选 {@code pivot}/{@code rotation} 做逐 cube 旋转。</li>
 *     <li>{@code uv}：每面 {@code {"uv":[u,v],"uv_size":[w,h]}}；
 *         负 w 表示 U 镜像，负 h 表示 V 镜像。</li>
 *     <li>坐标空间与 Blockbench 相同（16 单位 = 1 格），UV 单位为像素。</li>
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
        JsonArray geometries = arrayOrNull(root, "minecraft:geometry");
        if (geometries == null || geometries.isEmpty()) {
            throw new ObjParseException("geo.json 缺少 minecraft:geometry 数组", source);
        }
        // 取第一个 geometry 条目（绝大多数文件只有一个）
        JsonObject geo = geometries.get(0).getAsJsonObject();
        // 骨骼表只解析一次，几何与骨架共用，避免两条路径对同一文件理解不一致
        Map<String, JsonObject> boneMap = readBones(geo, source);
        UvSpace uvSpace = readDescription(geo, source);
        List<RawFace> faces = collectFaces(boneMap, uvSpace);
        return build(source, options, faces, uvSpace, embedded(boneMap, source));
    }

    /**
     * 骨架包成「无剪辑」的内嵌动画：{@link ObjGeometry#hasAnimation()} 仍为 {@code false}，
     * 使用方接了动画 JSON 之后才真的动起来。
     */
    @Nullable
    private static AnimationResource embedded(Map<String, JsonObject> boneMap, ResourceLocation source) {
        Skeleton skeleton = buildSkeleton(boneMap);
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

    private List<RawFace> collectFaces(Map<String, JsonObject> boneMap, UvSpace uvSpace) {
        List<RawFace> faces = new ArrayList<>();
        for (JsonObject bone : boneMap.values()) {
            String boneName = text(bone, "name", "bone");
            List<GroupTransform> chain = buildChain(boneName, bone, boneMap);
            JsonArray cubes = arrayOrNull(bone, "cubes");
            if (cubes == null) continue;
            for (JsonElement ce : cubes) {
                if (!ce.isJsonObject()) continue;
                readCube(ce.getAsJsonObject(), boneName, chain, faces, uvSpace);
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

    private static GroupTransform boneTransform(JsonObject bone) {
        float[] pivot = floats(bone, "pivot", 3);
        float[] rotation = floats(bone, "rotation", 3);
        // geo.json 的 pivot 是旋转锚点，没有 translate/scale
        // 用 origin=pivot, rotation, translate=null, scale=null
        return new GroupTransform(
                pivot != null ? pivot : new float[]{0, 0, 0},
                rotation,
                null,
                null
        );
    }

    // ------------------------------------------------------------------
    // bones → Skeleton
    // ------------------------------------------------------------------

    /**
     * 骨骼表 → 骨架。
     *
     * <p>绑定姿态逐骨骼取 {@code pivot} + {@code rotation}，与 {@link #boneTransform}
     * 烘焙顶点时用的变换同构（同为 {@code XYZ} 轴序、同为
     * {@code T(pivot)·R·S·T(-pivot)}），所以 {@link Skeleton} 算出的逆绑定矩阵能精确
     * 抵消已烘进顶点的绑定变换，动画不会错位。
     *
     * <p>{@link Skeleton.Builder} 要求「先父后子」，而 {@code bones[]} 不保证顺序，
     * 故先重排；自引用 / 环 / 父不存在的挂到根，不抛异常。
     *
     * @return 无可用骨骼时返回 {@code null}
     */
    @Nullable
    static Skeleton buildSkeleton(Map<String, JsonObject> boneMap) {
        if (boneMap.isEmpty()) {
            return null;
        }
        Skeleton.Builder builder = Skeleton.builder();
        Set<String> added = new HashSet<>();
        for (String name : orderParentsFirst(boneMap)) {
            JsonObject bone = boneMap.get(name);
            String parent = parentOf(bone, boneMap);
            if (parent != null && !added.contains(parent)) {
                // 环里的骨骼挂根：Builder 见「父尚未添加」会直接抛，宁可少一层父子关系也不能炸掉整副骨架
                parent = null;
            }
            float[] pivot = floats(bone, "pivot", 3);
            float[] rotation = floats(bone, "rotation", 3);
            builder.bone(name, parent,
                    new Vector3f(),
                    rotation == null ? new Vector3f() : new Vector3f(rotation[0], rotation[1], rotation[2]),
                    new Vector3f(1.0F, 1.0F, 1.0F),
                    pivot == null ? null : new Vector3f(pivot[0], pivot[1], pivot[2]));
            added.add(name);
        }
        return builder.build();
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

    private static void readCube(JsonObject cube, String boneName, List<GroupTransform> chain,
                                 List<RawFace> out, UvSpace uvSpace) {
        float[] origin = floats(cube, "origin", 3);
        float[] size = floats(cube, "size", 3);
        if (origin == null || size == null) {
            ObjLog.debug("geo.json cube 缺 origin/size，跳过");
            return;
        }
        float x0 = origin[0];
        float y0 = origin[1];
        float z0 = origin[2];
        float x1 = origin[0] + size[0];
        float y1 = origin[1] + size[1];
        float z1 = origin[2] + size[2];

        // 逐 cube 旋转（可选）
        List<GroupTransform> fullChain = chain;
        float[] cubePivot = floats(cube, "pivot", 3);
        float[] cubeRot = floats(cube, "rotation", 3);
        if (cubeRot != null && (cubeRot[0] != 0 || cubeRot[1] != 0 || cubeRot[2] != 0)) {
            fullChain = new ArrayList<>(chain.size() + 1);
            float[] p = cubePivot != null ? cubePivot : new float[]{
                    (x0 + x1) * 0.5F, (y0 + y1) * 0.5F, (z0 + z1) * 0.5F};
            fullChain.add(new GroupTransform(p, cubeRot, null, null));
            fullChain.addAll(chain);
        }

        JsonObject uv = objectOrNull(cube, "uv");
        for (String dir : CUBE_FACES) {
            float u1, v1, u2, v2;
            if (uv != null) {
                JsonObject faceUv = objectOrNull(uv, dir);
                if (faceUv != null) {
                    float[] pos = floats(faceUv, "uv", 2);
                    float[] sz = floats(faceUv, "uv_size", 2);
                    if (pos != null && sz != null) {
                        u1 = pos[0];
                        v1 = pos[1];
                        u2 = pos[0] + sz[0];
                        v2 = pos[1] + sz[1];
                    } else {
                        u1 = 0; v1 = 0; u2 = uvSpace.width; v2 = uvSpace.height;
                    }
                } else {
                    // 该面没有 UV 定义，跳过（不渲染）
                    continue;
                }
            } else {
                u1 = 0; v1 = 0; u2 = uvSpace.width; v2 = uvSpace.height;
            }

            // 角点 + UV 配对（与 BbModelParser.readCube 一致）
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
                default -> { // east
                    corners = new float[]{x1, y1, z1, x1, y0, z1, x1, y0, z0, x1, y1, z0};
                    uvs = new float[]{u2, v1, u2, v2, u1, v2, u1, v1};
                }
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
}
