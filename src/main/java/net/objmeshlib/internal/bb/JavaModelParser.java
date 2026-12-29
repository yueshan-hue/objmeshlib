package net.objmeshlib.internal.bb;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.minecraft.resources.ResourceLocation;
import net.objmeshlib.api.ObjParseException;
import net.objmeshlib.api.ObjParseOptions;
import net.objmeshlib.api.mesh.ObjGeometry;
import net.objmeshlib.internal.util.ObjLog;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.io.Reader;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static net.objmeshlib.internal.bb.BbModelParser.*;
import org.jetbrains.annotations.ApiStatus;

/**
 * Java 方块/物品模型 {@code .json} 解析器（内部实现）。
 *
 * <p>解析原版 {@code models/} 目录下的 element JSON（也兼容 Blockbench 导出的
 * java_block 格式），产出与 {@link BbModelParser} 相同的 {@link RawFace} 列表，
 * 再走同一套 {@link BbModelParser#build} 管线得到 {@link ObjGeometry}。
 *
 * <h2>格式要点</h2>
 * <ul>
 *     <li>{@code texture_size}：[W, H] 像素，用于 UV 归一化（UV 值以 1/16 贴图为单位）。</li>
 *     <li>{@code textures}：名称→资源路径映射（如 {@code "0": "ns:item/xxx"}）。</li>
 *     <li>{@code elements[]}：{@code from}/{@code to}（0-16 方块空间）+ {@code faces} +
 *         可选 {@code rotation}（{@code origin}/{@code axis}/{@code angle}/{@code rescale}）。</li>
 *     <li>每面 {@code uv}：{@code [x1, y1, x2, y2]}，单位为 1/16 贴图；
 *         实际像素 = uv * texture_size / 16。x1&gt;x2 表示 U 镜像。</li>
 *     <li>每面 {@code rotation}：0/90/180/270，按原版
 *         {@code BlockFaceUV.getShiftedIndex = (index + rotation / 90) % 4} 实现。</li>
 *     <li>{@code gui_light}、{@code display}：物品模型专有，当前只读取但不影响几何。</li>
 * </ul>
 *
 * <h2>面顶点的角点↔UV 配对</h2>
 * 严格照搬原版烘焙链：{@code FaceInfo.fromFacing(dir).getVertexInfo(i)} 给几何角点，
 * {@code BlockFaceUV.getU/getV(i)} 给 UV（{@code uvs[i==0||i==1 ? 0 : 2]} /
 * {@code uvs[i==0||i==3 ? 1 : 3]}）。这套配对与 {@link BbModelParser} 里 Blockbench cube
 * 面的配对表<b>并不相同</b>（up/west/east 差一次 U 镜像，down 差 180°），因为
 * Blockbench 的 cube 面 UV 区域用的是它自己的观察方向。两条路径各按自己格式的
 * 参考实现走：{@code .bbmodel} 对齐 Blockbench 预览，java model 对齐 MC 原版烘焙。
 *
 * <h2>与 vanilla 的差异</h2>
 * 原版 Java model 的 UV 可以超出 [0,16]（平铺），本解析器不做平铺裁剪，
 * 超出范围时贴图会按 GL 的 REPEAT 或 CLAMP 行为处理（取决于 RenderType）。
 * 元素 {@code rotation.rescale}（22.5°/45° 旋转时的轴向拉伸）已由 {@code rescaleOf} 处理；{@code shade}、{@code cullface} 不影响几何，忽略。
 */
@ApiStatus.Internal
public final class JavaModelParser {

    /** 用于将 textures 映射里的资源路径解析为已注册的 ResourceLocation。 */
    public interface TextureLookup {
        @Nullable
        ResourceLocation lookup(String path);
    }

    @Nullable
    private final TextureLookup texLookup;

    public JavaModelParser() {
        this(null);
    }

    public JavaModelParser(@Nullable TextureLookup texLookup) {
        this.texLookup = texLookup;
    }

    @Nullable
    public ObjGeometry parse(ResourceLocation source, Reader reader, ObjParseOptions options) throws IOException {
        JsonElement root;
        try {
            root = JsonParser.parseReader(reader);
        } catch (RuntimeException e) {
            throw new ObjParseException("java model 不是合法 JSON", source, e);
        }
        if (!root.isJsonObject()) {
            throw new ObjParseException("java model 顶层不是对象", source);
        }
        return parse(source, root.getAsJsonObject(), options);
    }

    public ObjGeometry parse(ResourceLocation source, JsonObject root, ObjParseOptions options) {
        UvSpace uvSpace = readTextures(root, source);
        List<RawFace> faces = collectFaces(root, uvSpace);
        net.objmeshlib.api.anim.Skeleton elementSkeleton = buildElementSkeleton(root, options);
        net.objmeshlib.api.anim.AnimationResource embedded = readEmbeddedAnimation(source, root, elementSkeleton);
        return build(source, options, faces, uvSpace, embedded);
    }

