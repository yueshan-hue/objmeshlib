package net.objmeshlib.api;

import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.resources.ResourceLocation;
import net.objmeshlib.api.anim.AnimationPlayer;
import net.objmeshlib.api.anim.AttackActions;
import net.objmeshlib.api.anim.AnimationResource;
import net.objmeshlib.api.anim.SkeletonPose;
import net.objmeshlib.api.debug.DebugTransform;
import net.objmeshlib.api.debug.IDebugTransform;
import net.objmeshlib.api.mesh.ObjBounds;
import net.objmeshlib.api.mesh.ObjGeometry;
import net.objmeshlib.api.render.ObjItemRenderHelper;
import net.objmeshlib.api.render.ObjMeshRenderer;
import net.objmeshlib.api.render.ObjRenderOptions;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.api.distmarker.OnlyIn;
import org.jetbrains.annotations.Nullable;
import org.joml.Matrix4f;

/**
 * 「一份正在显示的 OBJ 模型」= 网格 + 动画状态 + 渲染选项（使用方长期持有的对象）。
 *
 * <p>一个 {@code ObjInstance} 对应一个显示目标（一个物品栈、一个实体、一个手持模型），
 * 内部持有自己的 {@link AnimationPlayer}，因此多个实例播放同一个动画资源互不干扰；
 * 网格顶点与 VBO 则是按 {@link ResourceLocation} 共享的，不会随实例数量翻倍。
 *
 * <h2>典型循环</h2>
 * <pre>{@code
 * ObjInstance inst = ObjMeshLib.instance(OBJ, ANIM, "idle");
 * inst.useDebugConfig("mymod:cannon");        // 可选：接入游戏内调试 UI
 *
 * // tick / render 前
 * inst.update(deltaSeconds);
 * // 渲染
 * inst.render(poseStack, bufferSource, light, OverlayTexture.NO_OVERLAY);
 * }</pre>
 *
 * <p>非线程安全：只在渲染线程（或自己的客户端 tick 里）使用。
 */
@OnlyIn(Dist.CLIENT)
public final class ObjInstance {
    private final ResourceLocation meshLocation;
    @Nullable
    private final ResourceLocation animationLocation;

    private ObjRenderOptions options;
    @Nullable
    private String debugKey;
    @Nullable
    private IDebugTransform lastDebug;
    @Nullable
    private ObjRenderOptions debugBoundOptions;

    /** 代码侧直接绑定的动画资源；优先于 {@link #animationLocation} 与内嵌动画。 */
    @Nullable
    private AnimationResource customAnimation;

    @Nullable
    private AnimationResource boundResource;
    @Nullable
    private AnimationPlayer player;

    /** 记下当前动画名与时间，资源重载后自动接上，避免闪回绑定姿态。 */
    @Nullable
    private String clipName;
    private float clipFade;
    private float clipTime;
    private float baseSpeed = 1.0F;
    private float age;
    private float interpolation = 1.0F;

    @Nullable
    private ObjGeometry cachedGeometry;

    /** 当前代数快照里取到的网格；仅用于同帧内复用，跨重载一律重新向管理器取。 */
    private long cacheGeneration = -1L;

    private ObjInstance(ResourceLocation meshLocation, @Nullable ResourceLocation animationLocation, ObjRenderOptions options) {
        this.meshLocation = meshLocation;
        this.animationLocation = animationLocation;
        this.options = options;
    }

    public static ObjInstance of(ResourceLocation mesh) {
        return new ObjInstance(mesh, null, ObjRenderOptions.DEFAULT);
    }

    public static ObjInstance of(ResourceLocation mesh, @Nullable ResourceLocation animation) {
        return new ObjInstance(mesh, animation, ObjRenderOptions.DEFAULT);
    }

    public static ObjInstance of(ResourceLocation mesh, @Nullable ResourceLocation animation, ObjRenderOptions options) {
        return new ObjInstance(mesh, animation, options == null ? ObjRenderOptions.DEFAULT : options);
    }

