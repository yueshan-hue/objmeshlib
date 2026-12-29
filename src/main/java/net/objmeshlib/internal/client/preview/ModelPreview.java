package net.objmeshlib.internal.client.preview;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.ByteBufferBuilder;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.MeshData;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.blaze3d.vertex.VertexFormat;
import net.minecraft.Util;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.RenderStateShard;
import net.minecraft.client.renderer.texture.AbstractTexture;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.api.distmarker.OnlyIn;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;
import net.objmeshlib.api.ObjMeshLib;
import net.objmeshlib.api.ObjParseOptions;
import net.objmeshlib.api.anim.AnimationClip;
import net.objmeshlib.api.anim.AnimationPlayer;
import net.objmeshlib.api.anim.AnimationResource;
import net.objmeshlib.api.anim.SkeletonPose;
import net.objmeshlib.api.debug.DebugTransform;
import net.objmeshlib.api.math.ObjMath;
import net.objmeshlib.api.mesh.ObjBounds;
import net.objmeshlib.api.mesh.ObjGeometry;
import net.objmeshlib.api.mesh.ObjMaterial;
import net.objmeshlib.api.mesh.ObjMaterialGroup;
import net.objmeshlib.api.render.ObjMeshRenderer;
import net.objmeshlib.api.render.ObjRenderOptions;
import net.objmeshlib.api.render.ObjRenderTypes;
import net.objmeshlib.internal.Bootstrap;
import net.objmeshlib.internal.MeshManagerImpl;
import net.objmeshlib.internal.bb.BbModelParser;
import net.objmeshlib.internal.bb.BbTextureStore;
import net.objmeshlib.internal.bb.GeoJsonParser;
import net.objmeshlib.internal.bb.JavaModelParser;
import net.objmeshlib.internal.obj.LooseObjLoader;
import net.objmeshlib.internal.util.ObjLog;
import org.jetbrains.annotations.Nullable;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.lwjgl.opengl.GL11;

import java.io.File;
import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitOption;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.OptionalDouble;

/**
 * 模型预览通路（内部实现；渲染 dev/生产均挂载，聊天命令仅开发环境注册）。
 *
 * <p>游戏内面板、网页和开发命令共用同一个预览。模型来自资源包或磁盘上的
 * OBJ、bbmodel、geo.json 和原版模型 JSON，
 * 并用一组开关（镜像 Z / 翻 V / 缩放 / 双面 / 旋转 / 缩放）当场校准轴向与 UV。
 *
 * <h2>矩阵约定</h2>
 * 世界渲染时 {@code LevelRenderer} 已经把相机矩阵压进了 {@code RenderSystem} 的全局
 * 模型视图栈，而交给 {@code RenderLevelStageEvent} 的 {@link PoseStack} 是全新的单位栈
 * （原版实体只往里写「物体坐标 − 相机坐标」）。因此这里同样只做
 * {@code translate(anchor − camera)}，其余旋转变换交给全局相机矩阵，
 * 与原版实体表现一致。
 *
 * <h2>为什么默认走 CPU 提交</h2>
 * 预览工具首先要「一定能画出来」。VBO 路径要求全亮 + 无 tint + 无 overlay 才能启用，
 * 且一旦显存对象有问题就是整块空白，所以 {@code gpu} 默认关闭，
 * 需要验证 VBO 通路时用 {@code /objpreview gpu on} 打开。
 *
 * <h2>状态持久化</h2>
 * 预览配置按模型保存，已放置的副本由 {@link WorldPlacements} 按世界和维度管理。
 */
@OnlyIn(Dist.CLIENT)
public final class ModelPreview {
    /** 单例：预览是一个进程级调试工具，不需要多份状态。 */
    public static final ModelPreview INSTANCE = new ModelPreview();
    static final WorldPlacements PLACEMENTS = new WorldPlacements();

    private static final String STATE_FILE = "objmeshlib_preview.json";
    private static final String ALIAS_NAMESPACE = ObjMeshLib.MOD_ID;
    /** 画在玩家前方多远（方块）。 */
    private static final double DEFAULT_DISTANCE = 3.0;

    private final DebugTransform transform = new DebugTransform();
    private final Quaternionf spinQuaternion = new Quaternionf();
    private final ArrayDeque<Runnable> deferred = new ArrayDeque<>();
    private final List<Path> queue = new ArrayList<>();
    private final Vector3f alignOffset = new Vector3f();
    private JsonObject profiles = new JsonObject();
    private final LinkedHashSet<Path> dependencies = new LinkedHashSet<>();
    @Nullable private String anchorScope;
    @Nullable private String currentScope;
    @Nullable private String placementId;
    @Nullable private Path dependenciesOwner;
    @Nullable private Vec3 lastDrawnAnchor;
    private String placeMode = PlacementStore.MODE_FREE;
    /** 后续 place 的默认归组名；空串＝散件（多方块结构靠它拼一组）。 */
    private String placeGroup = "";

    private boolean stateRead;
    private boolean visible;
    private boolean follow = true;
    private boolean showBox = true;
    private boolean spin;
    private boolean gpu;
    private boolean probe;
    private boolean probeLogged;
    private float spinSpeed = 45.0F;
    private double distance = DEFAULT_DISTANCE;
    private String alignMode = "center";

    private double anchorX;
    private double anchorY;
    private double anchorZ;
    private boolean hasAnchor;

    // 解析开关（校准用，改一个就要重解析）
    private float parseScale = 1.0F / 16.0F;
    private float objParseScale = 1.0F;
    private boolean mirrorZ = true;
    private boolean flipV = true;
    private boolean doubleSided = true;

    @Nullable
    private Path currentFile;
    @Nullable
    private ResourceLocation shown;
    @Nullable
    private ResourceLocation installedPreview;
    @Nullable
    private ObjGeometry geometry;
    private boolean dirty;
    private long lastFrameNano;
    private float spinAngle;
    @Nullable
    private String lastDir;
    private int queueIndex = -1;
    private int renderFailures;

    // 截帧自证：拿不到桌面也能从 PNG 读出探针到底画没画
    private int snapCountdown = -1;
    private int snapDelay = 30;
    private boolean snapOnLoad;
    private int snapSeq;
    /** 探针的免深度图层缓存；键见 {@link #probeEntity}。 */
    private final Map<String, RenderType> probeLayers = new LinkedHashMap<>();

    // 内嵌动画（.bbmodel 的 animations[]）：预览工具本来就是来看「动没动对」的，默认自动播
    private boolean animate = true;
    private float animSpeed = 1.0F;
    /** NaN = 自由播放；否则每帧钉在这个秒数（定格拖时间轴）。 */
    private float animTime = Float.NaN;
    @Nullable
    private String clipName;                         // null = 剪辑表里的第一个
    @Nullable
    private AnimationPlayer player;
    @Nullable
    private AnimationResource playerResource;
    @Nullable
    private SkeletonPose activePose;
    /**
     * 待执行的定格扫帧序列（秒）。每到一个时间点就把时间轴钉那儿截一帧，
     * 一趟启动能出整条曲线的证据；也可以直接写进状态文件的 {@code animSweep}
     * 让客户端自己跑完（离线复验用的就是这条路）。
     */
    private final List<Float> sweepTimes = new ArrayList<>();

    private ModelPreview() {
    }

    // ------------------------------------------------------------------
    // 命令入口（一律返回一句话给玩家看）
    // ------------------------------------------------------------------

    /** 显示磁盘上的模型文件。 */
    public String show(Path file) {
        file = file.toAbsolutePath().normalize();
        if (!Files.isRegularFile(file)) {
            return fail("文件不存在：" + file);
        }
        String ext = file.getFileName().toString().toLowerCase(Locale.ROOT);
        if (!ext.endsWith(".obj") && !ext.endsWith(".bbmodel") && !ext.endsWith(".json")) {
            return fail("磁盘直读支持 .obj / .bbmodel / .geo.json / .json（java model）");
        }
        // .json 排除非模型文件（动画等）——先检查文件头是否含 "elements" 或 "minecraft:geometry"
        if (ext.endsWith(".json") && !ext.endsWith(".geo.json") && !looksLikeModelJson(file)) {
            return fail("该 .json 不是 java model（缺少 elements 数组）：" + file.getFileName());
        }
        ensureStateRead();
        selectProfile(profileKey(file, null));
        this.currentFile = file;
        this.queueIndex = this.queue.indexOf(file);
        this.visible = true;
        String note = applyLoad();
        save();
        if (this.geometry == null || this.geometry.groups().isEmpty()) return fail(note);
        return "已预览 " + file.getFileName() + " → " + this.shown + (note.isEmpty() ? "" : "（" + note + "）");
    }

    /** 显示资源包里的网格（OBJ 或 bbmodel 都行，走正常声明 + 重载链路）。 */
    public String showResource(ResourceLocation id) {
        ensureStateRead();
        selectProfile(profileKey(null, id));
        this.currentFile = null;
        this.queueIndex = -1;
        this.shown = id;
        this.visible = true;
        this.dirty = true;
        ObjMeshLib.meshes().declare(id);
        save();
        applyLoad();
        if (this.geometry == null || this.geometry.groups().isEmpty()) {
            return "已声明 " + id + "，但当前缓存里还没有它的几何（可能是路径写错，或要等一次 F3+T 重载）";
        }
        return "已预览 " + id + "：" + this.geometry;
    }

    /** 重新解析当前文件 / 重新取当前资源（改了解析开关后用）。 */
    public String reload() {
        this.dirty = true;
        String note = applyLoad();
        if (this.geometry == null || this.geometry.groups().isEmpty()) {
            return fail("重载失败" + (note.isEmpty() ? "" : "：" + note));
        }
        return "已重载 " + this.shown + "：" + this.geometry + (note.isEmpty() ? "" : "（" + note + "）");
    }

    /** 扫描目录，把 OBJ、bbmodel、geo.json 和原版模型 JSON 收进候选列表。 */
    public String scan(Path dir) {
        ensureStateRead();
        dir = dir.toAbsolutePath().normalize();
        if (!Files.isDirectory(dir)) {
            return fail("目录不存在：" + dir);
        }
        this.lastDir = dir.toString();
        this.queue.clear();
        List<Path> found = new ArrayList<>();
        // 用 walkFileTree 而不是 Files.walk：真实样本库里存在 Windows 打不开的目录名
        // （例如结尾带点的 J.E.T.），流式遍历会抛 UncheckedIOException 把整次扫描废掉，
        // 而 visitor 允许只跳过那一个条目。
        try {
            Files.walkFileTree(dir, EnumSet.noneOf(FileVisitOption.class), 8, new SimpleFileVisitor<Path>() {
                @Override
                public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                    String name = file.getFileName().toString().toLowerCase(Locale.ROOT);
                    if (name.endsWith(".obj") || name.endsWith(".bbmodel") || name.endsWith(".geo.json")) {
                        found.add(file);
                    } else if (name.endsWith(".json") && !name.endsWith(".geo.json")) {
                        // 只收模型 json（含 "elements"），跳过 preview.png 等无关文件
                        if (looksLikeModelJson(file)) {
                            found.add(file);
                        }
                    }
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFileFailed(Path file, IOException exc) {
                    ObjLog.debug("预览扫描跳过打不开的 {}：{}", file, exc.toString());
                    return FileVisitResult.CONTINUE;
                }
            });
        } catch (IOException e) {
            return fail("扫描失败：" + e);
        }
        found.sort(Comparator.comparing(Path::toString));
        this.queue.addAll(found);
        this.queueIndex = this.currentFile == null ? -1 : this.queue.indexOf(this.currentFile);
        if (this.queueIndex < 0 && !this.queue.isEmpty()) this.queueIndex = 0;
        save();
        if (this.queue.isEmpty()) {
            return fail("目录里没有模型文件：" + dir);
        }
        return "候选 " + this.queue.size() + " 个（" + dir + "），next / prev 翻页";
    }

    /** 在候选列表里翻页并立即显示。 */
    public String step(int delta) {
        if (this.queue.isEmpty()) {
            return fail("候选列表是空的：先 /objpreview list <目录>");
        }
        this.queueIndex = Math.clamp(this.queueIndex + delta, 0, this.queue.size() - 1);
        return show(this.queue.get(this.queueIndex));
    }

    /** 直接跳到候选列表第 index 个（从 1 数）。 */
    public String showIndex(int index) {
        if (this.queue.isEmpty()) {
            return fail("候选列表是空的：先 /objpreview list <目录>");
        }
        if (index < 1 || index > this.queue.size()) {
            return fail("序号超出范围：1 … " + this.queue.size());
        }
        this.queueIndex = index - 1;
        return show(this.queue.get(this.queueIndex));
    }

