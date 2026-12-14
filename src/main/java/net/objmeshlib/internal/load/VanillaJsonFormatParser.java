package net.objmeshlib.internal.load;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.minecraft.resources.ResourceLocation;
import net.objmeshlib.api.ObjParseOptions;
import net.objmeshlib.api.ObjParseException;
import net.objmeshlib.api.load.IModelContext;
import net.objmeshlib.api.load.IModelParser;
import net.objmeshlib.api.mesh.ObjGeometry;
import net.objmeshlib.internal.bb.JavaModelParser;
import org.jetbrains.annotations.ApiStatus;

import java.io.BufferedReader;
import java.io.IOException;

/**
 * 原版 Java model {@code .json}（{@code elements} 方块元素模型）解析器（内部实现），
 * 包装 {@link JavaModelParser}，把资源包里的 {@code assets/<ns>/models/**.json}
 * 烘焙成与 BB 系格式同一管线的 {@link ObjGeometry}。
 *
 * <p>贴图引用按原版语义解析：{@code "block/stone"} → {@code minecraft:textures/block/stone.png}，
 * 带命名空间的 {@code "mymod:item/foo"} → {@code mymod:textures/item/foo.png}。
 *
 * <p>与 {@code .geo.json} 一样以 {@code .json} 结尾，故 {@link #supports} 显式排除后者，
 * 且分派优先级最低（0），保证更专门的格式先认领。
 */
@ApiStatus.Internal
public final class VanillaJsonFormatParser implements IModelParser {

    @Override
    public boolean supports(ResourceLocation id) {
        String path = id.getPath();
        return path.endsWith(".json") && !path.endsWith(".geo.json");
    }

    @Override
    public ObjGeometry parse(ResourceLocation id, IModelContext ctx, ObjParseOptions options) {
        JsonObject root;
        try (BufferedReader reader = ParseSupport.open(ctx, id)) {
            JsonElement parsed;
            try {
                parsed = JsonParser.parseReader(reader);
            } catch (RuntimeException e) {
                throw new ObjParseException("java model 不是合法 JSON", id, e);
            }
            if (!parsed.isJsonObject()) {
                throw new ObjParseException("java model 顶层不是对象", id);
            }
            root = parsed.getAsJsonObject();
        } catch (IOException e) {
            throw new ObjParseException("java model 读取失败", id, e);
        }
        if (!root.has("elements") && !root.has("parent")) {
            throw new ObjParseException("JSON 里没有 elements / parent，不是 java model（动画请走 registerAnimation）", id);
        }
        // JavaModelParser 按调用持有临时状态，每次解析新建实例
        return new JavaModelParser(path -> textureFor(id, path)).parse(id, root, options);
    }

    /** 原版贴图引用 → 纹理资源 id；非法引用返回 null（该材质走白图）。 */
    private static ResourceLocation textureFor(ResourceLocation modelId, String reference) {
        if (reference == null || reference.isEmpty() || reference.startsWith("#")) {
            return null;   // 引用链已由 JavaModelParser 先展开，这里只兜漏网
        }
        String namespace = modelId.getNamespace();
        String path = reference;
        int colon = path.indexOf(':');
        if (colon >= 0) {
            namespace = path.substring(0, colon);
            path = path.substring(colon + 1);
        }
        if (!path.startsWith("textures/")) {
            path = "textures/" + path;
        }
        if (!path.endsWith(".png")) {
            path = path + ".png";
        }
        try {
            return ResourceLocation.fromNamespaceAndPath(namespace, path);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    @Override
    public ObjParseOptions defaults() {
        return ObjParseOptions.presetBlockbench();
    }

    /** {@code .json} 与动画 / 其他 JSON 同后缀，不参与目录批量扫描，要求逐个显式注册。 */
    @Override
    public boolean bulkDiscoverable() {
        return false;
    }

    @Override
    public int priority() {
        return 0;
    }
}
