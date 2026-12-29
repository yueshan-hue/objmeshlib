package net.objmeshlib.internal.client.preview;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;
import net.objmeshlib.internal.Bootstrap;
import net.objmeshlib.internal.util.ObjLog;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** 只从客户端主线程访问。离开世界或换维度时卸载旧实例，保留磁盘副本。 */
final class WorldPlacements {
    private static final class Instance {
        PlacementStore.Entry entry;
        ModelPreview model;
        boolean failed;

        Instance(PlacementStore.Entry entry) {
            this.entry = entry;
        }

        String label() {
            Vec3 p = this.entry.position();
            String group = this.entry.group().isEmpty() ? "" : "[" + this.entry.group() + "] ";
            return String.format(Locale.ROOT, "%s%s%s  %.2f %.2f %.2f  %s", this.failed ? "加载失败 " : "",
                    group, this.entry.mode(), p.x, p.y, p.z, this.entry.name()).strip();
        }
    }

    private final Map<String, Instance> items = new LinkedHashMap<>();
    @Nullable private ClientLevel level;
    @Nullable private PlacementStore store;
    private String description = "未进入世界";

    @Nullable String scope() {
        return this.store == null ? null : this.store.scope();
    }

    String description() {
        return this.description;
    }

    void sync(Minecraft mc) {
        if (this.level == mc.level && (mc.level == null || this.store != null)) return;
        if (this.level != mc.level) {
            for (Instance item : this.items.values()) {
                if (item.model != null) item.model.releasePlacement();
            }
            this.items.clear();
            this.store = null;
            this.level = mc.level;
            this.description = "未进入世界";
            ModelPreview.INSTANCE.enterScope(null);
        }
        if (mc.level == null) return;
        Path root;
        String dimension = mc.level.dimension().location().toString();
        if (mc.getSingleplayerServer() != null) {
            root = mc.getSingleplayerServer().getWorldPath(LevelResource.ROOT);
            this.description = "本地存档 · " + dimension;
        } else if (mc.getCurrentServer() != null) {
            String server = mc.getCurrentServer().ip.toLowerCase(Locale.ROOT);
            root = Bootstrap.configDir().resolve("objmeshlib/servers").resolve(PlacementStore.key(server));
            this.description = "仅本机 · " + dimension;
        } else {
            this.description = "无法识别当前世界";
            return;
        }
        this.store = new PlacementStore(root, dimension);
        ModelPreview.INSTANCE.enterScope(this.store.scope());
        try {
            for (PlacementStore.Entry entry : this.store.read()) {
                this.items.put(entry.id(), new Instance(entry));
            }
        } catch (IOException | RuntimeException e) {
            this.description = "放置目录读取失败";
            ObjLog.warn("读取世界放置记录失败：{}", e.toString());
        }
    }

    String place(ModelPreview preview, @Nullable Vec3 position) {
        Minecraft mc = Minecraft.getInstance();
        sync(mc);
        if (this.store == null || mc.player == null) return "!请先进入世界";
        try {
            PlacementStore.Entry entry = preview.placeIn(this.store, mc.player, position);
            this.items.put(entry.id(), new Instance(entry));
            Vec3 p = entry.position();
            return "已放置 " + entry.name() + "（" + entry.mode()
                    + (entry.group().isEmpty() ? "" : " · 组 " + entry.group()) + "）· "
                    + String.format(Locale.ROOT, "%.2f %.2f %.2f", p.x, p.y, p.z) + " · " + entry.id();
        } catch (IOException | RuntimeException e) {
            return "!无法放置：" + e.getMessage();
        }
    }

    /** 按组名汇总当前维度的副本（含散件），只读不碰磁盘。 */
    String groups(@Nullable String name) {
        sync(Minecraft.getInstance());
        if (name == null || name.isEmpty()) {
            Map<String, List<Instance>> buckets = new LinkedHashMap<>();
            for (Instance item : this.items.values()) {
                String key = item.entry.group().isEmpty() ? "（散件）" : item.entry.group();
                buckets.computeIfAbsent(key, k -> new ArrayList<>()).add(item);
            }
            if (buckets.isEmpty()) {
                return this.description + " · 还没有放置副本";
            }
            StringBuilder out = new StringBuilder(this.description).append(" · ").append(buckets.size()).append(" 组");
            buckets.forEach((key, list) -> out.append('\n').append(key).append("  ").append(list.size()).append(" 件"));
            return out.toString();
        }
        List<Instance> hits = matching(name);
        if (hits.isEmpty()) {
            return "!当前维度没有名为 " + name + " 的组（groups 看清单）";
        }
        StringBuilder out = new StringBuilder(name).append("  ").append(hits.size()).append(" 件");
        for (Instance item : hits) {
            out.append('\n').append(item.entry.id()).append("  ").append(item.label());
        }
        return out.toString();
    }