    /** 只改候选列表里的当前项而不重读磁盘（例如只想改包围盒开关）。 */
    public String setCurrentIndex(int index) {
        if (index >= 1 && index <= this.queue.size()) {
            this.queueIndex = index - 1;
            save();
            return "当前候选 = 第 " + index + " 个（" + this.queue.get(this.queueIndex).getFileName() + "）";
        }
        return fail("序号超出范围：1 … " + this.queue.size());
    }

    /** 把锚点固定在脚下前方。 */
    public String anchorAtPlayer(Entity entity) {
        this.anchorScope = PLACEMENTS.scope();
        Vec3 look = entity.getLookAngle();
        this.anchorX = entity.getX() + look.x * this.distance;
        this.anchorY = entity.getY() + 0.6 + look.y * this.distance;
        this.anchorZ = entity.getZ() + look.z * this.distance;
        this.hasAnchor = true;
        this.follow = false;
        save();
        return "锚点已固定为 " + String.format(Locale.ROOT, "%.1f %.1f %.1f", this.anchorX, this.anchorY, this.anchorZ);
    }

    /** 把锚点钉在世界坐标上。 */
    public String anchorAt(double x, double y, double z) {
        this.anchorScope = PLACEMENTS.scope();
        this.anchorX = x;
        this.anchorY = y;
        this.anchorZ = z;
        this.hasAnchor = true;
        this.follow = false;
        save();
        return "锚点 = " + String.format(Locale.ROOT, "%.2f %.2f %.2f", x, y, z);
    }

    /** 恢复「跟着视线走」。 */
    public String setFollow(boolean on) {
        this.follow = on;
        save();
        return "视线跟随 " + toggle(on);
    }

    /** 不带参数的开关一律翻状态，符合「拨一下」的直觉。 */
    public String toggleFollow() {
        return setFollow(!this.follow);
    }

    public String toggleShowBox() {
        return setShowBox(!this.showBox);
    }

    public String toggleGpu() {
        return setGpu(!this.gpu);
    }

    public String toggleProbe() {
        return setProbe(!this.probe);
    }

    public String toggleSpin() {
        return setSpin(!this.spin);
    }

    /** 把观察变换清零（解析开关不动）。 */
    public String resetTransform() {
        this.transform.reset();
        this.spinAngle = 0.0F;
        save();
        return "显示缩放 / 旋转 / 平移已归零";
    }

    public String setVisible(boolean on) {
        if (on && this.shown == null && !this.queue.isEmpty()) {
            return step(0);
        }
        this.visible = on;
        save();
        return on ? "显示已打开" : "已隐藏（/objpreview show 再叫出来）";
    }

    public String setShowBox(boolean on) {
        this.showBox = on;
        save();
        return "包围盒 " + toggle(on);
    }

    public String setGpu(boolean on) {
        this.gpu = on;
        this.probeLogged = false;
        save();
        return "VBO 提交 " + toggle(on) + (on ? "（需要全亮 + 无 tint，否则自动回落 CPU）" : "（逐帧顶点提交）");
    }

    /** 三路对照探针开关，见 {@link #renderProbe}。 */
    public String setProbe(boolean on) {
        this.probe = on;
        this.probeLogged = false;
        save();
        return on
                ? "探针已打开：左边=网格线框，右边=手写四边形（同一图层），上边=整模 entitySolid"
                : "探针已关闭";
    }

    public String setSpin(boolean on) {
        this.spin = on;
        if (!on) {
            this.spinAngle = 0.0F;
        }
        save();
        return "自转 " + toggle(on);
    }

    public String setSpinSpeed(float degreesPerSecond) {
        this.spinSpeed = degreesPerSecond;
        save();
        return "自转速度 = " + round(degreesPerSecond, 2) + " °/s";
    }

    /** 观察缩放（不影响解析出来的几何）。 */
    public String setViewScale(float scale) {
        float v = Math.clamp(scale, 0.001F, 1000.0F);
        this.transform.scaleRef().set(v, v, v);
        save();
        return "显示缩放 = " + round(v, 3) + "（模型单位 1 = 1 格）";
    }

    public String addRotation(float x, float y, float z) {
        this.transform.rotationRef().add(x, y, z);
        save();
        return "显示旋转 = " + vectorText(this.transform.rotationRef());
    }

    public String setRotation(float x, float y, float z) {
        this.transform.setRotation(x, y, z);
        save();
        return "显示旋转 = " + vectorText(this.transform.rotationRef());
    }

    public String addOffset(float x, float y, float z) {
        this.transform.offsetRef().add(x, y, z);
        save();
        return "显示平移 = " + vectorText(this.transform.offsetRef());
    }

    public String setDistance(double blocks) {
        this.distance = Math.clamp(blocks, 0.5, 64.0);
        save();
        return "预览距离 = " + round(this.distance, 2) + " 格";
    }

    /** {@code center} 几何中心对齐锚点；{@code ground} 底面贴锚点；{@code origin} 不做对中。 */
    public String setAlign(String mode) {
        if (!mode.equals("center") && !mode.equals("ground") && !mode.equals("origin")) {
            return fail("align 只能是 center / ground / origin");
        }
        this.alignMode = mode;
        save();
        return "对中方式 = " + mode;
    }

    // ---- 解析开关（都要重解析才生效） ----

    private boolean isDiskObj() {
        return this.currentFile != null && this.currentFile.toString().toLowerCase(Locale.ROOT).endsWith(".obj");
    }

    private float activeParseScale() {
        return isDiskObj() ? this.objParseScale : this.parseScale;
    }

    public String setParseScale(float scale) {
        if (!Float.isFinite(scale) || scale <= 0) return fail("解析缩放必须是正数");
        if (isDiskObj()) this.objParseScale = scale;
        else this.parseScale = scale;
        save();
        return "解析缩放 = " + round(scale, 5) + (isDiskObj() ? "（OBJ）" : "（Blockbench / JSON）");
    }

    public String setMirrorZ(@Nullable Boolean value) {
        this.mirrorZ = value == null ? !this.mirrorZ : value;
        save();
        return "镜像 Z（转 Minecraft 坐标系 + 翻绕序）" + toggle(this.mirrorZ) + " → 重解析中…";
    }

    public String setFlipV(@Nullable Boolean value) {
        this.flipV = value == null ? !this.flipV : value;
        save();
        return "翻转 UV 的 V 轴 " + toggle(this.flipV) + " → 重解析中…";
    }

    /** 双面（关背面剔除）开关。 */
    public String setDoubleSided(@Nullable Boolean value) {
        this.doubleSided = value == null ? !this.doubleSided : value;
        save();
        return "双面（关背面剔除）" + toggle(this.doubleSided) + " → 重解析中…";
    }

    // ------------------------------------------------------------------
    // 内嵌动画（/objpreview anim）
    // ------------------------------------------------------------------

    /** 开 / 关内嵌动画播放；关掉等于回到绑定姿态（静态几何）。 */
    public String setAnimate(boolean on) {
        this.animate = on;
        if (!on) {
            resetPlayer();
        }
        save();
        return "内嵌动画 " + toggle(on) + (on ? describeAnimation() : "");
    }

    public String toggleAnimate() {
        return setAnimate(!this.animate);
    }

    /** 播放速率倍率（0.25 = 慢放四倍，便于逐帧比对）。 */
    public String setAnimSpeed(float speed) {
        if (speed <= 0.0F) {
            throw new IllegalArgumentException("速率得大于 0，收到 " + speed);
        }
        this.animSpeed = speed;
        if (this.player != null) {
            this.player.setSpeed(speed);
        }
        save();
        return "动画速率 " + round(speed, 3) + "×";
    }

    /** 定格到某一秒；传负数恢复自由播放。 */
    public String setAnimTime(float seconds) {
        this.animTime = seconds < 0.0F ? Float.NaN : seconds;
        if (!Float.isNaN(this.animTime) && this.player != null) {
            this.player.setTime(this.animTime);
        }
        save();
        return Float.isNaN(this.animTime) ? "动画时间：自由播放" : "动画定格在 " + round(this.animTime, 3) + " 秒";
    }

    /** 当前动画时间（秒）；没在播返回 NaN。 */
    public float animTimeNow() {
        return this.player == null ? this.animTime : this.player.time();
    }

    /** 切到指定剪辑；传 {@code null} 回到第一个。 */
    public String setClip(@Nullable String name) {
        ObjGeometry geometry = this.geometry;
        AnimationResource resource = geometry == null ? null : geometry.embeddedAnimation();
        if (name != null && (resource == null || resource.clip(name) == null)) {
            return "!没有剪辑 " + name + "：" + clipListText();
        }
        this.clipName = name;
        this.animTime = Float.NaN;
        resetPlayer();          // 下一帧由 updateAnimation 重建播放器并接上
        save();
        return "动画剪辑 → " + (name == null ? "（第一个）" : name) + describeAnimation();
    }

    /** 列出当前模型的所有剪辑（名字 / 时长 / 循环 / 轨道数）。 */
    public String listClips() {
        ObjGeometry geometry = this.geometry;
        AnimationResource resource = geometry == null ? null : geometry.embeddedAnimation();
        if (resource == null || resource.clips().isEmpty()) {
            return "!当前模型没有内嵌动画（只有 .bbmodel 的 animations[] 会产出剪辑）";
        }
        StringBuilder sb = new StringBuilder();
        sb.append("骨骼 ").append(resource.skeleton().boneCount()).append(" 根，剪辑 ")
                .append(resource.clips().size()).append(" 个：");
        for (AnimationClip clip : resource.clipsOrdered()) {
            sb.append('\n').append("  ").append(clip.name())
                    .append("  ").append(round(clip.durationSeconds(), 2)).append("s")
                    .append(clip.loop() ? " 循环" : " 单次")
                    .append("  轨道 ").append(clip.tracks().size());
        }
        return sb.toString();
    }

    /**
     * 排一组定格时间，逐个截帧。空列表等于取消。
     *
     * @param seconds 要定格的秒数，按给定顺序执行
     */
    public String scheduleSweep(List<Float> seconds) {
        this.sweepTimes.clear();
        for (Float value : seconds) {
            if (value == null) {
                continue;
            }
            float t = value;
            if (Float.isNaN(t) || t < 0.0F) {
                throw new IllegalArgumentException("扫帧秒数得是不小于 0 的数，收到 " + value);
            }
            this.sweepTimes.add(t);
        }
        if (this.sweepTimes.isEmpty()) {
            save();
            return "已取消扫帧";
        }
        if (this.geometry == null || this.geometry.embeddedAnimation() == null
                || this.geometry.embeddedAnimation().clips().isEmpty()) {
            this.sweepTimes.clear();
            return fail("当前模型没有内嵌动画，扫出来的每一帧都是静态绑定：/objpreview clips 先确认");
        }
        if (!this.animate) {
            this.animate = true;
        }
        float start = this.sweepTimes.get(0);
        advanceSweep();
        return "已排扫帧 " + (this.sweepTimes.size() + 1) + " 张（起始 " + round(start, 3)
                + "s，每张隔 " + this.snapDelay + " 帧）";
    }

    /** 取出下一个扫帧时间点并定格过去；队列空返回 false。 */
    private boolean advanceSweep() {
        if (this.sweepTimes.isEmpty()) {
            save();
            return false;
        }
        this.animTime = this.sweepTimes.remove(0);
        // 播放器可能还没建起来（装载当帧），updateAnimation 会自己按 animTime 对齐
        this.snapCountdown = this.snapDelay;
        save();
        return true;
    }

    private float firstSweepTime() {
        return this.sweepTimes.isEmpty() ? this.animTime : this.sweepTimes.get(0);
    }

    private void resetPlayer() {
        this.player = null;
        this.playerResource = null;
        this.activePose = null;
    }

    private String describeAnimation() {
        ObjGeometry geometry = this.geometry;
        AnimationResource resource = geometry == null ? null : geometry.embeddedAnimation();
        if (resource == null || resource.clips().isEmpty()) {
            return "（当前模型无内嵌动画）";
        }
        return "（骨骼 " + resource.skeleton().boneCount() + " 根 / 剪辑 " + resource.clips().size()
                + " 个，/objpreview clips 查看）";
    }

    private String clipListText() {
        ObjGeometry geometry = this.geometry;
        AnimationResource resource = geometry == null ? null : geometry.embeddedAnimation();
        if (resource == null || resource.clips().isEmpty()) {
            return "当前模型没有内嵌动画";
        }
        return "可选 " + resource.clipNames();
    }