    /**
     * 原版 .json 动画语义：每个 elements[] 条目是一根合成骨骼。
     * 有 name 用 name，否则 element_<index>；一律挂到合成 root；
     * pivot 取 from/to 中心（方块空间，与几何同单位）。
     */
    private static net.objmeshlib.api.anim.Skeleton buildElementSkeleton(JsonObject root, ObjParseOptions options) {
        JsonArray elements = arrayOrNull(root, "elements");
        net.objmeshlib.api.anim.Skeleton.Builder b = net.objmeshlib.api.anim.Skeleton.builder();
        b.bone("root", null);
        if (elements == null) {
            return b.build();
        }
        int idx = 0;
        for (JsonElement ee : elements) {
            if (!ee.isJsonObject()) { idx++; continue; }
            JsonObject elem = ee.getAsJsonObject();
            String name = text(elem, "name", "element_" + idx);
            float[] from = floats(elem, "from", 3);
            float[] to = floats(elem, "to", 3);
            org.joml.Vector3f pivot = new org.joml.Vector3f();
            if (from != null && to != null) {
                pivot.set(
                    (from[0] + to[0]) * 0.5F,
                    (from[1] + to[1]) * 0.5F,
                    (from[2] + to[2]) * 0.5F);
            }
            // from/to 是文件单位。build() 会乘 scale、加 offset，并可能翻 Z，pivot 必须同步。
            ModelSpace.Space space = ModelSpace.Space.of(options);
            org.joml.Vector3f pivotModel = space.point(pivot.x, pivot.y, pivot.z);
            b.bone(name, "root", new org.joml.Vector3f(), new org.joml.Vector3f(), new org.joml.Vector3f(1, 1, 1), pivotModel);
            idx++;
        }
        net.objmeshlib.api.anim.Skeleton skeleton = b.build();
        ModelSpace.remember(skeleton, options);
        return skeleton;
    }

    @Nullable
    private static net.objmeshlib.api.anim.AnimationResource readEmbeddedAnimation(
            ResourceLocation source, JsonObject root, net.objmeshlib.api.anim.Skeleton skeleton) {
        JsonElement anim = root.get("objmeshlib:animation");
        if (anim == null) {
            anim = root.get("objmeshlib_animation");
        }
        if (anim == null || !anim.isJsonObject()) {
            // 无内嵌剪辑时仍挂「只含元素骨架」的资源，供独立注册的自定义动画 JSON
            // 按元素名嫁接；hasAnimation() 因 clips 为空仍为 false（与 geo 一致）。
            return skeleton == null ? null
                    : new net.objmeshlib.api.anim.AnimationResource(source, skeleton, java.util.Map.of());
        }
        ResourceLocation animId = ResourceLocation.fromNamespaceAndPath(
                source.getNamespace(), source.getPath() + "/objmeshlib_animation");
        return net.objmeshlib.internal.anim.AnimationJsonLoader.loadClipsOnto(animId, anim.getAsJsonObject(), skeleton);
    }

    // ------------------------------------------------------------------
    // texture_size + textures → UvSpace
    // ------------------------------------------------------------------

    private UvSpace readTextures(JsonObject root, ResourceLocation source) {
        UvSpace space = new UvSpace();
        // texture_size: [256, 256]
        float texW = 16.0F;
        float texH = 16.0F;
        JsonArray ts = arrayOrNull(root, "texture_size");
        if (ts != null && ts.size() >= 2) {
            texW = Math.max(1.0F, safeFloat(ts.get(0), 16.0F));
            texH = Math.max(1.0F, safeFloat(ts.get(1), 16.0F));
        }
        space.width = texW;
        space.height = texH;

        // textures 映射: {"0": "ns:path", "particle": "#0", ...}
        JsonObject textures = objectOrNull(root, "textures");
        if (textures != null) {
            // 先收集所有直接路径条目（非 #引用）
            Map<String, String> nameToPath = new LinkedHashMap<>();
            for (Map.Entry<String, JsonElement> e : textures.entrySet()) {
                String val = e.getValue().getAsString();
                if (!val.startsWith("#")) {
                    nameToPath.put(e.getKey(), val);
                }
            }
            // 解析引用链（"particle": "#0" → 指向 "0" 的实际路径）
            // 为每个唯一路径创建一个 texture entry
            Map<String, Integer> pathToIndex = new LinkedHashMap<>();
            for (Map.Entry<String, String> e : nameToPath.entrySet()) {
                String path = e.getValue();
                if (!pathToIndex.containsKey(path)) {
                    int idx = space.textureNames.size();
                    pathToIndex.put(path, idx);
                    space.textureNames.add(path);
                    space.textureSizes.add(new float[]{texW, texH});
                    // 尝试解析为 ResourceLocation
                    ResourceLocation rl = resolveTexture(path);
                    space.textureIds.add(rl);
                }
            }
            // 把 key→index 映射暂存到 context 里供面引用
            this.texKeyToIndex = pathToIndex;
            // 也把 name→resolved index 存起来（处理 #引用）
            this.texNameMap = new LinkedHashMap<>();
            for (Map.Entry<String, JsonElement> e : textures.entrySet()) {
                String val = e.getValue().getAsString();
                if (val.startsWith("#")) {
                    String ref = val.substring(1);
                    Integer idx = pathToIndex.get(nameToPath.get(ref));
                    if (idx != null) {
                        texNameMap.put(e.getKey(), idx);
                    }
                } else {
                    Integer idx = pathToIndex.get(val);
                    if (idx != null) {
                        texNameMap.put(e.getKey(), idx);
                    }
                }
            }
        } else {
            // 没有 textures 映射，创建一个空槽
            space.textureNames.add("java:missing");
            space.textureIds.add(null);
            space.textureSizes.add(new float[]{texW, texH});
            this.texKeyToIndex = Map.of();
            this.texNameMap = Map.of();
        }
        return space;
    }