    /** 整组平移：块吸附的副本平移后重新贴格心，内存里的条目就地更新而不重新解析模型。 */
    String moveGroup(String name, Vec3 delta) {
        sync(Minecraft.getInstance());
        if (this.store == null) return "!请先进入世界";
        List<Instance> hits = matching(name);
        if (hits.isEmpty()) {
            return "!当前维度没有名为 " + name + " 的组（groups 看清单）";
        }
        int moved = 0;
        try {
            for (Instance item : hits) {
                Vec3 from = item.entry.position();
                item.entry = this.store.shift(item.entry, new Vec3(from.x + delta.x, from.y + delta.y, from.z + delta.z));
                moved++;
            }
        } catch (IOException | RuntimeException e) {
            return "!整组平移失败（已动 " + moved + "/" + hits.size() + " 件）：" + e.getMessage();
        }
        return "已平移 " + name + " 组 " + moved + " 件 · "
                + String.format(Locale.ROOT, "%+.2f %+.2f %+.2f", delta.x, delta.y, delta.z);
    }

    /** 把一份已存在的副本归到某组（空名／{@code clear} 退回散件）。 */
    String retag(String id, @Nullable String name) {
        sync(Minecraft.getInstance());
        if (this.store == null) return "!请先进入世界";
        Instance item = this.items.get(id);
        if (item == null) return "!当前维度没有编号 " + id + " 的副本";
        String group = name == null || name.equalsIgnoreCase("clear") ? "" : PlacementStore.sanitizeGroup(name);
        try {
            item.entry = this.store.retag(item.entry, group);
        } catch (IOException | RuntimeException e) {
            return "!归组失败：" + e.getMessage();
        }
        return group.isEmpty() ? "已把 " + id + " 退回散件" : "已把 " + id + " 归入 " + group;
    }

    /** 整组移除：逐件走 {@link #remove} 的同一套改名保留，不递归删目录。 */
    String removeGroup(String name) {
        sync(Minecraft.getInstance());
        if (this.store == null) return "!请先进入世界";
        List<Instance> hits = matching(name);
        if (hits.isEmpty()) {
            return "!当前维度没有名为 " + name + " 的组（groups 看清单）";
        }
        int removed = 0;
        for (Instance item : hits) {
            String one = remove(item.entry.id());
            if (one.startsWith("!")) {
                return "!整组移除失败（已动 " + removed + "/" + hits.size() + " 件）" + one;
            }
            removed++;
        }
        return "已移除 " + name + " 组 " + removed + " 件（存档里的目录改名保留）";
    }

    private List<Instance> matching(String name) {
        String want = PlacementStore.sanitizeGroup(name);
        List<Instance> hits = new ArrayList<>();
        for (Instance item : this.items.values()) {
            if (PlacementStore.sameGroup(item.entry.group(), want)) {
                hits.add(item);
            }
        }
        return hits;
    }

    String remove(String id) {
        sync(Minecraft.getInstance());
        Instance item = this.items.get(id);
        if (this.store == null || item == null) return "!当前维度没有该编号的放置模型";
        try {
            this.store.remove(item.entry);
        } catch (IOException e) {
            return "!移除失败：" + e.getMessage();
        }
        this.items.remove(id);
        if (item.model != null) item.model.releasePlacement();
        return "已移除 " + item.entry.name();
    }

    String summary() {
        StringBuilder out = new StringBuilder(this.description).append(" · ").append(this.items.size()).append(" 件");
        this.items.forEach((id, item) -> out.append('\n').append(id).append("  ").append(item.label()));
        return out.toString();
    }

    JsonArray list() {
        JsonArray result = new JsonArray();
        this.items.forEach((id, item) -> {
            JsonObject json = new JsonObject();
            json.addProperty("id", id);
            json.addProperty("label", item.label());
            json.addProperty("loaded", item.model != null);
            json.addProperty("failed", item.failed);
            json.addProperty("mode", item.entry.mode());
            json.addProperty("group", item.entry.group());
            result.add(json);
        });
        return result;
    }

    void render(Minecraft mc, RenderLevelStageEvent event) {
        sync(mc);
        if (this.items.isEmpty()) return;
        Vec3 camera = event.getCamera().getPosition();
        double range = (mc.options.getEffectiveRenderDistance() + 1) * 16.0;
        MultiBufferSource.BufferSource buffers = mc.renderBuffers().bufferSource();
        boolean loaded = false;
        boolean drawn = false;
        for (Instance item : this.items.values()) {
            Vec3 anchor = item.entry.position();
            if (item.failed || anchor.distanceToSqr(camera) > range * range) continue;
            try {
                // 分帧载入以避免进世界时集中解析所有文件。
                if (item.model == null) {
                    if (loaded) continue;
                    loaded = true;
                    item.model = ModelPreview.placed(item.entry);
                }
                item.model.drawPlacement(event, buffers, anchor);
                drawn = true;
            } catch (RuntimeException | IOException e) {
                item.failed = true;
                ObjLog.warn("放置模型 {} 渲染失败：{}", item.entry.id(), e.toString());
            }
        }
        if (drawn) buffers.endBatch();
    }
}