    /**
     * 每帧算一次姿态：有内嵌动画且开关开着就推进（或钉在 {@link #animTime}），否则返回
     * {@code null} 让渲染器走静态绑定。
     */
    @Nullable
    private SkeletonPose updateAnimation(ObjGeometry geometry, float delta) {
        AnimationResource resource = geometry.embeddedAnimation();
        if (!this.animate || resource == null || resource.clips().isEmpty()) {
            resetPlayer();
            return null;
        }
        AnimationPlayer player = this.player;
        if (player == null || this.playerResource != resource) {
            player = AnimationPlayer.of(resource);
            player.setSpeed(this.animSpeed);
            String wanted = this.clipName != null && resource.clip(this.clipName) != null
                    ? this.clipName
                    : resource.clipsOrdered().iterator().next().name();
            player.play(wanted, 0.0F);
            this.player = player;
            this.playerResource = resource;
        }
        if (Float.isNaN(this.animTime)) {
            player.update(Math.min(delta, 0.5F));
        } else {
            player.setTime(this.animTime);
        }
        this.activePose = player.pose();
        return this.activePose;
    }

    /** 一页状态，便于确认自己现在把开关拨到哪儿了。 */
    public String info() {
        StringBuilder sb = new StringBuilder();
        sb.append("预览 ").append(toggle(this.visible));
        sb.append(" · 网格 ").append(this.shown == null ? "（无）" : this.shown);
        if (this.currentFile != null) {
            sb.append(" · 磁盘 ").append(this.currentFile.getFileName());
        }
        sb.append('\n');
        ObjGeometry g = this.geometry;
        sb.append(g == null ? "几何：未解析" : "几何：顶点 " + g.vertexCount() + " / 三角 " + g.triangleCount()
                + " / 分组 " + g.groups().size() + " / " + g.bounds());
        sb.append('\n');
        sb.append("显示：缩放 ").append(vectorText(this.transform.scaleRef()))
                .append(" 旋转 ").append(vectorText(this.transform.rotationRef()))
                .append(" 平移 ").append(vectorText(this.transform.offsetRef()));
        sb.append('\n');
        sb.append("锚点：").append(this.follow ? "跟随视线 " + round(this.distance, 2) + " 格"
                : this.hasAnchor ? String.format(Locale.ROOT, "%.1f %.1f %.1f", this.anchorX, this.anchorY, this.anchorZ) : "未设定");
        sb.append(" · 对中 ").append(this.alignMode)
                .append(" · 包围盒 ").append(toggle(this.showBox))
                .append(" · 自转 ").append(this.spin ? round(this.spinSpeed, 1) + "°/s" : "关");
        sb.append('\n');
        sb.append("放置：模式 ").append(this.placeMode);
        sb.append(this.placeGroup.isEmpty() ? "" : " · 归组 " + this.placeGroup);
        sb.append(" · ").append(PLACEMENTS.description());
        if (this.hasAnchor && !anchorUsable()) {
            sb.append(" · 已存锚点属于别的世界，本世界不启用");
        }
        sb.append('\n');
        sb.append("动画：").append(toggle(this.animate));
        if (this.player != null) {
            sb.append(" · 当前 ").append(this.player.currentClipName())
                    .append(" @").append(round(this.player.time(), 2)).append("s")
                    .append(this.player.isFinished() ? "（已定格）" : "");
        }
        sb.append(" · 速率 ").append(round(this.animSpeed, 3)).append("×")
                .append(Float.isNaN(this.animTime) ? " · 时间轴自由" : " · 定格 " + round(this.animTime, 3) + "s")
                .append(this.sweepTimes.isEmpty() ? "" : " · 待扫帧 " + (this.sweepTimes.size() + 1)
                        + " 张，下一个 " + round(firstSweepTime(), 3) + "s")
                .append(" · ").append(clipListText());
        sb.append('\n');
        sb.append("解析：scale ").append(round(activeParseScale(), 5))
                .append(" 镜像Z ").append(toggle(this.mirrorZ))
                .append(" 翻V ").append(toggle(this.flipV))
                .append(" 双面 ").append(toggle(this.doubleSided))
                .append(" · 提交 ").append(this.gpu ? "VBO" : "CPU")
                .append(" · 探针 ").append(toggle(this.probe));
        sb.append('\n');
        sb.append("贴图：内嵌 ").append(manager().bbTextures().embeddedCount()).append(" 张");
        if (g != null) {
            long withTex = 0L;
            for (ObjMaterialGroup grp : g.groups()) {
                if (grp.material().hasColorTexture()) {
                    withTex++;
                }
            }
            sb.append(" · 带贴图的分组 ").append(withTex).append('/').append(g.groups().size());
        }
        sb.append(" · 已截帧 ").append(this.snapSeq)
                .append(" · 自动截帧 ").append(toggle(this.snapOnLoad))
                .append('(').append(this.snapDelay).append(" 帧)");
        sb.append('\n');
        sb.append("候选：").append(this.queue.size()).append(" 个，当前第 ")
                .append(this.queueIndex < 0 ? "-" : (this.queueIndex + 1)).append(" 个");
        if (this.lastDir != null) {
            sb.append("（").append(this.lastDir).append("）");
        }
        if (this.renderFailures > 0) {
            sb.append('\n').append("渲染异常 ").append(this.renderFailures)
                    .append(" 次（首次已进日志），预览已自动隐藏，/objpreview on 重新打开");
        }
        return sb.toString();
    }

    /**
     * 供本机 Web 面板读取的结构化状态。必须在客户端主线程调用；
     * 字段与 {@link #save()} / {@link #info()} 同源，面板不另立口径。
     */
    public JsonObject stateJson() {
        ensureStateRead();
        JsonObject o = new JsonObject();
        o.add("placements", PLACEMENTS.list());
        o.addProperty("placementScope", PLACEMENTS.description());
        o.addProperty("placeMode", this.placeMode);
        o.addProperty("placeGroup", this.placeGroup);
        o.addProperty("anchorUsable", anchorUsable());
        o.addProperty("visible", this.visible);
        o.addProperty("follow", this.follow);
        o.addProperty("showBox", this.showBox);
        o.addProperty("spin", this.spin);
        o.addProperty("gpu", this.gpu);
        o.addProperty("probe", this.probe);
        o.addProperty("spinSpeed", this.spinSpeed);
        o.addProperty("distance", this.distance);
        o.addProperty("align", this.alignMode);
        o.addProperty("anchorX", this.anchorX);
        o.addProperty("anchorY", this.anchorY);
        o.addProperty("anchorZ", this.anchorZ);
        o.addProperty("hasAnchor", this.hasAnchor);
        o.addProperty("parseScale", activeParseScale());
        o.addProperty("mirrorZ", this.mirrorZ);
        o.addProperty("flipV", this.flipV);
        o.addProperty("doubleSided", this.doubleSided);
        o.addProperty("snapOnLoad", this.snapOnLoad);
        o.addProperty("snapDelay", this.snapDelay);
        o.addProperty("snapSeq", this.snapSeq);
        o.addProperty("animate", this.animate);
        o.addProperty("animSpeed", this.animSpeed);
        o.addProperty("animTime", Float.isNaN(this.animTime) ? null : Float.valueOf(this.animTime));
        o.addProperty("clipName", this.clipName);
        o.addProperty("lastDir", this.lastDir);
        o.addProperty("queueIndex", this.queueIndex);
        o.addProperty("currentFile", this.currentFile == null ? null : this.currentFile.toString());
        o.addProperty("shown", this.shown == null ? null : this.shown.toString());
        o.addProperty("renderFailures", this.renderFailures);
        o.add("transform", this.transform.toJson());

        ObjGeometry g = this.geometry;
        JsonObject geom = new JsonObject();
        geom.addProperty("loaded", g != null);
        if (g != null) {
            geom.addProperty("vertices", g.vertexCount());
            geom.addProperty("triangles", g.triangleCount());
            geom.addProperty("groups", g.groups().size());
            geom.addProperty("texturedGroups", g.groups().stream().filter(group -> group.material().hasColorTexture()).count());
            geom.addProperty("bounds", g.bounds().toString());
        }
        o.add("geometry", geom);

        JsonArray queueArr = new JsonArray();
        for (int i = 0; i < this.queue.size(); i++) {
            Path p = this.queue.get(i);
            JsonObject item = new JsonObject();
            item.addProperty("index", i);
            item.addProperty("name", p.getFileName() == null ? p.toString() : p.getFileName().toString());
            item.addProperty("path", p.toString());
            item.addProperty("current", i == this.queueIndex);
            queueArr.add(item);
        }
        o.add("queue", queueArr);

        AnimationResource resource = g == null ? null : g.embeddedAnimation();
        JsonArray clipsArr = new JsonArray();
        if (resource != null) {
            for (AnimationClip clip : resource.clipsOrdered()) {
                JsonObject c = new JsonObject();
                c.addProperty("name", clip.name());
                c.addProperty("duration", clip.durationSeconds());
                c.addProperty("loop", clip.loop());
                c.addProperty("tracks", clip.tracks().size());
                clipsArr.add(c);
            }
        }
        o.add("clips", clipsArr);
        o.addProperty("boneCount", resource == null ? 0 : resource.skeleton().boneCount());
        o.addProperty("currentClip", this.player == null ? null : this.player.currentClipName());
        o.addProperty("animNow", this.player == null ? null : Float.valueOf(this.player.time()));

        JsonArray sweepArr = new JsonArray();
        for (float t : this.sweepTimes) {
            sweepArr.add(t);
        }
        o.add("sweep", sweepArr);

        o.addProperty("screenshotDir", screenshotDir(Minecraft.getInstance()).toString());
        o.addProperty("info", info());
        return o;
    }

    /** 候选列表前若干条，供玩家挑。 */
    public String listQueue(int limit) {
        if (this.queue.isEmpty()) {
            return fail("候选列表是空的：/objpreview list <目录>");
        }
        StringBuilder sb = new StringBuilder("候选 ").append(this.queue.size()).append(" 个（* 为当前）：\n");
        int n = Math.min(limit, this.queue.size());
        for (int i = 0; i < n; i++) {
            Path p = this.queue.get(i);
            sb.append(i == this.queueIndex ? "*" : " ").append(i + 1).append(". ")
                    .append(p.getFileName());
            if (i + 1 < n) {
                sb.append('\n');
            }
        }
        if (n < this.queue.size()) {
            sb.append("\n… 其余 ").append(this.queue.size() - n).append(" 个未列出，可直接 /objpreview show <完整路径>");
        }
        return sb.toString();
    }

    public List<Path> queue() {
        return List.copyOf(this.queue);
    }

    /** 上一次扫描的目录（命令里把相对路径拼到它下面）。 */
    @Nullable
    public String lastDir() {
        return this.lastDir;
    }

    /** 重解析一次并把几何返回，方便命令拼上“几顶点几角”的即时反馈。 */
    @Nullable
    public ObjGeometry reloadAndPeek() {
        this.dirty = true;
        applyLoad();
        return this.geometry;
    }

    // ------------------------------------------------------------------
    // 渲染
    // ------------------------------------------------------------------

    /** 挂在 {@link RenderLevelStageEvent} 上（{@code AFTER_PARTICLES}，能看到地形遮挡关系）。 */
    public void onRenderLevel(RenderLevelStageEvent event) {
        try {
            renderStage(event);
            // 放置副本与面板开关无关：进世界就要看到它们，所以放在 renderStage 的
            // visible 早退之外；sync 也顺带完成「世界 / 维度变了就重载记录」的换世接管。
            if (event.getStage() == RenderLevelStageEvent.Stage.AFTER_PARTICLES) {
                PLACEMENTS.render(Minecraft.getInstance(), event);
            }
        } catch (RuntimeException e) {
            // 预览只是个调试工具，绝不该把游戏带崩：首次打完整栈并自动隐藏，
            // 避免逐帧刷异常；用 /objpreview on 可以重新叫出来。
            this.renderFailures++;
            if (this.renderFailures == 1) {
                this.visible = false;
                save();
                ObjLog.warn("预览渲染抛异常，已自动隐藏（/objpreview on 重新打开）：{}", e.toString(), e);
            }
        }
    }