    // ------------------------------------------------------------------
    // 资源
    // ------------------------------------------------------------------

    public ResourceLocation meshLocation() {
        return this.meshLocation;
    }

    @Nullable
    public ResourceLocation animationLocation() {
        return this.animationLocation;
    }

    /** 取网格（未加载会触发一次现场解析）。可能为 {@code null}：文件缺失或解析失败。 */
    @Nullable
    public ObjGeometry geometry() {
        net.objmeshlib.api.ObjMeshManager manager = ObjMeshLib.meshes();
        if (this.cachedGeometry != null && manager.generation() == this.cacheGeneration) {
            return this.cachedGeometry;
        }
        this.cachedGeometry = manager.geometry(this.meshLocation);
        this.cacheGeneration = manager.generation();
        return this.cachedGeometry;
    }

    /** 有可用网格（存在且非空）。 */
    public boolean hasGeometry() {
        ObjGeometry geometry = geometry();
        return geometry != null && geometry.vertexCount() > 0;
    }

    /**
     * 丢弃本地网格引用。管理器已按重载代数自动失效，本方法只为兼容旧调用保留。
     */
    @Deprecated
    public void clearGeometryCache() {
        this.cachedGeometry = null;
        this.cacheGeneration = -1L;
    }

    public ObjBounds bounds() {
        ObjGeometry geometry = geometry();
        return geometry == null ? ObjBounds.EMPTY : geometry.bounds();
    }

    // ------------------------------------------------------------------
    // 动画
    // ------------------------------------------------------------------

    /**
     * 当前播放器；动画资源换代（含首次加载完成）后会自动重建，
     * 并把动画名与时间点接回去。
     */
    public AnimationPlayer player() {
        AnimationResource resource = resolveAnimation();
        if (this.player != null && resource == this.boundResource) {
            return this.player;
        }
        AnimationPlayer next = AnimationPlayer.of(resource);
        next.setSpeed(this.baseSpeed);
        if (this.clipName != null) {
            next.play(this.clipName, 0.0F);
        }
        if (this.clipTime > 0.0F) {
            next.setTime(this.clipTime);
        }
        this.player = next;
        this.boundResource = resource;
        return next;
    }

    /**
     * 生效的动画资源优先级：
     * <ol>
     *     <li>{@link #setAnimation(AnimationResource)} 代码绑定；</li>
     *     <li>显式 {@code animationLocation}（资源包 / {@link ObjMeshLib#putAnimation}）；</li>
     *     <li>网格自带内嵌动画（{@code .bbmodel} 的 {@code animations[]}）。</li>
     * </ol>
     */
    @Nullable
    private AnimationResource resolveAnimation() {
        if (this.customAnimation != null) {
            return adaptToModel(this.customAnimation);
        }
        if (this.animationLocation != null) {
            AnimationResource external = ObjMeshLib.meshes().animation(this.animationLocation);
            if (external != null) {
                return adaptToModel(external);
            }
        }
        ObjGeometry geometry = geometry();
        return geometry == null ? null : geometry.embeddedAnimation();
    }

    /**
     * 自带骨架的自定义动画 JSON 以文件单位书写。若本实例的模型骨架记录了非恒等的模型空间
     * （原版 json / geo 默认 scale 1/16），返回换算到烘焙顶点空间的副本；OBJ 等未记录空间的模型原样返回。
     */
    private AnimationResource adaptToModel(AnimationResource resource) {
        if (!net.objmeshlib.internal.bb.ModelSpace.isFileUnitCustom(resource)) {
            return resource;
        }
        ObjGeometry geometry = geometry();
        AnimationResource embedded = geometry == null ? null : geometry.embeddedAnimation();
        if (embedded == null) {
            return resource;
        }
        return net.objmeshlib.internal.bb.ModelSpace.adaptCustom(resource, embedded.skeleton());
    }

