package net.objmeshlib.internal.obj;

import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.ResourceManager;
import net.objmeshlib.api.mesh.ObjMaterial;
import net.objmeshlib.internal.util.ObjLog;
import org.jetbrains.annotations.Nullable;
import org.joml.Vector4f;

import java.io.BufferedReader;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.BiFunction;
import org.jetbrains.annotations.ApiStatus;

/**
 * MTL 解析器（内部实现）。
 *
 * <p>只认渲染数学真正会用到的键：
 * {@code newmtl / Kd / Ks / Ns / d / Tr / map_Kd / map_Bump / bump / double_sided}，
 * 其余（Ka、illum、refl、Decal、att_*、散斑/锐化选项参数…）在读到时直接跳过，
 * 不占用运行时内存。
 *
 * <p>贴图字段解析成 {@link ResourceLocation} 但不加载 —— 原版 {@code TextureManager} 会在
 * {@code RenderType} 状态里惰性创建纹理并随资源重载自动释放，自己再管一份只会重复劳动。
 * 找不到对应 PNG 时记日志并把该贴图置空，模型退化为纯色。
 */
@ApiStatus.Internal
public final class MtlParser {
    private final BiFunction<ResourceLocation, String, ResourceLocation> textureLookup;
    private final Map<String, ObjMaterial> out = new HashMap<>();

    public MtlParser(ResourceManager resources) {
        this((obj, path) -> findTexture(resources, obj, path));
    }

    MtlParser(BiFunction<ResourceLocation, String, ResourceLocation> textureLookup) {
        this.textureLookup = textureLookup;
    }

    /** 已解析出的材质表（键为 MTL 中的材质名，原样保留大小写）。 */
    public Map<String, ObjMaterial> materials() {
        return this.out;
    }

    /**
     * 读取一份 MTL。
     *
     * @param mtlLocation MTL 文件本身的 RL（用于日志）
     * @param objLocation 引用它的 OBJ（决定贴图的相对目录）
     */
    public void parse(ResourceLocation mtlLocation, ResourceLocation objLocation, BufferedReader reader) throws IOException {
        String currentName = null;
        Vector4f diffuse = new Vector4f(1.0F, 1.0F, 1.0F, 1.0F);
        Vector4f specular = new Vector4f(0.0F, 0.0F, 0.0F, 1.0F);
        float shininess = 0.0F;
        float alpha = 1.0F;
        @Nullable
        String colorTexture = null;
        @Nullable
        String bumpTexture = null;
        boolean doubleSided = false;

        String line;
        ObjTokenizer tokenizer = new ObjTokenizer();
        while ((line = reader.readLine()) != null) {
            int n = tokenizer.tokenize(line);
            if (n == 0) {
                continue;
            }
            String key = tokenizer.get(0).toLowerCase(Locale.ROOT);
            switch (key) {
                case "newmtl" -> {
                    if (currentName != null) {
                        close(currentName, objLocation, diffuse, specular, shininess, alpha, colorTexture, bumpTexture, doubleSided);
                    }
                    currentName = n > 1 ? tokenizer.tail(1) : "unnamed";
                    diffuse = new Vector4f(1.0F, 1.0F, 1.0F, 1.0F);
                    specular = new Vector4f(0.0F, 0.0F, 0.0F, 1.0F);
                    shininess = 0.0F;
                    alpha = 1.0F;
                    colorTexture = null;
                    bumpTexture = null;
                    doubleSided = false;
                }
                case "kd" -> {
                    float[] c = rgb(tokenizer, n, line);
                    diffuse = new Vector4f(c[0], c[1], c[2], 1.0F);
                }
                case "ks" -> {
                    float[] c = rgb(tokenizer, n, line);
                    specular = new Vector4f(c[0], c[1], c[2], 1.0F);
                }
                case "ns" -> shininess = n > 1 ? ObjTokenizer.parseFloat(tokenizer.get(1), line) : 0.0F;
                case "d" -> alpha = n > 1 ? ObjTokenizer.parseFloat(tokenizer.get(1), line) : 1.0F;
                case "tr" -> alpha = 1.0F - (n > 1 ? ObjTokenizer.parseFloat(tokenizer.get(1), line) : 0.0F);
                case "map_kd" -> colorTexture = texturePath(tokenizer, n);
                case "map_bump", "bump" -> bumpTexture = texturePath(tokenizer, n);
                // 少数导出器写 dbl_Side / double_sided；其余未知键静默忽略
                case "double_sided", "dbl_side", "nb_side" -> doubleSided = truthy(lastToken(tokenizer, n));
                default -> {
                }
            }
        }
        if (currentName != null) {
            close(currentName, objLocation, diffuse, specular, shininess, alpha, colorTexture, bumpTexture, doubleSided);
        }
    }