    private void renderStage(RenderLevelStageEvent event) {
        ensureStateRead();
        if (!this.visible || event.getStage() != RenderLevelStageEvent.Stage.AFTER_PARTICLES) {
            drainDeferred();
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null || mc.player == null) {
            return;
        }
        if (this.dirty) {
            applyLoad();
        }
        // 必须先消化队列再画。applyLoad 刚排进去的「注入网格 + 装内嵌贴图」要是留到下一帧才跑，
        // 本帧的图层就会去 getTexture 一个还没注册的贴图 id，原版 TextureManager 会顺手替它
        // 注册一个按路径开文件的 SimpleTexture 并抛 FileNotFoundException——第一帧永远是坏的。
        drainDeferred();
        ObjGeometry geometry = this.geometry;
        if (geometry == null || geometry.groups().isEmpty()) {
            return;
        }

        long now = System.nanoTime();
        float delta = this.lastFrameNano == 0L ? 0.0F : (now - this.lastFrameNano) / 1.0E9F;
        this.lastFrameNano = now;
        if (this.spin) {
            this.spinAngle = (this.spinAngle + this.spinSpeed * delta) % 360.0F;
        }

        Vec3 cam = event.getCamera().getPosition();
        Vec3 anchor = currentAnchor(mc.player);
        // 只在跟随模式下临时居中到面板右侧的可见区域。使用当前投影，兼容不同视场角和 GUI 缩放。
        if (this.follow && mc.screen instanceof PreviewScreen screen && event.getProjectionMatrix().m00() > 0) {
            Vector3f forward = event.getCamera().getLookVector();
            Vector3f left = event.getCamera().getLeftVector();
            double shift = this.distance * screen.panelWidth() / (screen.width * event.getProjectionMatrix().m00());
            anchor = cam.add(forward.x * this.distance - left.x * shift,
                    forward.y * this.distance - left.y * shift, forward.z * this.distance - left.z * shift);
        }
        PoseStack poseStack = event.getPoseStack();
        MultiBufferSource.BufferSource buffers = mc.renderBuffers().bufferSource();

        // 主模型：下面这层乘上了模型的缩放 / 旋转 / 对齐；探针不能塞进来，
        // 否则会变成「缩在锚点里的一团」，取景全靠运气，所以留到本层结束后另起。
        poseStack.pushPose();
        poseStack.translate(anchor.x - cam.x, anchor.y - cam.y, anchor.z - cam.z);
        if (this.spinAngle != 0.0F) {
            this.spinQuaternion.rotationAxis(this.spinAngle * ObjMath.DEG_TO_RAD, 0.0F, 1.0F, 0.0F);
            poseStack.mulPose(this.spinQuaternion);
        }
        this.transform.apply(poseStack);
        applyAlign(geometry.bounds(), poseStack);

        ObjRenderOptions options = ObjRenderOptions.builder()
                .gpuBuffers(this.gpu)
                .useMaterialColor(true)
                .build();
        // 内嵌动画：拿得到姿态就传姿态（分组按骨骼名取相对矩阵），否则传 null 走静态绑定
        SkeletonPose pose = updateAnimation(geometry, delta);
        ObjMeshLib.renderer().render(geometry, pose, poseStack, buffers,
                ObjMeshRenderer.FULL_BRIGHT_LIGHT, OverlayTexture.NO_OVERLAY, options);

        if (this.showBox) {
            ObjBounds b = geometry.bounds();
            VertexConsumer lines = buffers.getBuffer(RenderType.lines());
            LevelRenderer.renderLineBox(poseStack, lines,
                    new AABB(b.minX(), b.minY(), b.minZ(), b.maxX(), b.maxY(), b.maxZ()),
                    1.0F, 0.65F, 0.15F, 1.0F);
        }
        poseStack.popPose();
        // 探针放在模型之后画：renderProbe 开头会清一次深度，于是八格必定盖在锚点模型之上，
        // 不会被主模型（写深度、LEQUAL）顺手过绘——上一版探针先画、模型后画，中心几格正好
        // 被模型吃掉，才会出现「线框 / 边角格出、整模格空」的假象。
        if (this.probe) {
            renderProbe(geometry, poseStack, buffers, event.getCamera());
        }
        buffers.endBatch();
        tickSnap();
    }

    /**
     * 排一次截帧，产物落 {@code run/screenshots/objpreview-NNN.png}。
     *
     * @param ticks 多少帧后截；传 0 用当前的 {@link #snapDelay}
     */
    public String requestSnap(int ticks) {
        if (!this.visible) {
            return fail("预览当前是隐藏的，截帧只会拿到空画面：先 /objpreview on");
        }
        this.snapCountdown = ticks > 0 ? ticks : this.snapDelay;
        return "已排队截帧：" + this.snapCountdown + " 帧后写入 run/screenshots";
    }

    /** 每次成功装载后自动截一帧（离线复验用，省掉手动发命令）。 */
    public String setSnapOnLoad(boolean on) {
        this.snapOnLoad = on;
        save();
        return "装载后自动截帧：" + toggle(on) + (on ? "，延迟 " + this.snapDelay + " 帧" : "");
    }

    /** 截帧前的等待帧数（贴图上传、装箱都要跨帧才完成）。 */
    public String setSnapDelay(int ticks) {
        this.snapDelay = Math.clamp(ticks, 1, 1200);
        save();
        return "截帧延迟 " + this.snapDelay + " 帧";
    }

    private void tickSnap() {
        if (this.snapCountdown <= 0) {
            return;
        }
        if (--this.snapCountdown > 0) {
            return;
        }
        this.snapCountdown = -1;
        // 直接在本帧的关卡渲染阶段末尾抠主渲染目标，而不是 recordRenderCall 推到帧末。
        // recordRenderCall 会在 GUI（含暂停菜单的整屏压暗）画完之后再截，窗口一旦失焦、
        // 暂停界面弹出，探针色块就被整体调暗、精确配色匹配全部落空，误判成「什么都没画」。
        // 此刻主目标里只有地形 + 本预览批次，GUI 尚未叠加，截出来干净且与焦点无关。
        try {
            this.captureSnap();
        } catch (RuntimeException | Error e) {
            ObjLog.warn("预览截帧排队失败：{}", e.toString());
        }
        // 扫帧：这张落盘后立刻定格下一个时间点，一趟启动就能出整条曲线
        advanceSweep();
    }

    /** 渲染线程、帧末：把主渲染目标抠成 PNG；写盘丢给 io 线程，别卡帧。 */
    private void captureSnap() {
        Minecraft mc = Minecraft.getInstance();
        NativeImage image;
        try {
            image = Screenshot.takeScreenshot(mc.getMainRenderTarget());
        } catch (RuntimeException | Error e) {
            ObjLog.warn("预览截帧失败：{}", e.toString());
            return;
        }
        Path file = screenshotDir(mc).resolve(String.format(Locale.ROOT, "objpreview-%03d.png", ++this.snapSeq));
        try {
            Files.createDirectories(file.getParent());
        } catch (IOException e) {
            ObjLog.warn("预览截帧建目录失败 {}：{}", file, e.toString());
            image.close();
            return;
        }
        boolean wantReport = this.probe;
        // 截帧时把动画名与时间一起记进日志，逐帧比对时才能把 PNG 对回某一秒
        String animLabel = this.player == null
                ? (this.animate ? "无内嵌动画" : "动画关")
                : this.player.currentClipName() + "@" + round(this.player.time(), 3) + "s";
        Util.ioPool().execute(() -> {
            try {
                image.writeToFile(file);
                ObjLog.info("预览已截帧：{}（{}x{}）动画 {}", file, image.getWidth(), image.getHeight(), animLabel);
                if (wantReport) {
                    ObjLog.info("预览探针像素：{}", probePixelReport(image));
                }
            } catch (IOException | RuntimeException e) {
                ObjLog.warn("预览截帧写盘失败 {}：{}", file, e.toString());
            } finally {
                image.close();
            }
        });
    }

    /**
     * 按探针色计数截帧像素：哪格画出来了、落在屏幕哪儿，直接进日志。
     * 省掉「盯着缩略图猜色块」这一步，而且窗口被最小化时也能照常出结论。
     */
    private static String probePixelReport(NativeImage image) {
        int w = image.getWidth();
        int h = image.getHeight();
        int n = PROBE_ARGB.length;
        int[] count = new int[n];
        int[] minX = new int[n];
        int[] maxX = new int[n];
        int[] minY = new int[n];
        int[] maxY = new int[n];
        Arrays.fill(minX, Integer.MAX_VALUE);
        Arrays.fill(minY, Integer.MAX_VALUE);
        for (int y = 0; y < h; y += 2) {
            for (int x = 0; x < w; x += 2) {
                int p = image.getPixelRGBA(x, y);
                if ((p >>> 24) != 0xFF) {
                    continue;
                }
                // NativeImage 是 little-endian 直读 RGBA 字节，拿到的 int 是 ABGR：
                // 最低位是 R，不是 A。按 ARGB 解会把 R / B 整体对调，探针色全部匹配不上。
                int r = p & 0xFF;
                int g = (p >> 8) & 0xFF;
                int b = (p >> 16) & 0xFF;
                for (int i = 0; i < n; i++) {
                    int t = PROBE_ARGB[i];
                    if (Math.abs(r - ((t >> 16) & 0xFF)) <= 28
                            && Math.abs(g - ((t >> 8) & 0xFF)) <= 28
                            && Math.abs(b - (t & 0xFF)) <= 28) {
                        count[i]++;
                        minX[i] = Math.min(minX[i], x);
                        maxX[i] = Math.max(maxX[i], x);
                        minY[i] = Math.min(minY[i], y);
                        maxY[i] = Math.max(maxY[i], y);
                        break;
                    }
                }
            }
        }
        StringBuilder sb = new StringBuilder(w + "x" + h + " → ");
        for (int i = 0; i < n; i++) {
            if (i > 0) {
                sb.append(' ');
            }
            sb.append(PROBE_LABELS[i]).append(count[i] == 0 ? "=无" : "=" + (count[i] * 4) + "px@"
                    + minX[i] + ',' + minY[i] + '-' + maxX[i] + ',' + maxY[i]);
        }
        return sb.toString();
    }

    /** 截帧输出目录：游戏目录下的 screenshots，拿不到游戏实例时退回 runs/。 */
    static Path screenshotDir(Minecraft mc) {
        File gameDir = mc == null ? null : mc.gameDirectory;
        return (gameDir == null ? Path.of("runs") : gameDir.toPath()).resolve("screenshots");
    }

    public boolean isSnapOnLoad() {
        return this.snapOnLoad;
    }

    /**
     * 探针专用的「不吃深度」实体图层。
     *
     * <p>探针要回答的是「这一格到底有没有画出来」，而原版 {@code ENTITY_*} 图层默认
     * {@code LEQUAL_DEPTH_TEST}：玩家站在树丛里时地形会把整格埋掉。上一版截图里蓝格被
     * 树干啃掉一角、第二行四格全空，就是这个原因，判读完全失效。
     *
     * <p>这里只把深度比较换成 {@link RenderStateShard#NO_DEPTH_TEST}，着色器 / 贴图 /
     * 透明 / 剔除 / 光照 / overlay 全部照抄原版对应图层，于是「图层本身行不行」这个
     * 被测变量保持不变。
     *
     * <p>必须缓存：{@code RenderType} 按引用合并批次，每帧新建会把顶点拆成无数小批。
     *
     * @param cutout true 走 {@code entity_cutout_no_cull} 的着色器（带 alpha 丢弃），
     *               false 走 {@code entity_solid}
     * @param noCull 是否关背面剔除，与 {@link RenderType#entityCutoutNoCull} 对齐
     */
    private RenderType probeEntity(String label, ResourceLocation texture, boolean cutout, boolean noCull) {
        String key = label + '|' + texture + '|' + cutout + '|' + noCull;
        return this.probeLayers.computeIfAbsent(key, k -> RenderType.create(
                "objpreview_" + k,
                DefaultVertexFormat.NEW_ENTITY,
                VertexFormat.Mode.QUADS,
                1536,
                true,
                false,
                RenderType.CompositeState.builder()
                        .setShaderState(cutout
                                ? RenderStateShard.RENDERTYPE_ENTITY_CUTOUT_NO_CULL_SHADER
                                : RenderStateShard.RENDERTYPE_ENTITY_SOLID_SHADER)
                        .setTextureState(new RenderStateShard.TextureStateShard(texture, false, false))
                        .setTransparencyState(RenderStateShard.NO_TRANSPARENCY)
                        .setDepthTestState(RenderStateShard.NO_DEPTH_TEST)
                        .setCullState(noCull ? RenderStateShard.NO_CULL : RenderStateShard.CULL)
                        .setLightmapState(RenderStateShard.LIGHTMAP)
                        .setOverlayState(RenderStateShard.OVERLAY)
                        // 不写深度：免深度测试只解决「地形埋格」，八格之间、以及与锚点模型之间
                        // 还会因为互相写深度而遮挡；探针要的是「谁画出来了」，不是遮挡关系
                        .setWriteMaskState(RenderStateShard.COLOR_WRITE)
                        .createCompositeState(true)));
    }

