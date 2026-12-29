package net.objmeshlib.internal.block;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.world.level.block.state.BlockState;
import net.objmeshlib.api.block.ObjBlockMeshChoice;
import net.objmeshlib.api.block.ObjBlockMeshDeclaration;
import net.objmeshlib.api.block.ObjBlockMeshes;
import net.objmeshlib.internal.util.ObjLog;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.Nullable;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 解析 {@code assets/<ns>/objmeshlib/blockstates/*.json}。
 *
 * <h2>格式</h2>
 * 与原版 blockstates 同构，但把 {@code model} 换成 {@code mesh}（真实资源 id，带扩展名），
 * 并可选 {@code animation} / {@code clip}：
 * <pre>{@code
 * {
 *   "variants": {
 *     "": { "mesh": "mymod:models/block/foo.obj" },
 *     "facing=north": { "mesh": "mymod:models/block/foo.obj", "y": 180, "clip": "idle" }
 *   }
 * }
 * }</pre>
 * 也支持 {@code multipart}。{@code when} 对齐原版 blockstates：
 * 属性字典（值可用 {@code a|b} 管道 OR）、以及 {@code OR}/{@code AND} 数组嵌套。
 * 解析结果仍返回<strong>第一条命中</strong>的 {@link ObjBlockMeshChoice}
 * （本库声明式通路一次只绑一个网格；与原版「叠加多层模型」不同）。
 */
@ApiStatus.Internal
public final class BlockMeshDeclarationLoader {
    public static final String DIR = "objmeshlib/blockstates";

    private BlockMeshDeclarationLoader() {
    }

    /** 重载时调用：清空并重新装入所有已绑定的声明。 */
    public static void reload(ResourceManager resources) {
        ObjBlockMeshes.clearLoaded();
        for (ResourceLocation id : ObjBlockMeshes.boundDeclarationIds()) {
            ResourceLocation fileId = toFileId(id);
            Optional<Resource> resource = resources.getResource(fileId);
            if (resource.isEmpty()) {
                ObjLog.warn("方块网格声明缺失：{}（期望资源 {}）", id, fileId);
                continue;
            }
            try (BufferedReader reader = new BufferedReader(
                    new InputStreamReader(resource.get().open(), StandardCharsets.UTF_8))) {
                JsonElement root = JsonParser.parseReader(reader);
                ObjBlockMeshDeclaration decl = parse(id, root);
                ObjBlockMeshes.putLoaded(id, decl);
                ObjLog.debug("已装载方块网格声明 {}", id);
            } catch (Exception e) {
                ObjLog.warn("方块网格声明 {} 解析失败：{}", id, e.toString());
            }
        }
    }

    /** {@code mymod:machine} → {@code mymod:objmeshlib/blockstates/machine.json} */
    public static ResourceLocation toFileId(ResourceLocation declarationId) {
        return ResourceLocation.fromNamespaceAndPath(
                declarationId.getNamespace(),
                DIR + "/" + declarationId.getPath() + ".json");
    }

    public static ObjBlockMeshDeclaration parse(ResourceLocation id, JsonElement root) {
        if (root == null || !root.isJsonObject()) {
            throw new IllegalArgumentException("root must be object: " + id);
        }
        JsonObject json = root.getAsJsonObject();
        if (json.has("variants") && json.get("variants").isJsonObject()) {
            return parseVariants(id, json.getAsJsonObject("variants"));
        }
        if (json.has("multipart") && json.get("multipart").isJsonArray()) {
            return parseMultipart(id, json.getAsJsonArray("multipart"));
        }
        throw new IllegalArgumentException("声明需要 variants 或 multipart: " + id);
    }

    private static ObjBlockMeshDeclaration parseVariants(ResourceLocation id, JsonObject variants) {
        Map<String, List<ObjBlockMeshChoice>> map = new LinkedHashMap<>();
        for (Map.Entry<String, JsonElement> e : variants.entrySet()) {
            map.put(normalizeKey(e.getKey()), readChoices(id, e.getValue()));
        }
        return new VariantsDeclaration(map);
    }

    /** 可单测的 variants 声明：除 {@link #resolve} 外暴露 {@link #choiceForKey}。 */
    public static final class VariantsDeclaration implements ObjBlockMeshDeclaration {
        private final Map<String, List<ObjBlockMeshChoice>> map;

        VariantsDeclaration(Map<String, List<ObjBlockMeshChoice>> map) {
            this.map = Map.copyOf(map);
        }

        @Nullable
        public ObjBlockMeshChoice choiceForKey(String key) {
            List<ObjBlockMeshChoice> list = this.map.get(normalizeKey(key));
            if (list == null) {
                list = this.map.get("");
            }
            return list == null || list.isEmpty() ? null : list.get(0);
        }

        @Override
        @Nullable
        public ObjBlockMeshChoice resolve(BlockState state) {
            String key = stateKey(state);
            List<ObjBlockMeshChoice> list = this.map.get(key);
            if (list == null) {
                list = this.map.get("");
            }
            if (list == null) {
                list = fuzzyVariant(this.map, state);
            }
            return list == null || list.isEmpty() ? null : list.get(0);
        }
    }

    private static List<ObjBlockMeshChoice> fuzzyVariant(Map<String, List<ObjBlockMeshChoice>> map, BlockState state) {
        Map<String, String> props = propertyMap(state);
        for (Map.Entry<String, List<ObjBlockMeshChoice>> e : map.entrySet()) {
            if (e.getKey().isEmpty()) {
                continue;
            }
            if (matchesPropertyString(e.getKey(), props)) {
                return e.getValue();
            }
        }
        return null;
    }

    private static ObjBlockMeshDeclaration parseMultipart(ResourceLocation id, JsonArray multipart) {
        List<MultipartPart> parts = new ArrayList<>();
        for (JsonElement el : multipart) {
            if (!el.isJsonObject()) {
                continue;
            }
            JsonObject o = el.getAsJsonObject();
            WhenClause when = null;
            if (o.has("when") && !o.get("when").isJsonNull()) {
                when = parseWhenClause(o.get("when"));
            }
            if (!o.has("apply")) {
                continue;
            }
            parts.add(new MultipartPart(when, readChoices(id, o.get("apply"))));
        }
        return new MultipartDeclaration(parts);
    }

    /** 可单测的 multipart 声明。 */
    public static final class MultipartDeclaration implements ObjBlockMeshDeclaration {
        private final List<MultipartPart> parts;

        MultipartDeclaration(List<MultipartPart> parts) {
            this.parts = List.copyOf(parts);
        }

        public int partCount() {
            return this.parts.size();
        }

        /** 第 {@code index} 条 when 是否命中给定属性表（{@code when==null} 恒真）。 */
        public boolean partMatches(int index, Map<String, String> props) {
            MultipartPart part = this.parts.get(index);
            return part.when == null || part.when.matches(props);
        }

        @Override
        @Nullable
        public ObjBlockMeshChoice resolve(BlockState state) {
            Map<String, String> props = propertyMap(state);
            for (MultipartPart part : this.parts) {
                if (part.when == null || part.when.matches(props)) {
                    return part.apply.isEmpty() ? null : part.apply.get(0);
                }
            }
            return null;
        }
    }

    private record MultipartPart(@Nullable WhenClause when, List<ObjBlockMeshChoice> apply) {
    }

    @FunctionalInterface
    public interface WhenClause {
        boolean matches(Map<String, String> props);
    }

    /**
     * 解析原版同款 {@code when}：属性字典、{@code OR}/{@code AND} 数组，可嵌套。
     * 属性值若为 JSON 数组，按「任一相等」处理（避免 {@code getAsString()} 对数组抛错）。
     */
    public static WhenClause parseWhenClause(JsonElement whenElement) {
        if (whenElement == null || whenElement.isJsonNull()) {
            return props -> true;
        }
        if (!whenElement.isJsonObject()) {
            throw new IllegalArgumentException("when must be object, got " + whenElement);
        }
        JsonObject when = whenElement.getAsJsonObject();
        if (when.has("OR")) {
            JsonArray arr = when.getAsJsonArray("OR");
            List<WhenClause> alts = new ArrayList<>(arr.size());
            for (JsonElement e : arr) {
                alts.add(parseWhenClause(e));
            }
            return props -> {
                for (WhenClause c : alts) {
                    if (c.matches(props)) {
                        return true;
                    }
                }
                return false;
            };
        }
        if (when.has("AND")) {
            JsonArray arr = when.getAsJsonArray("AND");
            List<WhenClause> all = new ArrayList<>(arr.size());
            for (JsonElement e : arr) {
                all.add(parseWhenClause(e));
            }
            return props -> {
                for (WhenClause c : all) {
                    if (!c.matches(props)) {
                        return false;
                    }
                }
                return true;
            };
        }
        Map<String, String> flat = new LinkedHashMap<>();
        for (Map.Entry<String, JsonElement> e : when.entrySet()) {
            flat.put(e.getKey(), whenValueToPipeString(e.getValue()));
        }
        Map<String, String> frozen = Map.copyOf(flat);
        return props -> matchesAll(frozen, props);
    }

    /** 自检入口：{@code when} JSON + 属性表 → 是否命中。 */
    public static boolean matchesWhen(JsonElement whenElement, Map<String, String> props) {
        return parseWhenClause(whenElement).matches(props);
    }

    private static String whenValueToPipeString(JsonElement e) {
        if (e == null || e.isJsonNull()) {
            return "";
        }
        if (e.isJsonPrimitive()) {
            return e.getAsString();
        }
        if (e.isJsonArray()) {
            StringBuilder sb = new StringBuilder();
            for (JsonElement x : e.getAsJsonArray()) {
                if (sb.length() > 0) {
                    sb.append('|');
                }
                sb.append(x.getAsString());
            }
            return sb.toString();
        }
        throw new IllegalArgumentException("unsupported when value: " + e);
    }

    private static List<ObjBlockMeshChoice> readChoices(ResourceLocation id, JsonElement element) {
        List<ObjBlockMeshChoice> out = new ArrayList<>(1);
        if (element.isJsonArray()) {
            for (JsonElement e : element.getAsJsonArray()) {
                ObjBlockMeshChoice c = readChoice(id, e);
                if (c != null) {
                    out.add(c);
                }
            }
        } else {
            ObjBlockMeshChoice c = readChoice(id, element);
            if (c != null) {
                out.add(c);
            }
        }
        return out;
    }

    @Nullable
    private static ObjBlockMeshChoice readChoice(ResourceLocation id, JsonElement element) {
        if (element == null || !element.isJsonObject()) {
            return null;
        }
        JsonObject o = element.getAsJsonObject();
        String meshRaw = str(o, "mesh");
        if (meshRaw == null) {
            // 兼容误写 model：仍要求是带扩展名的真实网格 id
            meshRaw = str(o, "model");
        }
        if (meshRaw == null || meshRaw.isEmpty()) {
            ObjLog.warn("方块网格声明 {} 有条目缺少 mesh", id);
            return null;
        }
        ResourceLocation mesh = parseRl(meshRaw, id.getNamespace());
        ResourceLocation anim = null;
        String animRaw = str(o, "animation");
        if (animRaw != null && !animRaw.isEmpty()) {
            anim = parseRl(animRaw, id.getNamespace());
        }
        String clip = str(o, "clip");
        int rotX = intOr(o, "x", 0);
        int rotY = intOr(o, "y", 0);
        return new ObjBlockMeshChoice(mesh, anim, clip, rotX, rotY);
    }

    private static ResourceLocation parseRl(String raw, String defaultNs) {
        if (raw.indexOf(':') >= 0) {
            return ResourceLocation.parse(raw);
        }
        return ResourceLocation.fromNamespaceAndPath(defaultNs, raw);
    }

    private static String stateKey(BlockState state) {
        Map<String, String> props = propertyMap(state);
        if (props.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        props.entrySet().stream()
                .sorted(Map.Entry.comparingByKey())
                .forEach(e -> {
                    if (sb.length() > 0) {
                        sb.append(',');
                    }
                    sb.append(e.getKey()).append('=').append(e.getValue());
                });
        return sb.toString();
    }

    private static Map<String, String> propertyMap(BlockState state) {
        Map<String, String> map = new LinkedHashMap<>();
        state.getValues().forEach((prop, value) -> {
            String name = prop.getName();
            String v = String.valueOf(value).toLowerCase();
            // EnumProperty values often need getSerializedName
            if (value instanceof net.minecraft.util.StringRepresentable sr) {
                v = sr.getSerializedName();
            } else if (value instanceof Boolean || value instanceof Integer) {
                v = String.valueOf(value);
            }
            map.put(name, v);
        });
        return map;
    }

    private static boolean matchesPropertyString(String key, Map<String, String> props) {
        for (String part : key.split(",")) {
            int eq = part.indexOf('=');
            if (eq <= 0) {
                return false;
            }
            String n = part.substring(0, eq).trim();
            String v = part.substring(eq + 1).trim();
            if (!v.equals(props.get(n))) {
                return false;
            }
        }
        return true;
    }

    private static boolean matchesAll(Map<String, String> when, Map<String, String> props) {
        for (Map.Entry<String, String> e : when.entrySet()) {
            String actual = props.get(e.getKey());
            String expect = e.getValue();
            if (expect.indexOf('|') >= 0) {
                boolean any = false;
                for (String opt : expect.split("\\|")) {
                    if (opt.equals(actual)) {
                        any = true;
                        break;
                    }
                }
                if (!any) {
                    return false;
                }
            } else if (!expect.equals(actual)) {
                return false;
            }
        }
        return true;
    }

    private static String normalizeKey(String key) {
        return key == null ? "" : key.trim();
    }

    @Nullable
    private static String str(JsonObject o, String key) {
        JsonElement e = o.get(key);
        return e == null || e.isJsonNull() ? null : e.getAsString();
    }

    private static int intOr(JsonObject o, String key, int def) {
        JsonElement e = o.get(key);
        return e == null || !e.isJsonPrimitive() ? def : e.getAsInt();
    }
}
