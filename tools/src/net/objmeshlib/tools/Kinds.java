package net.objmeshlib.tools;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.jetbrains.annotations.Nullable;

/**
 * 后缀与内容层面的分类。
 *
 * <p>库的分派<b>只看 id 后缀</b>（{@code IModelParser#supports} 的契约），所以「内容像动画、
 * 后缀却是 {@code .json}」这种文件，游戏里会被 {@code VanillaJsonFormatParser} 认领后报错降级。
 * 校验台必须先按库的口径分类，再额外做一次内容嗅探，才能把这类误放文件的真实结局说清楚
 * —— 而不是按「它看起来是什么」替库做判断。
 */
final class Kinds {
    /** GeckoLib / Blockbench bedrock 导出件的动画后缀。 */
    static final String ANIMATION_SUFFIX = ".animation.json";
    /** 本库自定义动画格式用的后缀（文件自带 {@code skeleton}）。 */
    static final String CUSTOM_SUFFIX = ".json";

    private Kinds() {
    }

    /** 库的模型侧会认领这个路径吗（{@code .bbmodel} / {@code .geo.json} / {@code .obj} / {@code .json}）。 */
    static boolean modelClaimable(String path) {
        return path.endsWith(".bbmodel") || path.endsWith(".geo.json") || path.endsWith(".obj")
                || path.endsWith(".json");
    }

    static boolean isAnimationPath(String path) {
        return path.endsWith(ANIMATION_SUFFIX);
    }

    /** 会被 {@code GeoAnimationFormat} 抢走，还是落到兜底的 {@code CustomAnimationFormat}。 */
    static String animationFlavor(String path) {
        return isAnimationPath(path) ? "geo_animation" : "custom_animation";
    }

    /** 批量扫描时该不该把它当模型候选：{@code .animation.json} 必须排除。 */
    static boolean modelCandidate(Path file) {
        String name = file.getFileName().toString().toLowerCase(java.util.Locale.ROOT);
        if (!modelClaimable(name) || isAnimationPath(name)) {
            return false;
        }
        // 只留解析器读得动的文本/二进制候选，跳过明显的贴图与杂项
        return !name.endsWith(".png") && !name.endsWith(".mcmeta");
    }

    /**
     * 内容嗅探（仅用于给报告加一句「它实际上像什么」）。
     *
     * @return {@code animation} / {@code java_model} / {@code geometry} / {@code obj} / {@code unknown}
     */
    static String sniff(Path file) {
        String name = file.getFileName().toString().toLowerCase(java.util.Locale.ROOT);
        if (name.endsWith(".obj")) {
            return "obj";
        }
        if (name.endsWith(".bbmodel")) {
            return "bbmodel";
        }
        if (name.endsWith(".geo.json")) {
            return "geometry";
        }
        if (!name.endsWith(".json")) {
            return "unknown";
        }
        String head;
        try {
            byte[] bytes = Files.readAllBytes(file);
            int limit = Math.min(bytes.length, 64 * 1024);
            head = new String(bytes, 0, limit, StandardCharsets.UTF_8);
        } catch (IOException e) {
            return "unreadable";
        }
        if (head.contains("\"animations\"")) {
            return "animation";
        }
        if (head.contains("\"skeleton\"") && head.contains("\"clips\"")) {
            return "custom_animation";
        }
        if (head.contains("\"elements\"")) {
            return "java_model";
        }
        if (head.contains("minecraft:geometry")) {
            return "geometry";
        }
        return "unknown";
    }

    /**
     * 顶层必须是对象的 JSON 读法。
     *
     * <p>判据一律以库的解析结果为准，读原始文件只用来<b>解释</b>那个结果为什么是这样
     * （例如「骨架正常但网格为空」到底是没写 bones，还是 cubes 挂错了层）。
     */
    static JsonObject readObject(Path file) throws IOException {
        try (Reader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            JsonElement parsed = JsonParser.parseReader(reader);
            if (!parsed.isJsonObject()) {
                throw new IOException("JSON 顶层不是对象: " + file);
            }
            return parsed.getAsJsonObject();
        }
    }

    /**
     * geo 的 {@code minecraft:geometry[]} 里有没有挂在 geometry 层（而不是 bone 层）的 {@code cubes}。
     * {@code GeoJsonParser} 只遍历 {@code bones[].cubes[]}，顶层写法会被整个丢掉，症状是骨架正常、网格空。
     */
    static boolean declaresTopLevelCubes(JsonObject root) {
        JsonElement geometries = root.get("minecraft:geometry");
        if (geometries == null || !geometries.isJsonArray()) {
            return false;
        }
        for (JsonElement entry : geometries.getAsJsonArray()) {
            if (entry.isJsonObject() && entry.getAsJsonObject().has("cubes")) {
                return true;
            }
        }
        return false;
    }

    @Nullable
    static JsonObject childObject(JsonObject parent, String key) {
        JsonElement element = parent.get(key);
        return element == null || !element.isJsonObject() ? null : element.getAsJsonObject();
    }

    /** 该后缀在库里的批量可见性；{@code .json} 需要显式注册。 */
    static boolean bulkDiscoverableBySuffix(String path) {
        return !path.endsWith(".json") || path.endsWith(".geo.json");
    }

    static String suffixOf(String path) {
        String lower = path.toLowerCase(java.util.Locale.ROOT);
        if (lower.endsWith(".geo.json")) {
            return ".geo.json";
        }
        int dot = lower.lastIndexOf('.');
        return dot < 0 ? "(none)" : lower.substring(dot);
    }
}