    /**
     * {@link RenderType#lines()} 的孪生体，给线框格用。两处有意偏离原版：不吃深度测试、
     * 不写深度（理由同 {@link #probeEntity}），以及去掉
     * {@link RenderStateShard#ITEM_ENTITY_TARGET} 输出——原版把 lines 画到实体描边缓冲里
     * 再在帧末合成，截帧时那一层归谁刷、深度从哪来都不可控，直接落主渲染目标更好判读。
     */
    private RenderType probeLines() {
        return this.probeLayers.computeIfAbsent("lines", k -> RenderType.create(
                "objpreview_lines",
                DefaultVertexFormat.POSITION_COLOR_NORMAL,
                VertexFormat.Mode.LINES,
                1536,
                RenderType.CompositeState.builder()
                        .setShaderState(RenderStateShard.RENDERTYPE_LINES_SHADER)
                        .setLineState(new RenderStateShard.LineStateShard(OptionalDouble.empty()))
                        .setLayeringState(RenderStateShard.VIEW_OFFSET_Z_LAYERING)
                        .setTransparencyState(RenderStateShard.TRANSLUCENT_TRANSPARENCY)
                        .setDepthTestState(RenderStateShard.NO_DEPTH_TEST)
                        .setWriteMaskState(RenderStateShard.COLOR_WRITE)
                        .setCullState(RenderStateShard.NO_CULL)
                        .createCompositeState(false)));
    }

    /**
     * 八格对照探针，用来把「包围盒画得出来但网格画不出来」这件事切干净。全部格子摊成
     * 相机正前方 {@value #PROBE_DIST} 格处的 4×2 网格（列沿右手向量、行沿上手向量），
     * 所以不管玩家站哪、朝哪，八格必定同屏，取景不再靠运气。八格统一走
     * {@link #probeEntity} / {@link #probeLines} 的免深度孪生图层，否则站在树丛里时
     * 地形会把整格埋掉，看上去就像「网格画不出来」：
     * <table border="1"><caption>真值表（左上起，行优先）</caption>
     * <tr><td>① 绿线框</td><td>整模三角形，走 {@link RenderType#lines()}</td><td>包围盒已证明这条可用；不出＝索引／顶点数据坏了</td></tr>
     * <tr><td>② 红方块</td><td>手写 billboard 四边形，主图层（本库白图 cutout）</td><td>不出＝该图层 + 本库白图在本环境画不出</td></tr>
     * <tr><td>③ 蓝方块</td><td>同尺寸四边形，{@code entitySolid} + 本库白图</td><td>出而②不出＝cutout 的 alpha 丢弃</td></tr>
     * <tr><td>④ 橙方块</td><td>同尺寸四边形，{@code entitySolid} + <b>原版</b>白图</td><td>出而③不出＝{@code objmeshlib:textures/white.png} 本身</td></tr>
     * <tr><td>⑤ 黄方块</td><td>同尺寸四边形，<b>纯原版</b> {@code entityCutoutNoCull} + 原版白图</td><td>不出＝这个渲染阶段压根画不出实体图层</td></tr>
     * <tr><td>⑥ 青整模</td><td>整模，{@code entitySolid} + 本库白图</td><td>与③同图层：⑥不出而③出＝顶点数据；反之＝本库提交写法</td></tr>
     * <tr><td>⑦ 洋红整模</td><td>整模，主图层，但走自持 {@link BufferBuilder} 直接 draw</td><td>出而②不出＝共享缓冲批次没刷</td></tr>
     * <tr><td>⑧ 紫整模</td><td>整模，cutout 孪生图层 + 本库白图</td><td>与②同着色器但换贴图：⑧不出而②出＝内嵌贴图本身</td></tr>
     * </table>
     * <p>整模格子先按 {@link #probeScale} 缩到 0.75 格并按包围盒中心对齐，才不会跟邻格糊在一起。
     */
    private void renderProbe(
            ObjGeometry geometry,
            PoseStack poseStack,
            MultiBufferSource.BufferSource buffers,
            Camera camera
    ) {
        ObjBounds b = geometry.bounds();
        // 光换图层的深度函数还不够：BufferSource 每次 getBuffer 都会先把上一批刷掉，
        // 而刷批时的深度比较受当时生效的 RenderType 控制，实测仍会被近处的树干吃掉一角。
        // 这里直接清一次主目标的深度缓冲：此后本帧所有预览批次（探针 + 锚点模型）都不再
        // 被地形遮挡，「画没画出来」与「被没被挡住」彻底分开。探针关掉时不碰深度，行为不变。
        RenderSystem.clear(GL11.GL_DEPTH_BUFFER_BIT, true);
        // 用相机自己的三个轴，而不是从玩家朝向推一个「水平右手」：
        // 俯视 / 仰视时后者的 up 会倒向水平方向，八格在屏幕上退化成一排，根本判不了。
        Vector3f look = camera.getLookVector();
        Vector3f upv = camera.getUpVector();
        Vector3f leftv = camera.getLeftVector();
        Vec3 fwd = new Vec3(look.x(), look.y(), look.z());
        if (fwd.lengthSqr() < 1.0E-6D) {
            fwd = new Vec3(0.0, 0.0, -1.0);
        }
        fwd = fwd.normalize();
        Vec3 up = new Vec3(upv.x(), upv.y(), upv.z());
        if (up.lengthSqr() < 1.0E-6D) {
            up = new Vec3(0.0, 1.0, 0.0);
        }
        up = up.normalize();
        Vec3 right = new Vec3(-leftv.x(), -leftv.y(), -leftv.z());
        if (right.lengthSqr() < 1.0E-6D) {
            right = fwd.cross(up);
        }
        right = right.normalize();
        Vec3 facing = new Vec3(-fwd.x, -fwd.y, -fwd.z);
        ObjMaterial mainMat = geometry.groups().get(0).material();
        ResourceLocation mainTex = mainMat.colorTexture() == null ? ObjRenderTypes.WHITE_TEXTURE : mainMat.colorTexture();
        // 只用于日志：被测目标到底选的是哪个原版图层
        RenderType mainType = ObjRenderTypes.forMaterial(mainMat);
        // 真正拿去画的，是它的免深度孪生体
        RenderType pMain = probeEntity("main", mainTex, true, true);
        RenderType pSolidOur = probeEntity("oursolid", ObjRenderTypes.WHITE_TEXTURE, false, true);
        RenderType pSolidVan = probeEntity("vansolid", VANILLA_WHITE, false, true);
        RenderType pCutVan = probeEntity("vancutout", VANILLA_WHITE, true, true);
        RenderType pCutOur = probeEntity("ourcutout", ObjRenderTypes.WHITE_TEXTURE, true, true);
        RenderType pLines = probeLines();
        float scale = probeScale(b);
        double centerX = (b.minX() + b.maxX()) * 0.5D;
        double centerY = (b.minY() + b.maxY()) * 0.5D;
        double centerZ = (b.minZ() + b.maxZ()) * 0.5D;

        int edges;
        pushCell(poseStack, fwd, right, up, 0, 0);
        poseStack.scale(scale, scale, scale);
        poseStack.translate(-centerX, -centerY, -centerZ);
        edges = drawWireframe(geometry, buffers, poseStack.last(), pLines);
        poseStack.popPose();
        pushCell(poseStack, fwd, right, up, 1, 0);
        drawProbeQuad(buffers, poseStack.last(), pMain, right, up, facing, 0xFF_FF_40_40);
        poseStack.popPose();
        pushCell(poseStack, fwd, right, up, 2, 0);
        drawProbeQuad(buffers, poseStack.last(), pSolidOur, right, up, facing, 0xFF_50_90_FF);
        poseStack.popPose();
        pushCell(poseStack, fwd, right, up, 3, 0);
        drawProbeQuad(buffers, poseStack.last(), pSolidVan, right, up, facing, 0xFF_FF_A0_30);
        poseStack.popPose();
        pushCell(poseStack, fwd, right, up, 0, 1);
        drawProbeQuad(buffers, poseStack.last(), pCutVan, right, up, facing, 0xFF_FF_E6_40);
        poseStack.popPose();
        pushCell(poseStack, fwd, right, up, 1, 1);
        poseStack.scale(scale, scale, scale);
        poseStack.translate(-centerX, -centerY, -centerZ);
        drawSolidPass(geometry, poseStack, buffers, pSolidOur, TINT_SOLID);
        poseStack.popPose();
        pushCell(poseStack, fwd, right, up, 2, 1);
        poseStack.scale(scale, scale, scale);
        poseStack.translate(-centerX, -centerY, -centerZ);
        drawDirect(geometry, poseStack, pMain, TINT_DIRECT);
        poseStack.popPose();
        pushCell(poseStack, fwd, right, up, 3, 1);
        poseStack.scale(scale, scale, scale);
        poseStack.translate(-centerX, -centerY, -centerZ);
        drawSolidPass(geometry, poseStack, buffers, pCutOur, TINT_PROBE);
        poseStack.popPose();

        if (!this.probeLogged) {
            this.probeLogged = true;
            AbstractTexture white = Minecraft.getInstance().getTextureManager().getTexture(ObjRenderTypes.WHITE_TEXTURE);
            ObjLog.info("预览探针：线框边 {}，整模缩放 {}，主图层 {}，主贴图 {}，白图 {} glId {}，顶点 {}，分组 {}",
                    edges, scale, layerLabel(mainType), mainTex, white.getClass().getSimpleName(), white.getId(),
                    geometry.vertexCount(), geometry.groups().size());
            ObjLog.info("预览探针图层：pSolidOur {}，pSolidVan {}，pCutVan {}，pCutOur {}",
                    layerLabel(pSolidOur), layerLabel(pSolidVan), layerLabel(pCutVan), layerLabel(pCutOur));
            ObjLog.info("预览探针索引：{}", indexReport(geometry));
            ObjLog.info("预览探针顶点：{}", vertexReport(geometry));
            ObjLog.info("预览探针提交：自持缓冲 {}", this.lastDirectEmpty ? "空（没收到任何顶点）" : "非空");
        }
    }

    /** {@code RenderType} 没有公开的 name 取法，从 toString 里抠出图层标签。 */
    private static String layerLabel(RenderType type) {
        String s = type.toString();
        int a = s.indexOf('[');
        int b = s.indexOf(':', a + 1);
        return a >= 0 && b > a ? s.substring(a + 1, b) : s;
    }

    /** 探针网格的列数／行数／离相机的距离／格间距／方块半边长。 */
    private static final int PROBE_COLS = 4;
    private static final int PROBE_ROWS = 2;
    private static final float PROBE_DIST = 2.8F;
    private static final float PROBE_GAP = 0.95F;
    private static final float PROBE_HALF = 0.34F;

    /** 新开一层并把原点挪到第 (col,row) 格（col 从 0 起，row 从 0 起，行 0 在上）。 */
    private static void pushCell(PoseStack poseStack, Vec3 fwd, Vec3 right, Vec3 up, int col, int row) {
        double a = (col - (PROBE_COLS - 1) * 0.5D) * PROBE_GAP;
        double c = ((PROBE_ROWS - 1) * 0.5D - row) * PROBE_GAP;
        poseStack.pushPose();
        poseStack.translate(
                fwd.x * PROBE_DIST + right.x * a + up.x * c,
                fwd.y * PROBE_DIST + right.y * a + up.y * c,
                fwd.z * PROBE_DIST + right.z * a + up.z * c
        );
    }

