package net.objmeshlib.internal.obj;

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceManager;
import net.objmeshlib.api.ObjParseException;
import net.objmeshlib.api.ObjParseOptions;
import net.objmeshlib.api.math.ObjMath;
import net.objmeshlib.api.mesh.ObjGeometry;
import net.objmeshlib.api.mesh.ObjMaterial;
import net.objmeshlib.api.anim.AnimationResource;
import net.objmeshlib.api.anim.Skeleton;
import net.objmeshlib.api.mesh.ObjMaterialGroup;
import net.objmeshlib.internal.bb.ModelSpace;
import net.objmeshlib.internal.mesh.VertexTable;
import net.objmeshlib.internal.util.ObjLog;
import org.jetbrains.annotations.Nullable;
import org.joml.Vector2f;
import org.joml.Vector3f;

import java.io.BufferedReader;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.jetbrains.annotations.ApiStatus;

/**
 * OBJ + MTL 解析器（内部实现，使用方通过 {@link net.objmeshlib.api.ObjMeshManager} 间接调用）。
 *
 * <h2>流程</h2>
 * <ol>
 *     <li>逐行扫描：收 {@code v / vt / vn}；把每条 {@code f} 连同当时的
 *         {@code usemtl} / {@code g} / {@code s} 状态存成面记录；{@code mtllib} 记下面待解析。</li>
 *     <li>解析全部 MTL（贴图在这一步定位成 {@link ResourceLocation}）。</li>
 *     <li>补法线：没写 {@code vn} 的角点用几何面法线，并按「同一位置 + 同一平滑组」累加平均，
 *         得到与 OBJ {@code s} 语义一致的平滑 / 平面着色。</li>
 *     <li>扇形三角化 → 空间转换（镜像 Z 并交换绕序）→ 缩放平移 → UV 翻转 → 量化去重，
 *         产出交错顶点数组与 {@link ObjMaterialGroup} 列表。</li>
 * </ol>
 *
 * <h2>容错</h2>
 * 未知指令（{@code vp / l / p / curv / ...}）忽略；空 {@code f} 跳过；
 * 数字非法、索引越界抛 {@link ObjParseException}，由资源管理器隔离到单个文件而不是拖垮整次重载。
 */
@ApiStatus.Internal
public final class ObjParser {
    /** 一个面引用展开后的三个分量，仍是 OBJ 原始值（1 起始、可为负、0 表示缺省）。 */
    private record Corner(int pos, int uv, int normal) {
    }

    /** 一条 {@code f}：角点列表 + 材质名 + 分组名 + 平滑组。 */
    private record Face(List<Corner> corners, @Nullable String material, String groupName, int smoothing) {
    }

    private final ResourceManager resources;

    public ObjParser(ResourceManager resources) {
        this.resources = resources;
    }

    /** 从资源包读取并解析；文件不存在返回 {@code null}，交由调用方决定兜底策略。 */
    @Nullable
    public ObjGeometry parse(ResourceLocation objLocation, ObjParseOptions options) throws IOException {
        Resource resource = this.resources.getResource(objLocation).orElse(null);
        if (resource == null) {
            return null;
        }
        try (BufferedReader reader = resource.openAsReader()) {
            return parse(objLocation, reader, options);
        }
    }

    /** 从任意Reader解析（便于单元测试与外部自带文本）。 */
    public ObjGeometry parse(ResourceLocation objLocation, BufferedReader reader, ObjParseOptions options) throws IOException {
        return parse(objLocation, reader, options, this::parseMaterials);
    }

    @FunctionalInterface
    interface MaterialLoader {
        Map<String, ObjMaterial> load(ResourceLocation obj, List<String> files) throws IOException;
    }