    /** 本实例能不能动起来：代码绑定、外部动画 id、或网格自带内嵌动画。 */
    public boolean hasAnimation() {
        if (this.customAnimation != null) {
            return !this.customAnimation.clips().isEmpty();
        }
        if (this.animationLocation != null) {
            return true;
        }
        ObjGeometry geometry = geometry();
        return geometry != null && geometry.hasAnimation();
    }

    /** 可用的动画名（内嵌 + 外部都算）。 */
    public java.util.Set<String> clipNames() {
        return player().clipNames();
    }

    /** 当前姿态（已 {@code update}）。没有动画资源时是只含 root 的静态姿态。 */
    public SkeletonPose pose() {
        return player().pose();
    }

    /** 帧内插值比例，0..1；由 {@link #setInterpolation(float)} 决定用哪一帧姿态。 */
    public SkeletonPose poseInterpolated() {
        return this.interpolation >= 0.999F ? pose() : player().poseInterpolated(this.interpolation);
    }

    public ObjInstance setInterpolation(float partial) {
        this.interpolation = Math.clamp(partial, 0.0F, 1.0F);
        return this;
    }

    /**
     * 把一份代码构建（或任意）的 {@link AnimationResource} 绑到本实例。
     * 优先级高于 {@link #animationLocation()} 与网格内嵌动画；传 {@code null} 取消绑定。
     * 绑定后请再 {@link #play(String)} 指定剪辑名。
     */
    public ObjInstance setAnimation(@Nullable AnimationResource resource) {
        this.customAnimation = resource;
        // 迫使下次 player() 按新资源重建
        this.player = null;
        this.boundResource = null;
        return this;
    }

    /** 当前代码绑定的动画；未绑定时为 {@code null}（仍可能走 id / 内嵌）。 */
    @Nullable
    public AnimationResource customAnimation() {
        return this.customAnimation;
    }

        /** 播放动画；{@code null} 表示停止并回到绑定姿态。 */
    public ObjInstance play(@Nullable String clip) {
        return play(clip, 0.0F);
    }

    /**
     * @param fadeSeconds 淡入秒数，0 即硬切
     */
    public ObjInstance play(@Nullable String clip, float fadeSeconds) {
        this.clipName = clip;
        this.clipFade = fadeSeconds;
        this.clipTime = 0.0F;
        player().play(clip, fadeSeconds);
        return this;
    }

    public ObjInstance playOverlay(@Nullable String clip) {
        return playOverlay(clip, 0.0F);
    }

    public ObjInstance playOverlay(@Nullable String clip, float fadeSeconds) {
        player().playOverlay(clip, fadeSeconds);
        return this;
    }

    public ObjInstance stopOverlay() {
        player().stopOverlay();
        return this;
    }

    public ObjInstance onFinished(AnimationPlayer.CompletionListener listener) {
        player().onFinished(listener);
        return this;
    }

    /** 时间轴事件（特效 / 粒子 / 音效 / 指令）主监听。 */
    public ObjInstance onAnimationEvent(AnimationPlayer.EventListener listener) {
        player().onEvent(listener);
        return this;
    }

    /** 攻击方式接入（同一实例复用同一 {@link AttackActions}）。 */
    public AttackActions attacks() {
        return player().attacks();
    }

    /** 以 overlay 播放已声明或同名的攻击样式。 */
    public ObjInstance playAttack(String style) {
        attacks().play(style);
        return this;
    }

    public ObjInstance playAttack(String style, float fadeSeconds) {
        attacks().play(style, fadeSeconds);
        return this;
    }

    public boolean isAnimFinished() {
        return player().isFinished();
    }

    public ObjInstance stop() {

        this.clipName = null;
        this.clipTime = 0.0F;
        player().stop();
        return this;
    }