    /**
     * 顶点属性体检：把交错数组按 x,y,z,nx,ny,nz,u,v 扫一遍。
     *
     * <p>线框格只吃位置，手写方块格只吃干净的 UV / 法线，所以「线框画得出、整模画不出」
     * 这种组合只可能出在 QUADS 提交多读的那几个属性上——这里一次数清楚。
     */
    private static String vertexReport(ObjGeometry geometry) {
        float[] v = geometry.vertices();
        int nan = 0;
        int inf = 0;
        float uMin = Float.MAX_VALUE;
        float uMax = -Float.MAX_VALUE;
        float wMin = Float.MAX_VALUE;
        float wMax = -Float.MAX_VALUE;
        float lenMin = Float.MAX_VALUE;
        float lenMax = -Float.MAX_VALUE;
        int zeroNormal = 0;
        for (int i = 0; i + ObjGeometry.STRIDE_FLOATS - 1 < v.length; i += ObjGeometry.STRIDE_FLOATS) {
            for (int k = 0; k < ObjGeometry.STRIDE_FLOATS; k++) {
                float f = v[i + k];
                if (Float.isNaN(f)) {
                    nan++;
                } else if (Float.isInfinite(f)) {
                    inf++;
                }
            }
            float u = v[i + 6];
            float uv1 = v[i + 7];
            uMin = Math.min(uMin, u);
            uMax = Math.max(uMax, u);
            wMin = Math.min(wMin, uv1);
            wMax = Math.max(wMax, uv1);
            float len = v[i + 3] * v[i + 3] + v[i + 4] * v[i + 4] + v[i + 5] * v[i + 5];
            lenMin = Math.min(lenMin, len);
            lenMax = Math.max(lenMax, len);
            if (len < 1.0E-8F) {
                zeroNormal++;
            }
        }
        return "float " + v.length + "，NaN " + nan + "，Inf " + inf
                + "，u[" + round(uMin, 4) + ',' + round(uMax, 4) + ']'
                + "，v[" + round(wMin, 4) + ',' + round(wMax, 4) + ']'
                + "，|n|²[" + round(lenMin, 4) + ',' + round(lenMax, 4) + "] 零法线 " + zeroNormal;
    }

    /** 索引健康度：全是同一个下标会让每个四边形退化成看不见的点，而包围盒照样算得对。 */
    private static String indexReport(ObjGeometry geometry) {
        int min = Integer.MAX_VALUE;
        int max = -1;
        int total = 0;
        int differing = 0;
        int first = -1;
        int used = 0;
        for (ObjMaterialGroup g : geometry.groups()) {
            int[] idx = g.triangleIndices();
            if (idx.length == 0) {
                continue;
            }
            used++;
            for (int v : idx) {
                if (first < 0) {
                    first = v;
                } else if (v != first) {
                    differing++;
                }
                min = Math.min(min, v);
                max = Math.max(max, v);
                total++;
            }
        }
        return "非空组 " + used + "，索引 " + total + "，最小 " + min + "，最大 " + max
                + "，与首值不同 " + differing + "，顶点数 " + geometry.vertexCount();
    }

    /** 原版自带的 1×1 不透明白图，只给探针做贴图 A/B 用。 */
    private static final ResourceLocation VANILLA_WHITE = ResourceLocation.withDefaultNamespace("textures/misc/white.png");

    /** 把网格缩到约 0.75 格，塞得进 {@link #PROBE_GAP} 的格子里又不跟邻格糊。 */
    private static float probeScale(ObjBounds b) {
        float size = Math.max(b.maxX() - b.minX(), Math.max(b.maxY() - b.minY(), b.maxZ() - b.minZ()));
        return size < 1.0E-4F ? 1.0F : 0.75F / size;
    }

    /** 把每个三角形的三条边写进给定线图层，返回边数（调用方已摆好位姿）。 */
    private static int drawWireframe(ObjGeometry geometry, MultiBufferSource.BufferSource buffers,
            PoseStack.Pose pose, RenderType type) {
        VertexConsumer out = buffers.getBuffer(type);
        float[] src = geometry.vertices();
        int edges = 0;
        for (ObjMaterialGroup group : geometry.groups()) {
            int[] idx = group.triangleIndices();
            for (int t = 0; t + 2 < idx.length; t += 3) {
                putWirePoint(out, pose, src, idx[t]);
                putWirePoint(out, pose, src, idx[t + 1]);
                putWirePoint(out, pose, src, idx[t + 1]);
                putWirePoint(out, pose, src, idx[t + 2]);
                putWirePoint(out, pose, src, idx[t + 2]);
                putWirePoint(out, pose, src, idx[t]);
                edges += 3;
            }
        }
        return edges;
    }

    private static void putWirePoint(VertexConsumer out, PoseStack.Pose pose, float[] src, int index) {
        int o = index * ObjGeometry.STRIDE_FLOATS;
        out.addVertex(pose, src[o], src[o + 1], src[o + 2])
                .setColor(0, 255, 160, 255)
                .setNormal(pose, src[o + 3], src[o + 4], src[o + 5]);
    }

    /** 手写一张正对相机的 {@value #PROBE_HALF}×2 格四边形（图层与颜色由调用方给，便于分格判读）。 */
    private static void drawProbeQuad(
            MultiBufferSource.BufferSource buffers,
            PoseStack.Pose pose,
            RenderType type,
            Vec3 right,
            Vec3 up,
            Vec3 normal,
            int argb
    ) {
        VertexConsumer out = buffers.getBuffer(type);
        float h = PROBE_HALF;
        putProbeCorner(out, pose, right, up, normal, -h, -h, 0.0F, 0.0F, argb);
        putProbeCorner(out, pose, right, up, normal, h, -h, 1.0F, 0.0F, argb);
        putProbeCorner(out, pose, right, up, normal, h, h, 1.0F, 1.0F, argb);
        putProbeCorner(out, pose, right, up, normal, -h, h, 0.0F, 1.0F, argb);
    }

    private static void putProbeCorner(
            VertexConsumer out,
            PoseStack.Pose pose,
            Vec3 right,
            Vec3 up,
            Vec3 normal,
            float ar,
            float au,
            float u,
            float v,
            int argb
    ) {
        out.addVertex(
                        pose,
                        (float) right.x * ar + (float) up.x * au,
                        (float) right.y * ar + (float) up.y * au,
                        (float) right.z * ar + (float) up.z * au
                )
                .setColor(argb)
                .setUv(u, v)
                .setOverlay(OverlayTexture.NO_OVERLAY)
                .setLight(ObjMeshRenderer.FULL_BRIGHT_LIGHT)
                .setNormal(pose, (float) normal.x, (float) normal.y, (float) normal.z);
    }

    /** 整模强制走给定图层（贴图必须是纯白，tint 才能原样落屏，便于截帧按色计数）。 */
    private void drawSolidPass(
            ObjGeometry geometry, PoseStack poseStack, MultiBufferSource.BufferSource buffers, RenderType type, int tint
    ) {
        ObjMeshLib.renderer().renderSingleLayer(geometry, this.activePose, poseStack, buffers,
                ObjMeshRenderer.FULL_BRIGHT_LIGHT, OverlayTexture.NO_OVERLAY, type,
                ObjRenderOptions.builder().gpuBuffers(false).useMaterialColor(true).tint(tint).build());
    }

    /**
     * 整模走主图层，但**完全不碰 {@link MultiBufferSource}**：自己开一个
     * {@link BufferBuilder} 装顶点，再直接 {@code renderType.draw(meshData)} 上传。
     * 包围盒用的 {@link RenderType#lines()} 是 {@code BufferSource} 里的固定缓冲，而本库图层
     * 走的是共享缓冲；这一格把「批次归谁刷」剩下的变量消掉，剩下的只有顶点与 GL 状态。
     */
    private void drawDirect(ObjGeometry geometry, PoseStack poseStack, RenderType type, int tint) {
        ByteBufferBuilder storage = new ByteBufferBuilder(type.bufferSize());
        try {
            BufferBuilder bb = new BufferBuilder(storage, VertexFormat.Mode.QUADS, DefaultVertexFormat.NEW_ENTITY);
            ObjMeshLib.renderer().renderSingleLayer(geometry, this.activePose, poseStack, ignored -> bb,
                    ObjMeshRenderer.FULL_BRIGHT_LIGHT, OverlayTexture.NO_OVERLAY, type,
                    ObjRenderOptions.builder().gpuBuffers(false).useMaterialColor(true).tint(tint).build());
            MeshData mesh = bb.build();
            // build() 返回 null 等价于「一个顶点都没写进去」，这是提交环节唯一的硬指标
            this.lastDirectEmpty = mesh == null;
            if (mesh != null) {
                type.draw(mesh);
                mesh.close();
            }
        } finally {
            storage.close();
        }
    }

    private boolean lastDirectEmpty = true;

    /** 上格整模用青：与方块格的红 / 蓝 / 橙 / 黄全都不撞色，截帧后才能按色计数。 */
    private static final int TINT_SOLID = 0xFF_40_FF_FF;
    /** 后格整模用洋红，与上格区分。 */
    private static final int TINT_DIRECT = 0xFF_FF_30_C8;
    /** ⑧：与主图层同着色器但换成本库白图，用来把「内嵌贴图」这个变量单独摘出来。 */
    private static final int TINT_PROBE = 0xFF_A0_60_FF;

    /** 截帧后用来计数的探针色（与 {@link #renderProbe} 里的 tint 逐个对应）。 */
    private static final String[] PROBE_LABELS = {
            "①绿线框", "②红方块", "③蓝方块", "④橙方块", "⑤黄方块", "⑥青整模", "⑦洋红整模", "⑧紫整模",
    };
    private static final int[] PROBE_ARGB = {
            0xFF_00_FF_A0, 0xFF_FF_40_40, 0xFF_50_90_FF, 0xFF_FF_A0_30, 0xFF_FF_E6_40, TINT_SOLID, TINT_DIRECT,
            TINT_PROBE,
    };

    private Vec3 currentAnchor(Entity player) {
        if (this.follow || !anchorUsable()) {
            Vec3 look = player.getLookAngle();
            return new Vec3(
                    player.getX() + look.x * this.distance,
                    player.getY() + 0.6 + look.y * this.distance,
                    player.getZ() + look.z * this.distance
            );
        }
        return new Vec3(this.anchorX, this.anchorY, this.anchorZ);
    }

    /** 让模型按设定贴在锚点上（在缩放之后、顶点之前套用）。 */
    private void applyAlign(ObjBounds bounds, PoseStack poseStack) {
        Vector3f center = bounds.center();
        switch (this.alignMode) {
            case "ground" -> this.alignOffset.set(-center.x, -bounds.minY(), -center.z);
            case "origin" -> this.alignOffset.set(0.0F, 0.0F, 0.0F);
            default -> this.alignOffset.set(-center.x, -center.y, -center.z);
        }
        if (this.alignOffset.lengthSquared() > ObjMath.EPSILON) {
            poseStack.translate(this.alignOffset.x, this.alignOffset.y, this.alignOffset.z);
        }
    }

    // ------------------------------------------------------------------
    // 解析与注入
    // ------------------------------------------------------------------

    /** 现场解析（命令线程会踩 GL，所以真正的注入排到渲染线程做）。 */
    private String applyLoad() {
        this.dirty = false;
        resetPlayer();
        if (this.currentFile != null) {
            try {
                ObjGeometry parsed = parseFile(this.currentFile);
                if (parsed.groups().isEmpty()) throw new IOException("模型没有可绘制的面");
                this.shown = parsed.source();
                this.geometry = parsed;
                enqueue(() -> {
                    if (this.geometry != parsed) return;
                    MeshManagerImpl manager = manager();
                    if (this.installedPreview != null && !this.installedPreview.equals(parsed.source())) {
                        manager.removeLoose(this.installedPreview);
                    }
                    manager.putLoose(parsed);
                    this.installedPreview = parsed.source();
                    // 内嵌贴图的注册同样踩 GL，和注入排在同一个渲染线程任务里，
                    // 否则本帧会先看到白模、下一帧才跳成贴图
                    manager.refreshEmbeddedTextures();
                });
                ObjLog.info("预览已解析 {}：顶点 {}，三角 {}，分组 {}", this.currentFile,
                        parsed.vertexCount(), parsed.triangleCount(), parsed.groups().size());
                if (this.snapOnLoad && !advanceSweep()) {
                    this.snapCountdown = this.snapDelay;
                }
                return "";
            } catch (Exception e) {
                this.geometry = null;
                this.shown = null;
                ObjLog.warn("预览解析失败 {}: {}", this.currentFile, e.toString());
                return "解析失败：" + e;
            }
        }
        if (this.shown != null) {
            this.geometry = ObjMeshLib.meshes().geometry(this.shown);
            return "";
        }
        this.geometry = null;
        return "还没有可显示的模型";
    }