    /** key→贴图索引的映射（从 textures 对象解析得到）。 */
    private Map<String, Integer> texKeyToIndex = Map.of();
    /** texture reference name → texture index。 */
    private Map<String, Integer> texNameMap = Map.of();

    @Nullable
    private ResourceLocation resolveTexture(String path) {
        if (texLookup != null) {
            return texLookup.lookup(path);
        }
        // 尝试直接解析为 ResourceLocation
        try {
            if (path.contains(":")) {
                return ResourceLocation.parse(path);
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    // ------------------------------------------------------------------
    // elements → faces
    // ------------------------------------------------------------------

    /**
     * {@code rotation.rescale}（原版 1.20.2+）：绕轴转 θ 会让元素在另两个轴上的投影缩到
     * {@code cosθ} 倍，原版把这两个轴各自乘回 {@code 1/cosθ}，使旋转件维持原来的占位尺寸。
     * 没这个开关时，-45/-22.5/22.5/45 的旋转件会比原版小一圈（剑、法杖一类斜放的物品最明显）。
     *
     * <p>原版的缩放加在旋转<b>之后</b>的世界轴上；但这里三个分量只有旋转轴那一个是 1、
     * 另两个相等，与单轴旋转矩阵可交换（{@code S·R == R·S}），因此放进
     * {@link GroupTransform} 的「先缩放后旋转」槽位结果完全一致。
     *
     * @param axisIndex 旋转轴下标（0=x / 1=y / 2=z）
     * @return {@code null} 表示不缩放（未开 rescale，或角度逼近 ±90° 使系数发散）
     */
    @Nullable
    private static float[] rescaleOf(JsonObject rot, float angle, int axisIndex) {
        if (!bool(rot, "rescale", false)) {
            return null;
        }
        float cos = (float) Math.cos(Math.toRadians(angle));
        if (Math.abs(cos) < 1.0E-4F) {
            // 原版只允许 0/±22.5/±45；走到这里说明是超出范围的角度，宁可不缩放也别乘出无穷大
            ObjLog.warn("rotation.rescale 的角度 {}° 逼近 90°，缩放系数会发散，已忽略 rescale", angle);
            return null;
        }
        float k = 1.0F / cos;
        float[] scale = new float[]{k, k, k};
        scale[axisIndex] = 1.0F;
        return scale;
    }

    private List<RawFace> collectFaces(JsonObject root, UvSpace uvSpace) {
        JsonArray elements = arrayOrNull(root, "elements");
        if (elements == null || elements.isEmpty()) {
            ObjLog.warn("java model 没有 elements 数组");
            return List.of();
        }
        float texW = uvSpace.width;
        float texH = uvSpace.height;
        List<RawFace> faces = new ArrayList<>();
        int idx = 0;
        for (JsonElement ee : elements) {
            if (!ee.isJsonObject()) { idx++; continue; }
            JsonObject elem = ee.getAsJsonObject();
            String name = text(elem, "name", "element_" + idx);
            idx++;

            float[] from = floats(elem, "from", 3);
            float[] to = floats(elem, "to", 3);
            if (from == null || to == null) continue;

            float x0 = Math.min(from[0], to[0]);
            float y0 = Math.min(from[1], to[1]);
            float z0 = Math.min(from[2], to[2]);
            float x1 = Math.max(from[0], to[0]);
            float y1 = Math.max(from[1], to[1]);
            float z1 = Math.max(from[2], to[2]);

            // 元素旋转
            List<GroupTransform> chain = new ArrayList<>();
            JsonObject rot = objectOrNull(elem, "rotation");
            if (rot != null) {
                float[] origin = floats(rot, "origin", 3);
                String axis = text(rot, "axis", "y");
                float angle = floatOr(rot, "angle", 0.0F);
                if (angle != 0.0F && origin != null) {
                    // 转换为 GroupTransform: origin=旋转锚点, rotation=欧拉角
                    // 原版只对单轴旋转，等价于 GroupTransform 的 XYZ 欧拉（另外两个分量为 0）
                    int at = switch (axis) {
                        case "x" -> 0;
                        case "z" -> 2;
                        default -> 1;
                    };
                    float[] euler = new float[3];
                    euler[at] = angle;
                    chain.add(new GroupTransform(origin, euler, null, rescaleOf(rot, angle, at)));
                }
            }

            JsonObject elemFaces = objectOrNull(elem, "faces");
            if (elemFaces == null) continue;

            for (String dir : CUBE_FACES) {
                JsonObject face = objectOrNull(elemFaces, dir);
                if (face == null) continue;

                // UV: [x1, y1, x2, y2] in 16ths → pixels
                // 与原版 BlockFaceUV.uvs 同序，不做 min/max 归一化：x1>x2 即 U 方向镜像
                float[] uvRaw = floats(face, "uv", 4);
                float uA, vA, uB, vB;
                if (uvRaw != null) {
                    uA = uvRaw[0] * texW / 16.0F;
                    vA = uvRaw[1] * texH / 16.0F;
                    uB = uvRaw[2] * texW / 16.0F;
                    vB = uvRaw[3] * texH / 16.0F;
                } else {
                    // 原版 BlockElementFace.Deserializer 缺 uv 时回填 [0, 0, 16, 16]
                    uA = 0; vA = 0; uB = texW; vB = texH;
                }

                // 面旋转（0/90/180/270）：原版 BlockFaceUV.getShiftedIndex 把角点索引整体前移
                int shift = uvShift(intOr(face, "rotation", 0));

                // texture reference
                int texIdx = resolveFaceTexture(face);

                // 角点顺序 = 原版 FaceInfo.fromFacing(dir).getVertexInfo(i)
                float[] corners;
                switch (dir) {
                    case "down" -> corners = new float[]{x0, y0, z1, x0, y0, z0, x1, y0, z0, x1, y0, z1};
                    case "up" -> corners = new float[]{x0, y1, z0, x0, y1, z1, x1, y1, z1, x1, y1, z0};
                    case "north" -> corners = new float[]{x1, y1, z0, x1, y0, z0, x0, y0, z0, x0, y1, z0};
                    case "south" -> corners = new float[]{x0, y1, z1, x0, y0, z1, x1, y0, z1, x1, y1, z1};
                    case "west" -> corners = new float[]{x0, y1, z0, x0, y0, z0, x0, y0, z1, x0, y1, z1};
                    default -> { // east
                        corners = new float[]{x1, y1, z1, x1, y0, z1, x1, y0, z0, x1, y1, z0};
                    }
                }
                float[] uvs = new float[8];
                float[] xyz = new float[12];
                for (int i = 0; i < 4; i++) {
                    int s = (i + shift) & 3;
                    uvs[i * 2] = (s == 0 || s == 1) ? uA : uB;
                    uvs[i * 2 + 1] = (s == 0 || s == 3) ? vA : vB;
                    float[] dst = applyChain(new float[]{corners[i * 3], corners[i * 3 + 1], corners[i * 3 + 2]}, chain);
                    xyz[i * 3] = dst[0];
                    xyz[i * 3 + 1] = dst[1];
                    xyz[i * 3 + 2] = dst[2];
                }
                faces.add(new RawFace(xyz, uvs, 4, texIdx, false, name, name));
            }
        }
        return faces;
    }

    /**
     * 原版 {@code BlockFaceUV.getShiftedIndex}：{@code (index + rotation / 90) % 4}。
     * 只接受 0/90/180/270（原版 Deserializer 会直接抛异常），这里按同样步长取模兜底。
     */
    private static int uvShift(int rotation) {
        int steps = Math.round(rotation / 90.0F) % 4;
        return (steps + 4) % 4;
    }

    private int resolveFaceTexture(JsonObject face) {
        String texRef = text(face, "texture", null);
        if (texRef == null) return -1;
        // "#0" → key "0"
        if (texRef.startsWith("#")) {
            texRef = texRef.substring(1);
        }
        // 先查 texNameMap（包含引用链解析后的映射）
        Integer idx = texNameMap.get(texRef);
        if (idx != null) return idx;
        // 再查 texKeyToIndex（直接路径）
        idx = texKeyToIndex.get(texRef);
        if (idx != null) return idx;
        return -1;
    }
}