    /** 资源还没加载时，动画名先记下来，加载完成后由 {@link #player()} 补播。 */
    @Nullable
    public String currentClip() {
        return this.clipName;
    }

    public ObjInstance setSpeed(float speed) {
        this.baseSpeed = speed <= 0.0F ? 1.0F : speed;
        if (this.player != null) {
            this.player.setSpeed(this.baseSpeed);
        }
        return this;
    }

    public float speed() {
        return this.baseSpeed;
    }

    public ObjInstance pause() {
        player().pause();
        return this;
    }

    public ObjInstance resume() {
        player().resume();
        return this;
    }

    public ObjInstance setTime(float seconds) {
        this.clipTime = seconds;
        player().setTime(seconds);
        return this;
    }

    /** 当前动画时间（秒）。 */
    public float animationTime() {
        return this.player == null ? this.clipTime : this.player.time();
    }

    /** 实例存活总时长（秒），可用于外部自定效果。 */
    public float age() {
        return this.age;
    }

    /**
     * 推进动画。若绑定了调试配置且其中冻结了时间，则本帧直接采用那个时间。
     *
     * @param deltaSeconds 距上一帧的秒数
     */
    public void update(float deltaSeconds) {
        AnimationPlayer player = player();
        IDebugTransform debug = this.debugTransformOrNull();
        if (debug != null) {
            float speedOverride = debug.animationSpeedOverride();
            player.setSpeed(speedOverride > 0.0F ? speedOverride : this.baseSpeed);
            float frozen = debug.animationTimeOverride();
            if (!Float.isNaN(frozen)) {
                player.setTime(frozen);
                this.clipTime = frozen;
                this.age = frozen;
                return;
            }
        }
        player.update(deltaSeconds);
        this.clipTime = player.time();
        this.age += deltaSeconds;
    }

    /** 按一个 tick（0.05 秒）推进，适合 {@code ClientTickEvent} 驱动。 */
    public void tick() {
        update(0.05F);
    }

    /** 某根骨骼的模型矩阵（供外部自己做数学，例如把局部坐标换算到世界）。 */
    public Matrix4f boneMatrix(String boneName, Matrix4f dest) {
        return poseInterpolated().modelMatrix(boneName, dest);
    }

    // ------------------------------------------------------------------
    // 渲染选项与调试
    // ------------------------------------------------------------------

    public ObjRenderOptions options() {
        return this.options;
    }

    /** 换渲染选项（会连带丢弃已绑定的调试选项缓存）。 */
    public ObjInstance withOptions(ObjRenderOptions options) {
        this.options = options == null ? ObjRenderOptions.DEFAULT : options;
        this.debugBoundOptions = null;
        return this;
    }

    /** 直接用外部实现（自己的 UI 每帧供给）。传 {@code null} 取消。 */
    public ObjInstance withDebugTransform(@Nullable IDebugTransform transform) {
        this.debugKey = null;
        this.lastDebug = transform;
        this.options = this.options.withDebugTransform(transform);
        this.debugBoundOptions = null;
        return this;
    }

    /**
     * 绑定一份持久化调试配置（需求 5 的推荐用法）。
     * 之后外部 UI 只需改 {@code ObjMeshLib.debug().getOrCreate(key)}，本实例下一帧就生效。
     */
    public ObjInstance useDebugConfig(String key) {
        this.debugKey = key;
        this.lastDebug = null;
        this.debugBoundOptions = null;
        return this;
    }

    public ObjInstance useDebugConfig(ResourceLocation key) {
        return useDebugConfig(key.toString());
    }

    @Nullable
    public String debugKey() {
        return this.debugKey;
    }

    /** 拿到可写的调试变换（同时把 {@link #debugKey()} 置好，便于 UI 直接改数值）。 */
    public DebugTransform debugTransformForUi() {
        String key = this.debugKey == null ? this.meshLocation.toString() : this.debugKey;
        this.debugKey = key;
        return ObjMeshLib.debug().getOrCreate(key);
    }