    private ObjGeometry parseFile(Path file) throws IOException {
        this.dependencies.clear();
        this.dependenciesOwner = file;
        ResourceLocation id = this.placementId == null ? devId(file)
                : ResourceLocation.fromNamespaceAndPath(ALIAS_NAMESPACE, "placed/" + this.placementId + "/" + devId(file).getPath());
        String name = file.getFileName().toString().toLowerCase(Locale.ROOT);
        BbTextureStore store = manager().bbTextures();
        ObjParseOptions opts = parseOptionsFor(name);
        if (name.endsWith(".obj")) {
            return LooseObjLoader.parse(file, id, opts, store, this.dependencies::add);
        }
        // 注册同目录的 PNG 贴图（如果有）
        ResourceLocation texId = name.endsWith(".bbmodel") ? null : findAndRegisterTexture(file, store);

        if (name.endsWith(".bbmodel")) {
            try (Reader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
                return new BbModelParser(store).parse(id, reader, opts);
            }
        } else if (name.endsWith(".geo.json")) {
            GeoJsonParser.GeoTextureResolver resolver = texId != null ? (identifier, dir) -> texId : null;
            GeoJsonParser parser = new GeoJsonParser(resolver);
            try (Reader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
                return parser.parse(id, reader, opts);
            }
        } else {
            // java model .json
            JavaModelParser.TextureLookup lookup = texId != null ? path -> texId : null;
            JavaModelParser parser = new JavaModelParser(lookup);
            try (Reader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
                return parser.parse(id, reader, opts);
            }
        }
    }

    /**
     * 根据文件格式返回解析选项。
     * <p>bbmodel / geo.json / java model 三个格式本身就和 Minecraft 使用同一套坐标与 UV 约定
     * （Y-up、Z 向南、纹理左上角为原点、V 轴向下增加），既不需要镜像 Z，也不需要翻 V；
     * {@code mirrorZ} / {@code flipV} 只对 OBJ 这类 OpenGL 约定（前 = +Z、V 向上）有意义。
     * 若沿用 {@code flipV=true}，会把 Blockbench 顶原点的 V 再翻一次，导致贴图上下颠倒的
     * 「错位」假象——这也是 UV 表修好之后仍然错位的根因。
     */
    private ObjParseOptions parseOptionsFor(String fileName) {
        boolean isBbFormat = fileName.endsWith(".bbmodel") || fileName.endsWith(".geo.json") || fileName.endsWith(".json");
        return ObjParseOptions.builder()
                .scale(isBbFormat ? this.parseScale : this.objParseScale)
                .convertToMinecraftSpace(isBbFormat ? false : this.mirrorZ)
                .flipUvV(isBbFormat ? false : this.flipV)
                .doubleSided(this.doubleSided)
                .build();
    }

    /** 查找模型文件同目录的 PNG 贴图并注册。 */
    @Nullable
    private ResourceLocation findAndRegisterTexture(Path modelFile, BbTextureStore store) {
        Path dir = modelFile.getParent();
        if (dir == null) return null;
        String base = modelFile.getFileName().toString();
        // 去掉后缀得到基础名
        int dot = base.lastIndexOf('.');
        if (dot > 0) base = base.substring(0, dot);
        // 去掉 _geo / _java 后缀
        String baseClean = base.replaceFirst("_(geo|java)$", "");

        // 尝试几种命名约定
        String[] candidates = {base + ".png", baseClean + ".png"};
        for (String c : candidates) {
            Path png = dir.resolve(c);
            if (Files.isRegularFile(png)) {
                this.dependencies.add(png);
                return store.registerExternal(png);
            }
        }
        // 扫描同目录所有 PNG，取第一个非 preview 的
        try (var stream = Files.list(dir)) {
            for (Path p : stream.toList()) {
                String fn = p.getFileName().toString().toLowerCase(Locale.ROOT);
                if (fn.endsWith(".png") && !fn.equals("preview.png") && !fn.equals(base + ".png")) {
                    this.dependencies.add(p);
                    return store.registerExternal(p);
                }
            }
        } catch (IOException ignored) {
        }
        return null;
    }

    /** 快速判断 .json 是否是 java model（包含 "elements" 键）。 */
    private static boolean looksLikeModelJson(Path file) {
        try {
            // 只读前 512 字节判断是否含 "elements"
            byte[] head = new byte[512];
            int read;
            try (var is = Files.newInputStream(file)) {
                read = is.read(head);
            }
            if (read <= 0) return false;
            String s = new String(head, 0, read, StandardCharsets.UTF_8);
            return s.contains("\"elements\"") || s.contains("\"minecraft:geometry\"");
        } catch (IOException e) {
            return false;
        }
    }

    /** 磁盘文件的合成 id：{@code objmeshlib:dev/<路径哈希>/<ascii 文件名>}。 */
    private static ResourceLocation devId(Path file) {
        String absolute = file.toAbsolutePath().toString();
        String bucket = Integer.toString(Math.abs(absolute.hashCode()), 36);
        StringBuilder name = new StringBuilder();
        String raw = file.getFileName().toString();
        for (int i = 0; i < raw.length(); i++) {
            char c = Character.toLowerCase(raw.charAt(i));
            if (c >= 'a' && c <= 'z' || c >= '0' && c <= '9' || c == '.' || c == '_' || c == '-') {
                name.append(c);
            } else if (name.length() > 0 && name.charAt(name.length() - 1) != '_') {
                name.append('_');
            }
        }
        while (name.length() > 0 && name.charAt(name.length() - 1) == '_') {
            name.setLength(name.length() - 1);
        }
        return ResourceLocation.fromNamespaceAndPath(ALIAS_NAMESPACE,
                "dev/" + bucket + "/" + (name.isEmpty() ? "model" : name));
    }

    private MeshManagerImpl manager() {
        return (MeshManagerImpl) ObjMeshLib.meshes();
    }

    private void enqueue(Runnable task) {
        synchronized (this.deferred) {
            this.deferred.add(task);
        }
    }

    private void drainDeferred() {
        List<Runnable> batch = new ArrayList<>(4);
        synchronized (this.deferred) {
            while (!this.deferred.isEmpty()) {
                batch.add(this.deferred.poll());
            }
        }
        for (Runnable task : batch) {
            try {
                task.run();
            } catch (RuntimeException e) {
                ObjLog.warn("预览的延后任务失败：{}", e.toString());
            }
        }
    }

    // ------------------------------------------------------------------
    // 世界放置（副本落盘，记录由 {@link WorldPlacements} 按世界 / 维度接管）
    // ------------------------------------------------------------------

    /**
     * 按当前（或指定）模式把模型放一份到世界里。
     *
     * @param mode     {@code free} / {@code block}；{@code null} 沿用上一次的设置
     * @param position 指定锚点；{@code null} 用当前锚点（跟随模式下就是视线前方）
     */
    public String place(@Nullable String mode, @Nullable Vec3 position) {
        ensureStateRead();
        if (mode != null) {
            String error = applyPlaceMode(mode);
            if (error != null) {
                return error;
            }
        }
        return PLACEMENTS.place(this, position);
    }

    /** 当前维度的放置副本清单。 */
    public String placements() {
        return PLACEMENTS.summary();
    }

    /** 按编号移除一份副本（磁盘记录改名保留，不递归删存档目录）。 */
    public String unplace(String id) {
        return PLACEMENTS.remove(id);
    }

    /** 改放置模式；返回 {@code null} 表示成功。 */
    @Nullable
    private String applyPlaceMode(String mode) {
        String value = mode.toLowerCase(Locale.ROOT);
        if (value.equals(PlacementStore.MODE_FREE) || value.equals(PlacementStore.MODE_BLOCK)) {
            this.placeMode = value;
            save();
            return null;
        }
        return "!放置模式只有 free（世界坐标）/ block（吸附方块格），收到 " + mode;
    }

    /** 放置模式说明，给命令与面板回显用。 */
    public String placeMode() {
        return this.placeMode;
    }

    /**
     * 设后续 {@code place} 的默认归组名（多方块结构用）；{@code clear}／空名退回散件。
     * 只影响新放的副本，要改已放的用 {@link #retag}。
     */
    public String setPlaceGroup(String name) {
        ensureStateRead();
        this.placeGroup = name == null || name.isEmpty() || name.equalsIgnoreCase("clear")
                ? "" : PlacementStore.sanitizeGroup(name);
        save();
        return this.placeGroup.isEmpty() ? "已取消自动归组，后续 place 存为散件" : "后续放置归入组：" + this.placeGroup;
    }

    /** 当前默认归组名。 */
    public String placeGroup() {
        return this.placeGroup;
    }

    /** 当前维度的分组清单；{@code name} 为空时只列各组件数。 */
    public String groups(@Nullable String name) {
        return PLACEMENTS.groups(name);
    }

    /** 整组平移（块吸附的副本平移后重新贴格心）。 */
    public String moveGroup(String name, Vec3 delta) {
        return PLACEMENTS.moveGroup(name, delta);
    }

    /** 把一份已放的副本改归到某组。 */
    public String retag(String id, @Nullable String name) {
        return PLACEMENTS.retag(id, name);
    }

    /** 整组移除（磁盘记录改名保留）。 */
    public String removeGroup(String name) {
        return PLACEMENTS.removeGroup(name);
    }

    /** 换世界 / 换维度时告知当前作用域（只影响锚点复活判断，不动副本）。 */
    void enterScope(@Nullable String scope) {
        if (Objects.equals(this.currentScope, scope)) {
            return;
        }
        this.currentScope = scope;
        this.lastDrawnAnchor = null;
    }

    /**
     * 锚点是不是属于眼下这个世界。旧状态文件没写 {@code anchorScope} 时当作可用，
     * 否则升级一次就把人辛苦钉好的锚点吞掉；但一旦写了作用域又不匹配，
     * 宁可不画也不能把模型钉到另一个世界的坐标上。
     */
    private boolean anchorUsable() {
        return this.hasAnchor && (this.anchorScope == null || Objects.equals(this.anchorScope, this.currentScope));
    }

    /** 供 {@link WorldPlacements} 调用：算锚点、按模式吸附、连依赖文件交给 store 落盘。 */
    PlacementStore.Entry placeIn(PlacementStore store, Entity player, @Nullable Vec3 position) throws IOException {
        ensureStateRead();
        if (this.currentFile == null && this.shown == null) {
            throw new IOException("还没有可放置的模型：先 show 或 mesh");
        }
        Vec3 anchor = position != null ? position : currentAnchor(player);
        if (PlacementStore.MODE_BLOCK.equals(this.placeMode)) {
            anchor = PlacementStore.snap(anchor);
        }
        JsonObject snapshot = settings();
        snapshot.addProperty("placeMode", this.placeMode);
        snapshot.addProperty("box", this.showBox);
        if (!this.placeGroup.isEmpty()) {
            snapshot.addProperty("group", this.placeGroup);
        }
        return store.add(anchor, snapshot, this.currentFile, this.shown, dependenciesForCurrent());
    }

    /** 依赖清单必须来自当前文件的解析结果，对不上就先解析一次只为收集依赖。 */
    private List<Path> dependenciesForCurrent() throws IOException {
        if (this.currentFile == null) {
            return List.of();
        }
        if (!Objects.equals(this.dependenciesOwner, this.currentFile)) {
            parseFile(this.currentFile);
        }
        return List.copyOf(this.dependencies);
    }

    /** 由磁盘副本建一个只用于绘制的预览实例（不读写全局状态文件）。 */
    static ModelPreview placed(PlacementStore.Entry entry) {
        ModelPreview preview = new ModelPreview();
        preview.stateRead = true;
        preview.visible = true;
        // 副本只要「一定画得出来」：常驻 VBO 路径出问题整块空白还不好归因，这里强制 CPU 提交
        preview.gpu = false;
        preview.placementId = entry.id();
        preview.placeMode = entry.mode();
        try {
            preview.readSettings(entry.settings());
        } catch (RuntimeException e) {
            ObjLog.warn("放置副本 {} 参数损坏，改用默认：{}", entry.id(), e.toString());
            preview.readSettings(new JsonObject());
        }
        preview.showBox = bool(entry.settings(), "box", false);
        if (entry.model() != null) {
            preview.currentFile = entry.model();
        } else {
            preview.shown = entry.resource();
            if (preview.shown != null) {
                ObjMeshLib.meshes().register(preview.shown);
            }
        }
        preview.dirty = true;
        return preview;
    }