    private void close(
            String name,
            ResourceLocation objLocation,
            Vector4f diffuse,
            Vector4f specular,
            float shininess,
            float alpha,
            @Nullable String colorTexture,
            @Nullable String bumpTexture,
            boolean doubleSided
    ) {
        float a = Math.clamp(Float.isNaN(alpha) ? 1.0F : alpha, 0.0F, 1.0F);
        Vector4f kd = sanitize(diffuse, 1.0F);
        Vector4f ks = sanitize(specular, 0.0F);
        this.out.put(
                name,
                new ObjMaterial(
                        name,
                        kd,
                        ks,
                        Float.isNaN(shininess) ? 0.0F : Math.max(0.0F, shininess),
                        a,
                        resolveTexture(objLocation, colorTexture),
                        resolveTexture(objLocation, bumpTexture),
                        doubleSided
                )
        );
    }

    /** Kd/Ks 里出现 NaN 或越界值时退回默认，避免整张模型变黑。 */
    private static Vector4f sanitize(Vector4f v, float fallback) {
        return new Vector4f(
                safe(v.x, fallback), safe(v.y, fallback), safe(v.z, fallback), safe(v.w, 1.0F)
        );
    }

    private static float safe(float value, float fallback) {
        return Float.isNaN(value) ? fallback : Math.clamp(value, 0.0F, 1.0F);
    }

    private static float[] rgb(ObjTokenizer tokenizer, int n, String line) {
        // MTL 允许两参数写法（灰度 + 附加项），只取前三个分量
        float[] out = new float[3];
        for (int i = 0; i < 3; i++) {
            out[i] = i + 1 < n ? ObjTokenizer.parseFloat(tokenizer.get(i + 1), line) : 0.0F;
        }
        return out;
    }

    /** 跳过贴图选项，剩余部分是可含空格的文件名。 */
    @Nullable
    private static String texturePath(ObjTokenizer tokens, int n) {
        int i = 1;
        while (i < n && tokens.get(i).startsWith("-")) {
            String option = tokens.get(i++).toLowerCase(Locale.ROOT);
            switch (option) {
                case "-s", "-o", "-t" -> {
                    for (int k = 0; k < 3 && i < n - 1; k++) {
                        try {
                            Float.parseFloat(tokens.get(i));
                            i++;
                        } catch (NumberFormatException e) {
                            break;
                        }
                    }
                }
                case "-mm" -> i += 2;
                case "-blendu", "-blendv", "-boost", "-texres", "-clamp", "-bm",
                        "-imfchan", "-type", "-cc", "-colorspace" -> i++;
                default -> { return lastToken(tokens, n); }
            }
        }
        return i < n ? tokens.tail(i) : null;
    }

    @Nullable
    private static String lastToken(ObjTokenizer tokenizer, int n) {
        if (n < 2) {
            return null;
        }
        String last = tokenizer.get(n - 1);
        return last.startsWith("-") && n < 3 ? null : last;
    }

    private static boolean truthy(@Nullable String raw) {
        if (raw == null) {
            return true;
        }
        String s = raw.toLowerCase(Locale.ROOT);
        return s.equals("true") || s.equals("1") || s.equals("on") || s.equals("yes");
    }

    // ------------------------------------------------------------------
    // 贴图路径推导
    // ------------------------------------------------------------------