    @Nullable
    private IDebugTransform debugTransformOrNull() {
        String key = this.debugKey;
        return key == null ? this.options.debugTransform() : ObjMeshLib.debug().resolve(key);
    }

    /** 每帧渲染前合成真正生效的选项：调试配置优先于 {@link #options()} 里静态挂的那份。 */
    private ObjRenderOptions effectiveOptions(@Nullable ObjRenderOptions override) {
        ObjRenderOptions base = override == null ? this.options : override;
        String key = this.debugKey;
        if (key == null) {
            return base;
        }
        IDebugTransform transform = ObjMeshLib.debug().resolve(key);
        if (transform == this.lastDebug && this.debugBoundOptions != null) {
            return this.debugBoundOptions;
        }
        this.lastDebug = transform;
        this.debugBoundOptions = base.withDebugTransform(transform);
        return this.debugBoundOptions;
    }

    // ------------------------------------------------------------------
    // 渲染
    // ------------------------------------------------------------------

    /** 用实例自身选项渲染（世界 / 手持 / GUI 皆可，只要调用方已经把 PoseStack 摆好）。 */
    public void render(PoseStack poseStack, MultiBufferSource buffers, int light, int overlay) {
        render(poseStack, buffers, light, overlay, null);
    }

    /** 用一份临时选项覆盖（例如高亮时换 resolver）。 */
    public void render(
            PoseStack poseStack,
            MultiBufferSource buffers,
            int light,
            int overlay,
            @Nullable ObjRenderOptions override
    ) {
        ObjGeometry geometry = geometry();
        if (geometry == null || geometry.vertexCount() == 0) {
            return;
        }
        ObjMeshLib.renderer().render(geometry, poseInterpolated(), poseStack, buffers, light, overlay,
                effectiveOptions(override));
    }

    /**
     * 只画一个分组（按 {@link net.objmeshlib.api.mesh.ObjMaterialGroup#name()} 匹配，重名取第一个）。
     *
     * <p>护甲/挂点通路必需：身体每个部件（头、胸、双臂…）要在不同的骨骼坐标系下各画一部分几何，
     * 而 {@link #render} 一次画完整模，无法按部件拆。分组不存在时静默跳过。
     *
     * @return 是否真的提交了三角形（名字没命中时返回 false，便于调试面板提示）
     */
    public boolean renderGroup(
            String groupName,
            PoseStack poseStack,
            MultiBufferSource buffers,
            int light,
            int overlay,
            @Nullable ObjRenderOptions override
    ) {
        ObjGeometry geometry = geometry();
        if (geometry == null) {
            return false;
        }
        java.util.List<net.objmeshlib.api.mesh.ObjMaterialGroup> groups = geometry.groups();
        boolean found = false;
        for (int i = 0, n = groups.size(); i < n; i++) {
            if (groups.get(i).name().equals(groupName)) {
                renderGroupAt(geometry, i, poseStack, buffers, light, overlay, override);
                found = true;
                // 不 break：同一个名字可能因为换材质被拆成多个分组
            }
        }
        return found;
    }

    /** 同 {@link #renderGroup(String, PoseStack, MultiBufferSource, int, int, ObjRenderOptions)}，按下标指定。 */
    public boolean renderGroup(
            int groupIndex,
            PoseStack poseStack,
            MultiBufferSource buffers,
            int light,
            int overlay,
            @Nullable ObjRenderOptions override
    ) {
        ObjGeometry geometry = geometry();
        if (geometry == null || groupIndex < 0 || groupIndex >= geometry.groups().size()) {
            return false;
        }
        renderGroupAt(geometry, groupIndex, poseStack, buffers, light, overlay, override);
        return true;
    }