    /** 渲染线程：把副本画在给定世界坐标（相机取自 {@link RenderLevelStageEvent}）。 */
    void drawPlacement(RenderLevelStageEvent event, MultiBufferSource.BufferSource buffers, Vec3 anchor)
            throws IOException {
        if (this.dirty) {
            loadPlacement();
        }
        ObjGeometry geometry = this.geometry;
        if (geometry == null || geometry.groups().isEmpty()) {
            // 资源包通路的几何要等下一次重载才有，标脏让下一帧再试一次
            if (this.currentFile == null) {
                this.dirty = true;
            }
            return;
        }
        long now = System.nanoTime();
        float delta = this.lastFrameNano == 0L ? 0.0F : (now - this.lastFrameNano) / 1.0E9F;
        this.lastFrameNano = now;
        if (this.spin) {
            this.spinAngle = (this.spinAngle + this.spinSpeed * delta) % 360.0F;
        }
        Vec3 cam = event.getCamera().getPosition();
        PoseStack poseStack = event.getPoseStack();
        poseStack.pushPose();
        poseStack.translate(anchor.x - cam.x, anchor.y - cam.y, anchor.z - cam.z);
        if (this.spinAngle != 0.0F) {
            this.spinQuaternion.rotationAxis(this.spinAngle * ObjMath.DEG_TO_RAD, 0.0F, 1.0F, 0.0F);
            poseStack.mulPose(this.spinQuaternion);
        }
        this.transform.apply(poseStack);
        applyAlign(geometry.bounds(), poseStack);
        SkeletonPose pose = updateAnimation(geometry, delta);
        ObjMeshLib.renderer().render(geometry, pose, poseStack, buffers,
                ObjMeshRenderer.FULL_BRIGHT_LIGHT, OverlayTexture.NO_OVERLAY,
                ObjRenderOptions.builder().gpuBuffers(false).useMaterialColor(true).build());
        if (this.showBox) {
            ObjBounds b = geometry.bounds();
            LevelRenderer.renderLineBox(poseStack, buffers.getBuffer(RenderType.lines()),
                    new AABB(b.minX(), b.minY(), b.minZ(), b.maxX(), b.maxY(), b.maxZ()),
                    1.0F, 0.65F, 0.15F, 1.0F);
        }
        poseStack.popPose();
    }

    /** 渲染线程：解析副本自带的模型文件并直接注入（本层就在 GL 上，不用排 deferred）。 */
    private void loadPlacement() throws IOException {
        this.dirty = false;
        resetPlayer();
        if (this.currentFile != null) {
            ObjGeometry parsed = parseFile(this.currentFile);
            if (parsed.groups().isEmpty()) {
                throw new IOException("模型没有可绘制的面");
            }
            this.shown = parsed.source();
            this.geometry = parsed;
            MeshManagerImpl manager = manager();
            manager.putLoose(parsed);
            this.installedPreview = parsed.source();
            manager.refreshEmbeddedTextures();
            return;
        }
        this.geometry = this.shown == null ? null : ObjMeshLib.meshes().geometry(this.shown);
    }

    /** 离开世界 / 移除副本：撤掉外注网格（显存由管理器跨线程回收）。 */
    void releasePlacement() {
        try {
            // 只拆自己外注的那份。shown 可能是使用方正常注册的资源网格，清它会连累真实通路。
            if (this.installedPreview != null) {
                manager().removeLoose(this.installedPreview);
            }
        } catch (RuntimeException e) {
            ObjLog.warn("释放放置副本 {} 失败：{}", this.placementId, e.toString());
        }
        this.geometry = null;
        resetPlayer();
    }

    // ------------------------------------------------------------------
    // 状态落盘
    // ------------------------------------------------------------------

    private Path statePath() {
        return Bootstrap.configDir().resolve(STATE_FILE);
    }

    private static String profileKey(@Nullable Path file, @Nullable ResourceLocation id) {
        if (file == null) return id == null ? "" : "resource:" + id;
        String path = file.toAbsolutePath().normalize().toString();
        return "file:" + (File.separatorChar == '\\' ? path.toLowerCase(Locale.ROOT) : path);
    }

    private void selectProfile(String key) {
        this.lastDrawnAnchor = null;
        if (key.equals(profileKey(this.currentFile, this.shown))) return;
        this.snapCountdown = -1;
        this.sweepTimes.clear();
        this.spinAngle = 0;
        JsonElement entry = this.profiles.get(key);
        try {
            readSettings(entry != null && entry.isJsonObject() ? entry.getAsJsonObject() : new JsonObject());
        } catch (RuntimeException e) {
            ObjLog.warn("忽略损坏的模型参数 {}：{}", key, e.toString());
            readSettings(new JsonObject());
        }
    }

    private void readSettings(JsonObject o) {
        this.spin = bool(o, "spin", false);
        this.spinSpeed = num(o, "spinSpeed", 45.0F);
        this.distance = num(o, "distance", DEFAULT_DISTANCE);
        this.alignMode = str(o, "align", "center");
        this.parseScale = num(o, "parseScale", 1.0F / 16.0F);
        this.objParseScale = num(o, "objParseScale", 1.0F);
        this.mirrorZ = bool(o, "mirrorZ", true);
        this.flipV = bool(o, "flipV", true);
        this.doubleSided = bool(o, "doubleSided", true);
        this.animate = bool(o, "animate", true);
        this.animSpeed = num(o, "animSpeed", 1.0F);
        this.animTime = num(o, "animTime", Float.NaN);
        this.clipName = str(o, "clipName", null);
        this.transform.fromJson(o.has("transform") && o.get("transform").isJsonObject()
                ? o.getAsJsonObject("transform") : null);
    }

    private JsonObject settings() {
        JsonObject o = new JsonObject();
        o.addProperty("spin", this.spin);
        o.addProperty("spinSpeed", this.spinSpeed);
        o.addProperty("distance", this.distance);
        o.addProperty("align", this.alignMode);
        o.addProperty("parseScale", this.parseScale);
        o.addProperty("objParseScale", this.objParseScale);
        o.addProperty("mirrorZ", this.mirrorZ);
        o.addProperty("flipV", this.flipV);
        o.addProperty("doubleSided", this.doubleSided);
        o.addProperty("animate", this.animate);
        o.addProperty("animSpeed", this.animSpeed);
        if (Float.isFinite(this.animTime)) o.addProperty("animTime", this.animTime);
        if (this.clipName != null) o.addProperty("clipName", this.clipName);
        o.add("transform", this.transform.toJson());
        return o;
    }

    void ensureStateRead() {
        if (this.stateRead) {
            return;
        }
        this.stateRead = true;
        Path path = statePath();
        if (!Files.isRegularFile(path)) {
            return;
        }
        try {
            JsonElement read = com.google.gson.JsonParser.parseString(Files.readString(path, StandardCharsets.UTF_8));
            if (!read.isJsonObject()) {
                return;
            }
            JsonObject o = read.getAsJsonObject();
            this.visible = bool(o, "visible", this.visible);
            this.follow = bool(o, "follow", this.follow);
            this.showBox = bool(o, "showBox", this.showBox);
            if (o.has("profiles") && o.get("profiles").isJsonObject()) this.profiles = o.getAsJsonObject("profiles");
            readSettings(o);
            this.gpu = bool(o, "gpu", this.gpu);
            this.probe = bool(o, "probe", this.probe);
            this.anchorScope = str(o, "anchorScope", null);
            this.anchorX = num(o, "anchorX", this.anchorX);
            this.anchorY = num(o, "anchorY", this.anchorY);
            this.anchorZ = num(o, "anchorZ", this.anchorZ);
            this.hasAnchor = bool(o, "hasAnchor", this.hasAnchor);
            this.snapOnLoad = bool(o, "snapOnLoad", this.snapOnLoad);
            this.snapDelay = (int) num(o, "snapDelay", this.snapDelay);
            String mode = str(o, "placeMode", PlacementStore.MODE_FREE);
            this.placeMode = PlacementStore.MODE_BLOCK.equals(mode) ? PlacementStore.MODE_BLOCK : PlacementStore.MODE_FREE;
            this.placeGroup = PlacementStore.groupOf(o);
            JsonElement sweep = o.get("animSweep");
            if (sweep != null && sweep.isJsonArray()) {
                this.sweepTimes.clear();
                for (JsonElement value : sweep.getAsJsonArray()) {
                    if (value.isJsonPrimitive() && value.getAsJsonPrimitive().isNumber()) {
                        this.sweepTimes.add(value.getAsFloat());
                    }
                }
            }
            this.lastDir = str(o, "lastDir", null);
            this.queueIndex = (int) num(o, "queueIndex", this.queueIndex);
            String file = o.has("currentFile") && !o.get("currentFile").isJsonNull() ? o.get("currentFile").getAsString() : null;
            if (file != null && !file.isEmpty() && Files.isRegularFile(Path.of(file))) {
                this.currentFile = Path.of(file);
                this.dirty = true;
            }
            String id = o.has("shown") && !o.get("shown").isJsonNull() ? o.get("shown").getAsString() : null;
            if (this.currentFile == null && id != null && !id.isEmpty()) {
                try {
                    this.shown = ResourceLocation.parse(id);
                    this.dirty = true;
                } catch (RuntimeException ignored) {
                    // 手改坏了字段就忽略，不影响其它状态
                }
            }
            // 旧版只有顶层参数，即使启动后直接换模型，也先保留上一件的设置。
            String active = profileKey(this.currentFile, this.shown);
            if (!active.isEmpty()) this.profiles.add(active, settings());
            if (this.lastDir != null && this.queue.isEmpty()) {
                scan(Path.of(this.lastDir));
            }
        } catch (Exception e) {
            ObjLog.warn("预览状态读取失败 {}：{}", path, e.toString());
        }
    }

    /** 写状态文件（命令后调用；文件很小，直接同步写）。 */
    public void save() {
        if (this.placementId != null) return;
        try {
            JsonObject o = settings();
            String active = profileKey(this.currentFile, this.shown);
            if (!active.isEmpty()) this.profiles.add(active, o.deepCopy());
            o.add("profiles", this.profiles);
            o.addProperty("visible", this.visible);
            o.addProperty("follow", this.follow);
            o.addProperty("showBox", this.showBox);
            o.addProperty("gpu", this.gpu);
            o.addProperty("probe", this.probe);
            o.addProperty("anchorScope", this.anchorScope);
            o.addProperty("anchorX", this.anchorX);
            o.addProperty("anchorY", this.anchorY);
            o.addProperty("anchorZ", this.anchorZ);
            o.addProperty("hasAnchor", this.hasAnchor);
            o.addProperty("snapOnLoad", this.snapOnLoad);
            o.addProperty("snapDelay", this.snapDelay);
            o.addProperty("placeMode", this.placeMode);
            o.addProperty("group", this.placeGroup);
            if (!this.sweepTimes.isEmpty()) {
                // 只在真的排了扫帧时写这个键，普通状态文件保持干净
                JsonArray sweep = new JsonArray();
                for (float t : this.sweepTimes) {
                    sweep.add(t);
                }
                o.add("animSweep", sweep);
            }
            o.addProperty("lastDir", this.lastDir);
            o.addProperty("queueIndex", this.queueIndex);
            o.addProperty("currentFile", this.currentFile == null ? null : this.currentFile.toString());
            o.addProperty("shown", this.shown == null ? null : this.shown.toString());
            PlacementStore.writeJson(statePath(), o);
        } catch (Exception e) {
            ObjLog.warn("预览状态写入失败：{}", e.toString());
        }
    }

    /** 退出时释放外注网格（GL 对象由管理器统一回收）。 */
    public void shutdown() {
        this.queue.clear();
        this.sweepTimes.clear();
        this.geometry = null;
        this.shown = null;
        this.currentFile = null;
    }

    // ------------------------------------------------------------------
    // 小工具
    // ------------------------------------------------------------------

    private static String fail(String message) {
        return "!" + message;
    }

    private static String toggle(boolean on) {
        return on ? "开" : "关";
    }

    private static String vectorText(Vector3f v) {
        return "(" + round(v.x, 3) + ", " + round(v.y, 3) + ", " + round(v.z, 3) + ")";
    }

    /** 日志与提示里的定小数输出，避免把 0.06666667 直丢给玩家。 */
    private static String round(double value, int digits) {
        double factor = Math.pow(10.0, digits);
        return String.format(Locale.ROOT, "%s", Math.round(value * factor) / factor);
    }

    private static boolean bool(JsonObject o, String key, boolean fallback) {
        JsonElement e = o.get(key);
        return e == null || e.isJsonNull() ? fallback : e.getAsBoolean();
    }

    private static float num(JsonObject o, String key, float fallback) {
        JsonElement e = o.get(key);
        return e == null || e.isJsonNull() ? fallback : e.getAsFloat();
    }

    private static double num(JsonObject o, String key, double fallback) {
        JsonElement e = o.get(key);
        return e == null || e.isJsonNull() ? fallback : e.getAsDouble();
    }

    private static String str(JsonObject o, String key, String fallback) {
        JsonElement e = o.get(key);
        return e == null || !e.isJsonPrimitive() || !e.getAsJsonPrimitive().isString() ? fallback : e.getAsString();
    }
}