    static ObjGeometry parse(ResourceLocation objLocation, BufferedReader reader, ObjParseOptions options,
                             MaterialLoader loader) throws IOException {
        List<Vector3f> positions = new ArrayList<>();
        List<Vector2f> uvs = new ArrayList<>();
        List<Vector3f> normals = new ArrayList<>();
        List<Face> faces = new ArrayList<>();
        List<String> mtlFiles = new ArrayList<>();

        @Nullable
        String currentMaterial = null;
        String currentGroup = "";
        int currentSmoothing = 0;
        int[] ref = new int[3];
        ObjTokenizer tokenizer = new ObjTokenizer();

        String line;
        while ((line = reader.readLine()) != null) {
            int n = tokenizer.tokenize(line);
            if (n == 0) {
                continue;
            }
            switch (tokenizer.get(0)) {
                case "v" -> positions.add(readVec3(tokenizer, n, line));
                case "vt" -> uvs.add(readVec2(tokenizer, n, line));
                case "vn" -> normals.add(readVec3(tokenizer, n, line));
                case "f" -> {
                    if (n >= 4) {
                        List<Corner> corners = new ArrayList<>(n - 1);
                        for (int i = 1; i < n; i++) {
                            ObjTokenizer.parseVertexRef(tokenizer.get(i), line, ref);
                            corners.add(new Corner(ref[0], ref[1], ref[2]));
                        }
                        faces.add(new Face(corners, currentMaterial, currentGroup, currentSmoothing));
                    }
                }
                case "usemtl" -> currentMaterial = n > 1 ? tokenizer.tail(1) : null;
                case "mtllib" -> {
                    // 既接受同一行多份库，也保留未加引号的文件名中的空格。
                    int start = 1;
                    for (int i = 1; i < n; i++) {
                        if (i == n - 1 || tokenizer.get(i).toLowerCase(Locale.ROOT).endsWith(".mtl")) {
                            mtlFiles.add(tokenizer.join(start, i + 1));
                            start = i + 1;
                        }
                    }
                }
                case "g", "o" -> currentGroup = n > 1 ? tokenizer.get(1) : "";
                case "s" -> currentSmoothing = readSmoothing(tokenizer, n);
                default -> {
                    // vp / l / p / bevel / curv 等：本库不使用
                }
            }
        }

        Map<String, ObjMaterial> materials = loader.load(objLocation, mtlFiles);
        return build(objLocation, options, positions, uvs, normals, faces, materials);
    }

    // ------------------------------------------------------------------
    // MTL
    // ------------------------------------------------------------------

    private Map<String, ObjMaterial> parseMaterials(ResourceLocation objLocation, List<String> mtlFiles) throws IOException {
        MtlParser mtlParser = new MtlParser(this.resources);
        for (String fileName : mtlFiles) {
            String name = fileName.toLowerCase(Locale.ROOT).endsWith(".mtl") ? fileName : fileName + ".mtl";
            ResourceLocation mtl = MtlParser.sibling(objLocation, name);
            if (mtl == null) {
                ObjLog.warn("MTL 路径非法，已跳过: {} (来自 {})", fileName, objLocation);
                continue;
            }
            Resource resource = this.resources.getResource(mtl).orElse(null);
            if (resource == null) {
                ObjLog.warn("MTL 文件不存在，材质退回纯色: {}", mtl);
                continue;
            }
            try (BufferedReader reader = resource.openAsReader()) {
                mtlParser.parse(mtl, objLocation, reader);
            } catch (RuntimeException e) {
                throw new ObjParseException("MTL 解析失败", mtl, e);
            }
        }
        return mtlParser.materials();
    }

    // ------------------------------------------------------------------
    // 网格构建
    // ------------------------------------------------------------------