    private void renderGroupAt(
            ObjGeometry geometry,
            int groupIndex,
            PoseStack poseStack,
            MultiBufferSource buffers,
            int light,
            int overlay,
            @Nullable ObjRenderOptions override
    ) {
        ObjRenderOptions base = override == null ? this.options : override;
        ObjMeshLib.renderer().renderGroup(geometry, groupIndex, poseInterpolated(), poseStack, buffers, light,
                overlay, base.withDebugTransform(debugTransformOrNull()));
    }

    /** 分组数量（挂点编辑器列候选用）。 */
    public int groupCount() {
        ObjGeometry geometry = geometry();
        return geometry == null ? 0 : geometry.groups().size();
    }

    /** 第 {@code index} 个分组的名字（bbmodel 里 = cube 名）；越界返回空串。 */
    public String groupName(int index) {
        ObjGeometry geometry = geometry();
        if (geometry == null || index < 0 || index >= geometry.groups().size()) {
            return "";
        }
        return geometry.groups().get(index).name();
    }

    /**
     * 第 {@code index} 个分组所绑的骨骼名（bbmodel 里 = 大纲的 cube group 名）；
     * 无骨骼 / 越界返回空串。挂点通常想按骨骼为键，所以候选列表靠它去重。
     */
    public String boneNameOf(int index) {
        ObjGeometry geometry = geometry();
        if (geometry == null || index < 0 || index >= geometry.groups().size()) {
            return "";
        }
        String bone = geometry.groups().get(index).boneName();
        return bone == null ? "" : bone;
    }

    /** 便捷重载：先推进动画再画，适合「每个 tick 更新一次 + 每帧渲染」的常规做法。 */
    public void tickAndRender(
            float deltaSeconds,
            PoseStack poseStack,
            MultiBufferSource buffers,
            int light,
            int overlay
    ) {
        update(deltaSeconds);
        render(poseStack, buffers, light, overlay);
    }

    /**
     * 走完整的物品链：display 变换 → 居中 → 动画 → 提交。
     *
     * <p>只适用于「自己接管渲染时机」。在 {@code renderByItem} 内部要用
     * {@link #renderAsItemInItemRenderer}，否则会重复叠加相机变换。
     *
     * @param stack  当前物品栈，用于从原版 {@code ItemRenderer} 反查 display 变换
     * @param owner  持物者，可为 {@code null}
     */
    public void renderAsItem(
            net.minecraft.world.item.ItemStack stack,
            net.minecraft.world.item.ItemDisplayContext ctx,
            @Nullable net.minecraft.world.entity.LivingEntity owner,
            PoseStack poseStack,
            MultiBufferSource buffers,
            int light,
            int overlay
    ) {
        renderAsItem(stack, ctx, owner, poseStack, buffers, light, overlay, null);
    }

    public void renderAsItem(
            net.minecraft.world.item.ItemStack stack,
            net.minecraft.world.item.ItemDisplayContext ctx,
            @Nullable net.minecraft.world.entity.LivingEntity owner,
            PoseStack poseStack,
            MultiBufferSource buffers,
            int light,
            int overlay,
            @Nullable ObjRenderOptions override
    ) {
        ObjGeometry geometry = geometry();
        if (geometry == null || geometry.vertexCount() == 0) {
            return;
        }
        ObjItemRenderHelper.Context context = ObjMeshLib.itemHelper().contextFor(stack, ctx, owner);
        ObjMeshLib.itemHelper().renderItem(geometry, poseInterpolated(), context, ctx, poseStack, buffers,
                light, overlay, effectiveOptions(override));
    }

    /**
     * 在 {@code BlockEntityWithoutLevelRenderer#renderByItem} 内部使用：
     * 原版已经应用过相机/display 变换与 {@code -0.5} 位移，这里只叠加动画与调试变换。
     */
    public void renderAsItemInItemRenderer(
            PoseStack poseStack,
            MultiBufferSource buffers,
            int light,
            int overlay
    ) {
        render(poseStack, buffers, light, overlay, null);
    }
}
