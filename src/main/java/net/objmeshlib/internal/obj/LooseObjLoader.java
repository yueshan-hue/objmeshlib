package net.objmeshlib.internal.obj;

import net.minecraft.resources.ResourceLocation;
import net.objmeshlib.api.ObjParseException;
import net.objmeshlib.api.ObjParseOptions;
import net.objmeshlib.api.mesh.ObjGeometry;
import net.objmeshlib.api.mesh.ObjMaterial;
import net.objmeshlib.internal.bb.BbTextureStore;
import net.objmeshlib.internal.util.ObjLog;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Consumer;

/** 磁盘预览只替换材质和贴图查找逻辑，几何和 MTL 数值仍走资源包解析器。 */
@ApiStatus.Internal
public final class LooseObjLoader {
    private final Path directory;
    private final Path root;
    private final BbTextureStore textures;
    private final Consumer<Path> dependency;
    private final Map<Path, ResourceLocation> resolved = new HashMap<>();

    private LooseObjLoader(Path directory, BbTextureStore textures, Consumer<Path> dependency) {
        this.directory = directory;
        this.textures = textures;
        this.dependency = dependency;
        this.root = assetRoot(directory);
    }

    /** 保存模型副本时沿用解析器的目录边界和相对路径。 */
    public static Path assetRoot(Path directory) {
        // 允许标准资源包的 models/ 引用同一命名空间的 textures/。
        Path base = directory;
        for (Path p = directory; p.getParent() != null; p = p.getParent()) {
            Path namespace = p.getParent();
            if (p.endsWith("models") && namespace.getParent() != null && namespace.getParent().endsWith("assets")) {
                base = namespace;
                break;
            }
        }
        return base;
    }

    public static ObjGeometry parse(Path file, ResourceLocation id, ObjParseOptions options,
                                    BbTextureStore textures) throws IOException {
        return parse(file, id, options, textures, ignored -> {});
    }

    public static ObjGeometry parse(Path file, ResourceLocation id, ObjParseOptions options,
                                    BbTextureStore textures, Consumer<Path> dependency) throws IOException {
        Path obj = file.toRealPath();
        LooseObjLoader loader = new LooseObjLoader(obj.getParent(), textures, dependency);
        try (var reader = Files.newBufferedReader(obj)) {
            return ObjParser.parse(id, reader, options, loader::loadMaterials);
        }
    }

    private Map<String, ObjMaterial> loadMaterials(ResourceLocation id, List<String> files) {
        Map<String, ObjMaterial> result = new HashMap<>();
        for (String name : files) {
            String ref = name.toLowerCase(Locale.ROOT).endsWith(".mtl") ? name : name + ".mtl";
            Path mtl = localFile(directory, ref, ".mtl");
            if (mtl == null) {
                ObjLog.warn("预览找不到本地材质库 {}，使用纯色 (来自 {})", name, id);
                continue;
            }
            MtlParser parser = new MtlParser((obj, path) -> texture(mtl.getParent(), path));
            try (var reader = Files.newBufferedReader(mtl)) {
                dependency.accept(mtl);
                parser.parse(id, id, reader);
                result.putAll(parser.materials());
            } catch (IOException | IllegalArgumentException | ObjParseException e) {
                ObjLog.warn("预览读取材质库失败 {}，使用纯色：{}", mtl, e.toString());
            }
        }
        return result;
    }

    @Nullable
    private ResourceLocation texture(Path mtlDir, String raw) {
        String name = raw.replace('\\', '/');
        if (name.lastIndexOf('.') <= name.lastIndexOf('/')) name += ".png";
        Path png = localFile(mtlDir, name, ".png");
        if (png == null && !directory.equals(mtlDir)) png = localFile(directory, name, ".png");
        if (png == null) png = localFile(root.resolve("textures"), name, ".png");
        if (png == null && !root.equals(directory)) {
            Path subdir = root.resolve("models").relativize(directory);
            png = localFile(root.resolve("textures").resolve(subdir), name, ".png");
        }
        if (png == null) {
            ObjLog.warn("预览找不到本地 PNG 贴图 {} (来自 {})", raw, mtlDir);
            return null;
        }
        return resolved.computeIfAbsent(png, path -> {
            dependency.accept(path);
            return textures.registerExternal(path);
        });
    }

    /** 外部文件里的路径不能越过模型目录或资源包命名空间，也不跟随指向外部的链接。 */
    @Nullable
    private Path localFile(Path base, String reference, String suffix) {
        String name = reference.replace('\\', '/');
        if (name.startsWith("/") || name.contains(":") || !name.toLowerCase(Locale.ROOT).endsWith(suffix)) {
            return null;
        }
        try {
            Path candidate = base.resolve(name).normalize();
            if (!candidate.startsWith(root) || !Files.isRegularFile(candidate)) return null;
            Path real = candidate.toRealPath();
            return real.startsWith(root) && real.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(suffix)
                    ? real : null;
        } catch (IOException | InvalidPathException e) {
            return null;
        }
    }
}