    private static ObjGeometry build(
            ResourceLocation objLocation,
            ObjParseOptions options,
            List<Vector3f> positions,
            List<Vector2f> uvs,
            List<Vector3f> normals,
            List<Face> faces,
            Map<String, ObjMaterial> materials
    ) {
        int rawPolygons = 0;
        for (Face face : faces) {
            if (face.corners().size() > 3) {
                rawPolygons++;
            }
        }

        // 1) 平滑法线预累加（只在「允许补法线」时启用，否则逐面平坦着色）
        Long2ObjectOpenHashMap<Vector3f> smooth = options.generateMissingNormals() ? new Long2ObjectOpenHashMap<>() : null;
        Vector3f scratch = new Vector3f();
        for (Face face : faces) {
            if (!hasMissingNormal(face, normals) || !computeFaceNormal(face, positions, options, scratch)) {
                continue;
            }
            if (smooth == null) {
                continue;
            }
            for (Corner corner : face.corners()) {
                if (corner.normal() == 0) {
                    accumulate(smooth, smoothKey(requirePos(corner, positions), face.smoothing()), scratch);
                }
            }
        }

        // 2) 顶点表 + 按「材质 + 分组」切提交单元
        VertexTable table = new VertexTable(options.deduplicate());
        List<int[]> indexBuffers = new ArrayList<>();
        List<Integer> indexLens = new ArrayList<>();
        List<String> groupNames = new ArrayList<>();
        List<String> groupMaterialNames = new ArrayList<>();
        List<String> groupBones = new ArrayList<>();
        @Nullable
        String currentKey = null;

        float scale = options.scale();
        Vector3f offset = options.offset();
        boolean mirror = options.convertToMinecraftSpace();
        boolean flipV = options.flipUvV();

        for (Face face : faces) {
            String key = face.material() + '\0' + face.groupName();
            if (!key.equals(currentKey)) {
                currentKey = key;
                indexBuffers.add(new int[64]);
                indexLens.add(0);
                groupNames.add(face.groupName());
                groupMaterialNames.add(face.material());
                groupBones.add(resolveBone(face.groupName(), face.material(), options));
            }
            int g = indexBuffers.size() - 1;

            List<Corner> corners = face.corners();
            int size = corners.size();
            computeFaceNormal(face, positions, options, scratch);

            int[] ring = new int[size];
            for (int i = 0; i < size; i++) {
                Corner corner = corners.get(i);
                int posIndex = requirePos(corner, positions);
                int uvIndex = ObjTokenizer.resolveIndex(corner.uv(), uvs.size(), "f");
                int normalIndex = ObjTokenizer.resolveIndex(corner.normal(), normals.size(), "f");

                Vector3f rawPos = positions.get(posIndex);
                float px = rawPos.x * scale + offset.x;
                float py = rawPos.y * scale + offset.y;
                float pz = rawPos.z * scale + offset.z;

                Vector3f rawNormal;
                if (normalIndex >= 0) {
                    rawNormal = normals.get(normalIndex);
                } else if (smooth != null) {
                    rawNormal = smooth.getOrDefault(smoothKey(posIndex, face.smoothing()), scratch);
                } else {
                    rawNormal = scratch;
                }
                float nx = rawNormal.x;
                float ny = rawNormal.y;
                float nz = rawNormal.z;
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
                    // 镜像 Z 同时翻法线的 Z 分量，并在下面交换三角形第二、三角点补回绕序
                    pz = -pz;
                    nz = -nz;
                }

                float u;
                float v;
                if (uvIndex >= 0) {
                    Vector2f rawUv = uvs.get(uvIndex);
                    u = rawUv.x;
                    v = flipV ? 1.0F - rawUv.y : rawUv.y;
                } else {
                    // 没写 vt：给 UV 中心，有贴图的材质至少采到中间像素而不是 (0,0) 边角
                    u = 0.5F;
                    v = 0.5F;
                }

                ring[i] = table.add(px, py, pz, nx, ny, nz, u, v);
            }

            int needed = indexLens.get(g) + (size - 2) * 3;
            int[] buffer = indexBuffers.get(g);
            if (needed > buffer.length) {
                buffer = grow(buffer, needed);
                indexBuffers.set(g, buffer);
            }
            int p = indexLens.get(g);
            for (int i = 2; i < size; i++) {
                buffer[p++] = ring[0];
                if (mirror) {
                    buffer[p++] = ring[i];
                    buffer[p++] = ring[i - 1];
                } else {
                    buffer[p++] = ring[i - 1];
                    buffer[p++] = ring[i];
                }
            }
            indexLens.set(g, p);
        }