    /**
     * 把 MTL 里写的相对贴图路径变成 {@link ResourceLocation}。
     *
     * <p>OBJ 规范没有规定贴图相对于什么，各导出器五花八门，因此按优先级试多组候选：
     * <pre>
     * textures/&lt;obj 目录&gt;/&lt;file&gt;   ← Blender / 常见手工摆放
     * &lt;obj 目录&gt;/&lt;file&gt;          ← 与 OBJ 同级
     * textures/&lt;obj 目录去掉 models 段&gt;/&lt;file&gt; ← 原版资源包习惯（models/block ↔ textures/block）
     * textures/&lt;file&gt;              ← 贴图直接放在 textures 根
     * &lt;file&gt;                        ← 已经是完整路径
     * </pre>
     * 第一个真实存在的即采用；全都不存在则记一条 warn 并返回 {@code null}。
     */
    @Nullable
    public ResourceLocation resolveTexture(ResourceLocation obj, @Nullable String rawPath) {
        if (rawPath == null || rawPath.isBlank()) {
            return null;
        }
        return this.textureLookup.apply(obj, rawPath);
    }

    @Nullable
    private static ResourceLocation findTexture(ResourceManager resources, ResourceLocation obj, String rawPath) {
        for (String candidate : textureCandidates(obj.getPath(), normalize(rawPath))) {
            ResourceLocation rl = ResourceLocation.tryBuild(obj.getNamespace(), candidate);
            if (rl != null && resources.getResource(rl).isPresent()) {
                return rl;
            }
        }
        ObjLog.warn("MTL 引用的贴图找不到: {} (来自 {})", rawPath, obj);
        return null;
    }

    /** 反斜杠、{@code ./}、重复斜杠、大小写差异都在这一步抹平。 */
    public static String normalize(String rawPath) {
        String s = rawPath.trim().replace('\\', '/');
        while (s.startsWith("./")) {
            s = s.substring(2);
        }
        while (s.startsWith("/")) {
            s = s.substring(1);
        }
        s = s.replaceAll("/{2,}", "/");
        // 不带扩展名的话补上 .png，MTL 里偶尔会省略
        if (!s.contains(".")) {
            s = s + ".png";
        }
        return s;
    }

    /** 给定 obj 路径与已规范化的贴图路径，列出候选纹理路径（供单测与外部工具复用）。 */
    public static List<String> textureCandidates(String objPath, String normalizedTexture) {
        String dir = directoryOf(objPath);
        String fileName = normalizedTexture.substring(normalizedTexture.lastIndexOf('/') + 1);
        List<String> out = new ArrayList<>(8);
        add(out, dir.isEmpty() ? "textures/" + normalizedTexture : "textures/" + dir + "/" + normalizedTexture);
        add(out, dir.isEmpty() ? normalizedTexture : dir + "/" + normalizedTexture);
        String mirrored = mirroredTextureDir(dir);
        if (mirrored != null) {
            // models/block/foo.obj + map_Kd foo_tex.png -> textures/block/foo_tex.png
            add(out, mirrored + "/" + fileName);
        }
        add(out, "textures/" + fileName);
        add(out, fileName);
        if (normalizedTexture.startsWith("textures/")) {
            // 有些导出器已经写了 textures/ 前缀，此时 dir + 原路径会重复，补一条去掉前缀的
            String stripped = normalizedTexture.substring("textures/".length());
            add(out, dir.isEmpty() ? stripped : dir + "/" + stripped);
        }
        return out;
    }

    /**
     * {@code models/block -> textures/block}；{@code models -> textures}；
     * 目录不在 {@code models} 下时返回 {@code null}（不参与镜像推导）。
     */
    @Nullable
    private static String mirroredTextureDir(String objDir) {
        if (objDir.equals("models")) {
            return "textures";
        }
        return objDir.startsWith("models/") ? "textures/" + objDir.substring("models/".length()) : null;
    }

    private static void add(List<String> list, String value) {
        if (!list.contains(value)) {
            list.add(value);
        }
    }

    /** {@code models/item/foo.obj -> models/item}；根目录返回空串。 */
    public static String directoryOf(String path) {
        int slash = path.lastIndexOf('/');
        return slash < 0 ? "" : path.substring(0, slash);
    }

    /** 把 {@code foo.obj} 换成同目录的 {@code bar.mtl}；路径非法时返回 {@code null}。 */
    @Nullable
    public static ResourceLocation sibling(ResourceLocation base, String fileName) {
        String dir = directoryOf(base.getPath());
        String path = fileName.startsWith("/") ? fileName.substring(1) : (dir.isEmpty() ? fileName : dir + "/" + fileName);
        return ResourceLocation.tryBuild(base.getNamespace(), path);
    }
}
