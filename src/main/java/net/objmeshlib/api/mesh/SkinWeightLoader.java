package net.objmeshlib.api.mesh;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.objmeshlib.api.anim.Skeleton;
import org.jetbrains.annotations.Nullable;

import java.io.Reader;
import java.util.Locale;

/**
 * 平滑蒙皮权重文件加载器（加法 API，不改既有顶点 stride）。
 *
 * <h2>格式（{@code format_version: 1}）</h2>
 * <pre>{@code
 * {
 *   "format_version": 1,
 *   "vertices": [
 *     { "bones": ["root", "arm"], "weights": [0.7, 0.3] },
 *     { "bones": ["arm"], "weights": [1.0] }
 *   ]
 * }
 * }</pre>
 * {@code vertices} 条数必须等于网格顶点数量；每条最多 {@link SkinWeights#MAX_INFLUENCES} 个影响。
 * 骨骼名相对给定 {@link Skeleton} 解析；未知名记为无效槽并在归一化时丢掉。
 *
 * <p>也接受紧凑形态：{@code "bones": [[0,1], [1,-1,...]]} 与 {@code "weights": [[0.7,0.3], ...]}
 * （整数骨骼索引，{@code -1} 表示空槽）。
 */
public final class SkinWeightLoader {
    private SkinWeightLoader() {
    }

    public static SkinWeights load(Reader reader, int expectedVertexCount, @Nullable Skeleton skeleton) {
        return load(JsonParser.parseReader(reader), expectedVertexCount, skeleton);
    }

    public static SkinWeights load(JsonElement root, int expectedVertexCount, @Nullable Skeleton skeleton) {
        if (root == null || !root.isJsonObject()) {
            throw new IllegalArgumentException("skin weights root must be object");
        }
        JsonObject json = root.getAsJsonObject();
        int ver = json.has("format_version") ? json.get("format_version").getAsInt() : 1;
        if (ver != 1) {
            throw new IllegalArgumentException("unsupported skin weights format_version: " + ver);
        }
        if (json.has("vertices") && json.get("vertices").isJsonArray()) {
            return fromVertexObjects(json.getAsJsonArray("vertices"), expectedVertexCount, skeleton);
        }
        if (json.has("bones") && json.has("weights")
                && json.get("bones").isJsonArray() && json.get("weights").isJsonArray()) {
            return fromParallelArrays(json.getAsJsonArray("bones"), json.getAsJsonArray("weights"),
                    expectedVertexCount, skeleton);
        }
        throw new IllegalArgumentException("skin weights need vertices[] or bones[]+weights[]");
    }

    private static SkinWeights fromVertexObjects(JsonArray vertices, int expected, @Nullable Skeleton skeleton) {
        if (vertices.size() != expected) {
            throw new IllegalArgumentException(
                    "skin weights vertices=" + vertices.size() + " != geometry vertices=" + expected);
        }
        SkinWeights.Builder b = new SkinWeights.Builder(expected);
        for (int v = 0; v < expected; v++) {
            JsonElement el = vertices.get(v);
            if (!el.isJsonObject()) {
                throw new IllegalArgumentException("vertices[" + v + "] must be object");
            }
            JsonObject o = el.getAsJsonObject();
            JsonArray bones = o.getAsJsonArray("bones");
            JsonArray weights = o.getAsJsonArray("weights");
            if (bones == null || weights == null) {
                throw new IllegalArgumentException("vertices[" + v + "] needs bones+weights");
            }
            int n = Math.min(SkinWeights.MAX_INFLUENCES, Math.min(bones.size(), weights.size()));
            for (int k = 0; k < n; k++) {
                int bi = resolveBone(bones.get(k), skeleton);
                float w = weights.get(k).getAsFloat();
                b.set(v, k, bi, w);
            }
        }
        return b.build();
    }

    private static SkinWeights fromParallelArrays(JsonArray bones, JsonArray weights, int expected,
            @Nullable Skeleton skeleton) {
        if (bones.size() != expected || weights.size() != expected) {
            throw new IllegalArgumentException("bones/weights length must equal vertexCount=" + expected);
        }
        SkinWeights.Builder b = new SkinWeights.Builder(expected);
        for (int v = 0; v < expected; v++) {
            JsonArray boneRow = asArray(bones.get(v), "bones[" + v + "]");
            JsonArray weightRow = asArray(weights.get(v), "weights[" + v + "]");
            int n = Math.min(SkinWeights.MAX_INFLUENCES, Math.min(boneRow.size(), weightRow.size()));
            for (int k = 0; k < n; k++) {
                b.set(v, k, resolveBone(boneRow.get(k), skeleton), weightRow.get(k).getAsFloat());
            }
        }
        return b.build();
    }

    private static JsonArray asArray(JsonElement e, String label) {
        if (e == null || !e.isJsonArray()) {
            throw new IllegalArgumentException(label + " must be array");
        }
        return e.getAsJsonArray();
    }

    private static int resolveBone(JsonElement e, @Nullable Skeleton skeleton) {
        if (e == null || e.isJsonNull()) {
            return -1;
        }
        if (e.isJsonPrimitive() && e.getAsJsonPrimitive().isNumber()) {
            return e.getAsInt();
        }
        if (e.isJsonPrimitive() && e.getAsJsonPrimitive().isString()) {
            String name = e.getAsString();
            if (name.isEmpty() || "-1".equals(name)) {
                return -1;
            }
            if (skeleton == null) {
                throw new IllegalArgumentException("bone name '" + name + "' needs a Skeleton to resolve");
            }
            int i = skeleton.boneIndex(name);
            if (i < 0) {
                // 短名兜底：与动画侧一致，忽略大小写
                for (String candidate : skeleton.boneNames()) {
                    if (candidate.equalsIgnoreCase(name)
                            || candidate.toLowerCase(Locale.ROOT).endsWith("/" + name.toLowerCase(Locale.ROOT))) {
                        return skeleton.boneIndex(candidate);
                    }
                }
                return -1;
            }
            return i;
        }
        throw new IllegalArgumentException("bone entry must be int or string: " + e);
    }
}