        // 3) 汇总成分组
        float[] vertices = table.toFloatArray();
        List<ObjMaterialGroup> groups = new ArrayList<>();
        List<String> usedNames = new ArrayList<>();
        for (int i = 0; i < indexBuffers.size(); i++) {
            int length = indexLens.get(i);
            if (length == 0) {
                continue;
            }
            int[] indices = new int[length];
            System.arraycopy(indexBuffers.get(i), 0, indices, 0, length);

            String materialName = groupMaterialNames.get(i);
            ObjMaterial material = ObjMaterial.MISSING;
            if (materialName != null) {
                ObjMaterial found = materials.get(materialName);
                if (found == null) {
                    ObjLog.warn("OBJ 引用了未定义的材质 \"{}\" (来自 {})", materialName, objLocation);
                } else {
                    material = found;
                }
            }
            if (options.doubleSided()) {
                material = material.withDoubleSided(true);
            }
            groups.add(new ObjMaterialGroup(
                    uniqueName(usedNames, groupNames.get(i), materialName),
                    material,
                    indices,
                    groupBones.get(i)
            ));
        }

        int triangleCount = 0;
        for (ObjMaterialGroup group : groups) {
            triangleCount += group.triangleCount();
        }
        ObjGeometry.Stats stats = new ObjGeometry.Stats(
                faces.size(), rawPolygons, triangleCount, table.vertexCount(), table.reused(), materials.size()
        );
        if (groups.isEmpty()) {
            ObjLog.debug("{} 未产生任何三角形（v={}, f={}）", objLocation, positions.size(), faces.size());
        }
        // 非默认 scale 时记下模型空间并挂 clips-empty 骨架，供自定义 JSON 位移换算。
        // 默认 scale=1 不记录，自定义 JSON 保持 OBJ 文件单位（与文档一致）。
        AnimationResource embedded = null;
        if (options.scale() != 1.0F) {
            Skeleton.Builder sb = Skeleton.builder();
            sb.bone("root", null);
            java.util.LinkedHashSet<String> seen = new java.util.LinkedHashSet<>();
            seen.add("root");
            for (ObjMaterialGroup g : groups) {
                String bone = g.boneName();
                if (bone == null || bone.isEmpty() || !seen.add(bone)) {
                    continue;
                }
                sb.bone(bone, "root");
            }
            Skeleton skeleton = sb.build();
            ModelSpace.remember(skeleton, options);
            embedded = new AnimationResource(objLocation, skeleton, java.util.Map.of());
        }
        return embedded == null
                ? new ObjGeometry(objLocation, vertices, groups, VertexTable.computeBounds(vertices), stats)
                : new ObjGeometry(objLocation, vertices, groups, VertexTable.computeBounds(vertices), stats, embedded);
    }

    /** 分组名 → 骨骼名；空分组回退用材质名，再由使用方的 resolver 决定是否命中骨架。 */
    @Nullable
    private static String resolveBone(String groupName, @Nullable String materialName, ObjParseOptions options) {
        String base = groupName == null || groupName.isEmpty() ? materialName : groupName;
        if (base == null || base.isEmpty()) {
            return null;
        }
        String resolved = options.boneNameResolver().apply(base);
        return resolved == null || resolved.isEmpty() ? null : resolved;
    }

    private static String uniqueName(List<String> used, String rawGroup, @Nullable String rawMaterial) {
        String base = rawGroup == null || rawGroup.isEmpty() ? (rawMaterial == null ? "group" : rawMaterial) : rawGroup;
        String name = base;
        int suffix = 1;
        while (used.contains(name)) {
            name = base + "#" + suffix++;
        }
        used.add(name);
        return name;
    }

    /** 只要存在没写 {@code vn} 的角点，就需要面法线兜底。 */
    private static boolean hasMissingNormal(Face face, List<Vector3f> normals) {
        if (normals.isEmpty()) {
            return true;
        }
        for (Corner corner : face.corners()) {
            if (corner.normal() == 0) {
                return true;
            }
        }
        return false;
    }

    /** 面必须有位置分量，否则该行本身是非法 OBJ。 */
    private static int requirePos(Corner corner, List<Vector3f> positions) {
        int index = ObjTokenizer.resolveIndex(corner.pos(), positions.size(), "f");
        if (index < 0) {
            throw new ObjParseException("面引用缺少顶点位置 (f 的分量不能省略)");
        }
        return index;
    }

    /** 前三个角点做叉积；退化三角形写入 (0,1,0) 并返回 false。 */
    private static boolean computeFaceNormal(Face face, List<Vector3f> positions, ObjParseOptions options, Vector3f out) {
        List<Corner> corners = face.corners();
        if (corners.size() < 3) {
            out.set(0.0F, 1.0F, 0.0F);
            return false;
        }
        Vector3f a = positions.get(requirePos(corners.get(0), positions));
        Vector3f b = positions.get(requirePos(corners.get(1), positions));
        Vector3f c = positions.get(requirePos(corners.get(2), positions));
        out.set(b).sub(a);
        out.cross(new Vector3f(c).sub(a));
        if (out.lengthSquared() < ObjMath.EPSILON) {
            out.set(0.0F, 1.0F, 0.0F);
            return false;
        }
        out.normalize();
        if (options.convertToMinecraftSpace()) {
            out.z = -out.z;
        }
        return true;
    }

    private static void accumulate(Long2ObjectOpenHashMap<Vector3f> map, long key, Vector3f normal) {
        Vector3f acc = map.get(key);
        if (acc == null) {
            map.put(key, new Vector3f(normal));
        } else {
            acc.add(normal);
        }
    }

    /** 高 48 位放位置索引，低 16 位放平滑组，合成一个 long key。 */
    private static long smoothKey(int positionIndex, int smoothing) {
        return ((long) positionIndex << 16) | (smoothing & 0xFFFF);
    }

    private static int readSmoothing(ObjTokenizer tokenizer, int n) {
        if (n < 2) {
            return 0;
        }
        String raw = tokenizer.get(1).toLowerCase(Locale.ROOT);
        return switch (raw) {
            case "off", "0", "false" -> 0;
            case "on" -> 1;
            default -> {
                try {
                    yield Math.max(0, Integer.parseInt(raw));
                } catch (NumberFormatException e) {
                    yield 0;
                }
            }
        };
    }

    private static Vector3f readVec3(ObjTokenizer tokenizer, int n, String line) {
        float x = n > 1 ? ObjTokenizer.parseFloat(tokenizer.get(1), line) : 0.0F;
        float y = n > 2 ? ObjTokenizer.parseFloat(tokenizer.get(2), line) : 0.0F;
        float z = n > 3 ? ObjTokenizer.parseFloat(tokenizer.get(3), line) : 0.0F;
        return new Vector3f(x, y, z);
    }

    private static Vector2f readVec2(ObjTokenizer tokenizer, int n, String line) {
        float u = n > 1 ? ObjTokenizer.parseFloat(tokenizer.get(1), line) : 0.0F;
        float v = n > 2 ? ObjTokenizer.parseFloat(tokenizer.get(2), line) : 0.0F;
        return new Vector2f(u, v);
    }

    private static int[] grow(int[] src, int needed) {
        int[] bigger = new int[Math.max(needed, src.length * 2)];
        System.arraycopy(src, 0, bigger, 0, src.length);
        return bigger;
    }

}

