package net.objmeshlib.internal.client.preview;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.phys.Vec3;
import net.objmeshlib.internal.obj.LooseObjLoader;
import net.objmeshlib.internal.util.ObjLog;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/** 每个放置实例一个目录。读入存档时只接受实例内的模型，不信任存档提供的绝对路径。 */
final class PlacementStore {
    /** 自由世界坐标（沿用面板调好的锚点）。 */
    static final String MODE_FREE = "free";
    /** 吸附到方块格：整数方块 + 格心，跨重启仍对齐方块网格。 */
    static final String MODE_BLOCK = "block";

    private static final Gson JSON = new GsonBuilder().setPrettyPrinting().create();
    private final Path root;
    private final Path directory;

    record Entry(String id, String name, Vec3 position, String mode, String group, JsonObject settings,
                 @Nullable Path model, @Nullable ResourceLocation resource) {}

    /** 归组名只是标签（不进路径），所以限长＋去控制字符即可；空串＝散件。 */
    static String sanitizeGroup(@Nullable String raw) {
        if (raw == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        for (char c : raw.trim().toCharArray()) {
            if (c < 0x20 || c == 0x7F) {
                continue;
            }
            sb.append(c);
            if (sb.length() >= 48) {
                break;
            }
        }
        return sb.toString().trim();
    }

    /** 组名跟着 settings 存，旧记录没这个键就是散件；比写时不分大小写。 */
    static String groupOf(JsonObject settings) {
        return sanitizeGroup(settings == null ? null : str(settings, "group"));
    }

    static boolean sameGroup(String left, String right) {
        return left.equalsIgnoreCase(right);
    }

    @Nullable
    private static String str(JsonObject o, String key) {
        if (!o.has(key) || !o.get(key).isJsonPrimitive()) {
            return null;
        }
        try {
            return o.get(key).getAsString();
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    /** 放置模式只存在 settings 里，旧记录没有这个键就按自由坐标处理。 */
    static String modeOf(JsonObject settings) {
        if (settings != null && settings.has("placeMode") && settings.get("placeMode").isJsonPrimitive()) {
            try {
                if (MODE_BLOCK.equalsIgnoreCase(settings.get("placeMode").getAsString())) {
                    return MODE_BLOCK;
                }
            } catch (RuntimeException ignored) {
                // 手改坏字段不影响其它状态
            }
        }
        return MODE_FREE;
    }

    /** 方块模式：落到所在方块格的下底面中心（与 {@code align=ground} 直接贴地吻合）。 */
    static Vec3 snap(Vec3 pos) {
        return new Vec3(Math.floor(pos.x) + 0.5, Math.floor(pos.y), Math.floor(pos.z) + 0.5);
    }

    PlacementStore(Path root, String dimension) {
        this.root = root.toAbsolutePath().normalize();
        this.directory = this.root.resolve("data/objmeshlib").resolve(key(dimension));
    }

    static String key(String text) {
        return UUID.nameUUIDFromBytes(text.getBytes(StandardCharsets.UTF_8)).toString();
    }

    String scope() {
        return key(this.directory.toString());
    }

    static void writeJson(Path path, JsonObject json) throws IOException {
        Files.createDirectories(path.getParent());
        Path tmp = Files.createTempFile(path.getParent(), ".objmeshlib-", ".tmp");
        try {
            Files.writeString(tmp, JSON.toJson(json), StandardCharsets.UTF_8);
            try {
                Files.move(tmp, path, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(tmp, path, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(tmp);
        }
    }

    private void checkDirectory(boolean create) throws IOException {
        Path current = this.root;
        if (create) Files.createDirectories(current);
        Path real = current.toRealPath();
        for (Path part : this.root.relativize(this.directory)) {
            current = current.resolve(part);
            if (create && !Files.exists(current, LinkOption.NOFOLLOW_LINKS)) Files.createDirectory(current);
            real = real.resolve(part);
            if (!Files.isDirectory(current, LinkOption.NOFOLLOW_LINKS) || !current.toRealPath().equals(real)) {
                throw new IOException("放置目录包含外部链接");
            }
        }
    }

    List<Entry> read() throws IOException {
        List<Entry> entries = new ArrayList<>();
        if (!Files.exists(this.directory)) return entries;
        checkDirectory(false);
        try (var folders = Files.list(this.directory)) {
            for (Path folder : folders.filter(p -> p.getFileName().toString().matches("[a-f0-9]{12}")).sorted().toList()) {
                try {
                    entries.add(readEntry(folder));
                } catch (IOException | RuntimeException e) {
                    ObjLog.warn("跳过损坏的放置记录 {}：{}", folder, e.toString());
                }
            }
        }
        return entries;
    }

    private static void validate(Vec3 pos) throws IOException {
        if (!(Math.abs(pos.x) <= 30_000_000 && Math.abs(pos.y) <= 30_000_000 && Math.abs(pos.z) <= 30_000_000)) {
            throw new IOException("放置坐标无效");
        }
    }

    private static Path local(Path base, String name) throws IOException {
        Path relative = Path.of(name);
        if (relative.isAbsolute() || name.contains(":") || name.startsWith("\\") || name.startsWith("/")) {
            throw new IOException("需要相对路径");
        }
        Path file = base.resolve(relative).normalize();
        if (!file.startsWith(base) || !Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)
                || !file.toRealPath().equals(base.toRealPath().resolve(base.relativize(file)))) {
            throw new IOException("模型文件缺失或超出存档范围");
        }
        return file;
    }

    private Entry readEntry(Path folder) throws IOException {
        if (!Files.isDirectory(folder, LinkOption.NOFOLLOW_LINKS)
                || !folder.toRealPath().equals(this.directory.toRealPath().resolve(folder.getFileName()))) {
            throw new IOException("无效的实例目录");
        }
        Path info = local(folder, "placement.json");
        if (Files.size(info) > 65536) throw new IOException("放置记录过大");
        JsonObject o = JsonParser.parseString(Files.readString(info)).getAsJsonObject();
        Vec3 pos = new Vec3(o.get("x").getAsDouble(), o.get("y").getAsDouble(), o.get("z").getAsDouble());
        validate(pos);
        Path model = null;
        ResourceLocation resource = null;
        String name;
        if (o.has("file")) {
            model = local(folder, o.get("file").getAsString());
            name = model.getFileName().toString();
            if (!model.startsWith(folder.resolve("assets/placed"))
                    || !name.toLowerCase(Locale.ROOT).matches(".+\\.(obj|json|bbmodel)")) {
                throw new IOException("无效的模型路径");
            }
        } else {
            resource = ResourceLocation.parse(o.get("resource").getAsString());
            if (resource.getPath().contains("..")) throw new IOException("无效的资源路径");
            name = resource.toString();
        }
        JsonObject settings = o.has("settings") && o.get("settings").isJsonObject()
                ? o.getAsJsonObject("settings") : new JsonObject();
        return new Entry(folder.getFileName().toString(), name, pos, modeOf(settings), groupOf(settings),
                settings, model, resource);
    }

    Entry add(Vec3 pos, JsonObject settings, @Nullable Path file, @Nullable ResourceLocation resource,
              Collection<Path> dependencies) throws IOException {
        validate(pos);
        checkDirectory(true);
        String id = UUID.randomUUID().toString().substring(0, 13).replace("-", "");
        Path staging = Files.createTempDirectory(this.directory, ".placing-");
        try {
            JsonObject o = new JsonObject();
            o.addProperty("x", pos.x);
            o.addProperty("y", pos.y);
            o.addProperty("z", pos.z);
            settings.addProperty("placeMode", modeOf(settings));
            String group = groupOf(settings);
            if (group.isEmpty()) {
                settings.remove("group");
            } else {
                settings.addProperty("group", group);
            }
            o.add("settings", settings);
            if (file != null) {
                Path model = file.toRealPath();
                Path base = LooseObjLoader.assetRoot(model.getParent());
                Path target = staging.resolve("assets/placed");
                Path copy = copyAsset(model, base, target);
                o.addProperty("file", staging.relativize(copy).toString().replace('\\', '/'));
                for (Path dependency : dependencies) copyAsset(dependency.toRealPath(), base, target);
            } else if (resource != null) {
                o.addProperty("resource", resource.toString());
            } else {
                throw new IOException("没有可放置的模型");
            }
            writeJson(staging.resolve("placement.json"), o);
            readEntry(staging);
            Path folder = this.directory.resolve(id);
            Files.move(staging, folder);
            return readEntry(folder);
        } catch (IOException | RuntimeException e) {
            // 校验不过就整棵删掉，否则 .placing-* 会在存档里越积越多（read() 不认它，但占地方）
            deleteTree(staging);
            throw e;
        }
    }

    private static Path copyAsset(Path file, Path base, Path target) throws IOException {
        if (!file.startsWith(base) || !Files.isRegularFile(file)) throw new IOException("资源不在模型目录内");
        Path copy = target.resolve(base.relativize(file));
        Files.createDirectories(copy.getParent());
        return Files.copy(file, copy);
    }

    void remove(Entry entry) throws IOException {
        checkDirectory(false);
        if (!entry.id().matches("[a-f0-9]{12}")) throw new IOException("无效的放置编号");
        // 移出活动列表，保留可手动恢复的副本，不递归删除存档中的任何目录。
        // 同一个编号只可能是重新放了一次的巧合，旧的那份直接覆盖。
        Files.move(this.directory.resolve(entry.id()), this.directory.resolve(".removed-" + entry.id()),
                StandardCopyOption.REPLACE_EXISTING);
    }

    /**
     * 改一条记录的坐标（整组平移用）。
     *
     * @return 回读出来的新记录，调用方拿它替换内存里的 {@link Entry}
     */
    Entry shift(Entry entry, Vec3 to) throws IOException {
        Vec3 target = MODE_BLOCK.equals(entry.mode()) ? snap(to) : to;
        validate(target);
        JsonObject o = open(entry.id());
        o.addProperty("x", target.x);
        o.addProperty("y", target.y);
        o.addProperty("z", target.z);
        return save(entry.id(), o);
    }

    /** 改一条记录的归组名；空串表示退回散件。 */
    Entry retag(Entry entry, @Nullable String group) throws IOException {
        JsonObject o = open(entry.id());
        JsonObject settings = o.has("settings") && o.get("settings").isJsonObject()
                ? o.getAsJsonObject("settings") : new JsonObject();
        String name = sanitizeGroup(group);
        if (name.isEmpty()) {
            settings.remove("group");
        } else {
            settings.addProperty("group", name);
        }
        o.add("settings", settings);
        return save(entry.id(), o);
    }

    private JsonObject open(String id) throws IOException {
        Path folder = instance(id);
        if (Files.size(folder.resolve("placement.json")) > 65536) throw new IOException("放置记录过大");
        JsonObject o = JsonParser.parseString(Files.readString(folder.resolve("placement.json"),
                StandardCharsets.UTF_8)).getAsJsonObject();
        if (!o.has("x") || !o.has("y") || !o.has("z")) {
            throw new IOException("放置记录缺坐标");
        }
        return o;
    }

    /**
     * 原子写回后立刻按读取路径回校验一遍：改坏一条记录等于悄悄删掉它，
     * 所以宁可在命令里报错也不要留一个 {@code read()} 会跳过的文件。
     */
    private Entry save(String id, JsonObject json) throws IOException {
        Path folder = instance(id);
        writeJson(folder.resolve("placement.json"), json);
        return readEntry(folder);
    }

    private Path instance(String id) throws IOException {
        if (!id.matches("[a-f0-9]{12}")) throw new IOException("无效的放置编号");
        checkDirectory(false);
        Path folder = this.directory.resolve(id);
        if (!Files.isDirectory(folder, LinkOption.NOFOLLOW_LINKS)) throw new IOException("副本目录不存在");
        return folder;
    }

    /** 递归删掉自己刚建的暂存目录（只用于失败回滚，不碰活动副本）。 */
    private static void deleteTree(Path root) {
        if (root == null || !Files.exists(root)) {
            return;
        }
        try (var walk = Files.walk(root)) {
            for (Path part : walk.sorted(Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(part);
            }
        } catch (IOException e) {
            ObjLog.warn("清理放置暂存目录失败 {}：{}", root, e.toString());
        }
    }
}
