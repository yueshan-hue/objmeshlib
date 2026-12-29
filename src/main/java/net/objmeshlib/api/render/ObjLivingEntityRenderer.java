package net.objmeshlib.api.render;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.math.Axis;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.entity.EntityRendererProvider;
import net.minecraft.client.renderer.entity.LivingEntityRenderer;
import net.minecraft.core.Direction;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Pose;
import net.objmeshlib.api.ObjInstance;
import net.objmeshlib.api.ObjMeshLib;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.api.distmarker.OnlyIn;
import org.jetbrains.annotations.Nullable;
import org.joml.Matrix4f;

import java.util.Objects;
import java.util.WeakHashMap;

/**
 * {@code LivingEntity} 渲染桥：一份 {@link ObjInstance} 跟一只实体，矩阵链照 GeckoLib
 * {@code GeoEntityRenderer} 逐项复刻（无头对撞已定案，见 {@link ModelSpace}）。
 *
 * <p>继承的是 {@link EntityRenderer} 而不是 {@code LivingEntityRenderer}：后者绑死了
 * {@code M extends EntityModel<T>}，而本库不产出原版 {@code Model}。代价与收益都已核实
 * （{@code docs/ROADMAP.md} §1.1，取自 21.1 真实源码）：
 * <ul>
 *     <li>阴影不用自己画——{@code EntityRenderDispatcher} 只读 {@code getShadowRadius(entity)}
 *         与 {@code shadowStrength}，与基类无关；</li>
 *     <li>命名牌 / 牵绳靠末尾那一次 {@code super.render(...)} 白拿（含 Neo 的
 *         {@code RenderNameTagEvent}）；</li>
 *     <li><b>但 {@code RenderLivingEvent.Pre/Post} 不会触发</b>——它只在
 *         {@code LivingEntityRenderer#render} 里 post。需要等价时机请用本类的
 *         {@link #beforeModel} / {@link #afterModel}。</li>
 * </ul>
 *
 * <h2>矩阵链（与 GeckoLib 的对应关系）</h2>
 * <pre>{@code
 * pushPose
 *   scaleForRender          <- GL 的 scaleWidth / scaleHeight（preRender）
 *   scale(getScale())       <- GL 的 nativeScale
 *   applyRotations          <- GL 同名方法，逐项：抖动 / Ry(180-bodyYaw) / 死亡 Rz / 自旋 / 睡床 / 倒立
 *   translate(0, 0.01, 0)   <- GL 同名偏移
 *   modelSpace.apply()      <- GL 烘焙期那次 X 镜像，本库改到运行时补
 *   inst.render(...)        <- 本库：调用方 PoseStack · 骨骼矩阵 · 顶点
 * popPose
 * super.render(...)         <- 名牌 / 牵绳
 * }</pre>
 *
 * <p>原版 {@code LivingEntityRenderer} 在同一位置还多了 {@code scale(-1,-1,1)} 与
 * {@code translate(0,-1.501,0)}，那是「原版模型 Z 朝前、脚不在原点」的补偿；
 * BB / geo 空间两点都不成立，照搬会把模型翻过来，故一律不做（GL 同样不做）。
 *
 * <h2>动画时钟</h2>
 * 用 {@code tickCount + partialTick} 的帧间差推进（{@link #advance}）。姿态本身就是这一帧的
 * 精确值，因此不需要原版那种帧间插值（{@code setInterpolation} 保持默认 1）。同一帧被重复
 * 渲染（发光描边第二趟）时差值 ≤ 0，直接跳过推进，动画不会因此加速。
 *
 * <h2>用法</h2>
 * <pre>{@code
 * // 客户端 mod 总线的 EntityRenderersEvent.RegisterRenderers 里
 * event.registerEntityRenderer(MyEntities.COFFIN.get(),
 *         env -> new ObjLivingEntityRenderer<MyMob>(env, COFFIN_GEO, COFFIN_ANIM)
 *                 .withTexture(COFFIN_TEX)
 *                 .withShadowRadius(0.5F));
 * }</pre>
 *
 * <p>构造期会自动 {@code ObjMeshLib.register(mesh)} / {@code registerAnimation(anim, mesh)}；
 * 这两个入口都是幂等的（底层是 {@code Map.put} / {@code Set.add}），不必再在 mod 初始化里手写一遍。
 */
@OnlyIn(Dist.CLIENT)
public class ObjLivingEntityRenderer<T extends LivingEntity> extends EntityRenderer<T> {

    /**
     * 网格所处的模型空间，决定渲染桥要不要在骨骼矩阵之前补一次 X 镜像。
     *
     * <p>这是 1.4.0 §1.2 的定案结果，由 {@code .ref/probe/BoneSpaceProbe.java} 拿
     * GeckoLib 4.9.3 真实 jar 无头对撞得出，不是按文档推的：同一份 geo 文件，
     * GeckoLib 烘焙出的顶点 {@code v_gl} 与本库解析出的顶点 {@code v_ours} 满足
     * {@code v_gl = MX · v_ours}，骨骼链满足 {@code C_gl = MX · C_ours · MX}，
     * 其中 {@code MX = diag(-1, 1, 1)}（48 种候选镜像里唯一命中，最差误差 0.00000）。
     * 于是 {@code C_gl · v_gl = MX · C_ours · v_ours}——桥只需要在调用方的 PoseStack 上、
     * 骨骼矩阵<b>之前</b>插一个常量 {@code MX}，骨骼链与顶点本身都不用改。
     *
     * <p>{@code .bbmodel} 走的是另一条导出通路，网格本身就停在 Blockbench 预览空间，
     * 不需要（也不能）再补这一次镜像，否则整只怪会转 180°。
     */
    public enum ModelSpace {
        /** {@code .geo.json} / GeckoLib 等价空间：补一次 {@code diag(-1,1,1)}。默认。 */
        GEO_EQUIVALENT {
            @Override
            public void apply(PoseStack poseStack) {
                poseStack.scale(-1.0F, 1.0F, 1.0F);
            }
        },
        /** Blockbench 工程（{@code .bbmodel}）预览空间：什么都不加。 */
        BLOCKBENCH_PROJECT {
            @Override
            public void apply(PoseStack poseStack) {
            }
        };

        /** 把该空间所需的镜像叠到当前 PoseStack 上（可能为空操作）。 */
        public abstract void apply(PoseStack poseStack);

        /** 该空间是否需要相对 geo 通路补镜像（外部自己做数学时用）。 */
        public boolean mirrored() {
            return this == GEO_EQUIVALENT;
        }
    }

    /**
     * 本帧走哪一档图层。做成枚举而不是直接给 {@code RenderType}，是为了能按值缓存选项
     * （{@code RenderType} 实例是否 memoize 取决于原版工厂，拿它当缓存键不可靠）。
     */
    public enum Layer {
        /** 交给材质自己的贴图与 alpha 决定（不覆盖 resolver）。 */
        MATERIAL,
        /** 正常不透明实体：{@code entityCutoutNoCull}。 */
        SOLID,
        /** 对客户端半透明（队伍隐身之类）：{@code itemEntityTranslucentCull}。 */
        TRANSLUCENT,
        /** 发光轮廓：{@code outline}。 */
        OUTLINE,
        /** 这一帧不提交模型。 */
        SKIP
    }

    /** 死亡倒地 / 睡床用的最大翻转角，与 GeckoLib 同为 90°。 */
    public static final float DEFAULT_DEATH_MAX_ROTATION = 90.0F;

    /** 睡床朝向 → 角度，与原版 {@code sleepDirectionToRotation}、GL 的 {@code getDirectionAngle} 同表。 */
    private static final float[] BED_ANGLE_BY_ORDINAL = new float[6];

    static {
        BED_ANGLE_BY_ORDINAL[Direction.SOUTH.ordinal()] = 90.0F;
        BED_ANGLE_BY_ORDINAL[Direction.WEST.ordinal()] = 0.0F;
        BED_ANGLE_BY_ORDINAL[Direction.NORTH.ordinal()] = 270.0F;
        BED_ANGLE_BY_ORDINAL[Direction.EAST.ordinal()] = 180.0F;
    }

    /** 约定名：{@link #useConventionalClips(boolean)} 按此顺序挑第一个存在的 clip。 */
    private static final String[] CLIP_DIE = {"die", "death", "dying"};
    private static final String[] CLIP_MOVE = {"walk", "run", "move", "walk_moving"};
    private static final String[] CLIP_IDLE = {"idle", "stand", "default"};

    private final ResourceLocation meshLocation;
    @Nullable
    private final ResourceLocation animationLocation;
    private final ModelSpace modelSpace;
    private final WeakHashMap<T, Bound> bounds = new WeakHashMap<>();

    /**
     * 最近一次提交前记录的调用方矩阵（已含缩放 / 旋转 / 抬升，但<b>不含</b> {@link ModelSpace} 的镜像）。
     *
     * <p>这个点刻意选在与 GeckoLib {@code GeoEntityRenderer#modelRenderTranslations} 完全相同的位置，
     * 两边可以直接按数值对：GL 的镜像烘进了顶点与骨骼，本库把同一次镜像留在这里显式施加，
     * 所以「本库这条矩阵 == GL 那条矩阵」才是矩阵链逐项复刻成立的证据。
     */
    @Nullable
    private Matrix4f lastModelMatrix;

    /**
     * {@link #lastModelMatrix} 叠上 {@link ModelSpace#apply(PoseStack)} 之后、提交顶点前的矩阵。
     *
     * <p>两者之比就是本空间实际施加的那次镜像：{@link ModelSpace#GEO_EQUIVALENT} 下为
     * {@code diag(-1,1,1)}，{@link ModelSpace#BLOCKBENCH_PROJECT} 下为单位阵。想验证
     * 「override 到另一空间」是否生效，读这一对就够了，不必去比像素。
     */
    @Nullable
    private Matrix4f lastRenderMatrix;

    @Nullable
    private ResourceLocation textureLocation;
    private float scaleWidth = 1.0F;
    private float scaleHeight = 1.0F;
    private float fadeSeconds = 0.25F;
    private boolean conventionalClips = true;

    /**
     * 每实体一份状态。{@code lastAge} 用来求帧增量；后三个字段是 {@link #optionsForLayer}
     * 的单项缓存（同一档图层 + 同一张贴图才复用同一份不可变选项）。
     */
    private static final class Bound {
        final ObjInstance instance;
        float lastAge = Float.NaN;
        @Nullable
        Layer layer;
        @Nullable
        ResourceLocation texture;
        @Nullable
        ObjRenderOptions options;

        Bound(ObjInstance instance) {
            this.instance = instance;
        }
    }

    public ObjLivingEntityRenderer(EntityRendererProvider.Context context, ResourceLocation mesh) {
        this(context, mesh, null, ModelSpace.GEO_EQUIVALENT);
    }

    public ObjLivingEntityRenderer(EntityRendererProvider.Context context, ResourceLocation mesh,
                                   @Nullable ResourceLocation animation) {
        this(context, mesh, animation, ModelSpace.GEO_EQUIVALENT);
    }

    /**
     * @param animation 骨骼动画 JSON；{@code null} 表示只用网格自带的内嵌动画（{@code .bbmodel}）
     * @param modelSpace 见 {@link ModelSpace}
     */
    public ObjLivingEntityRenderer(EntityRendererProvider.Context context, ResourceLocation mesh,
                                   @Nullable ResourceLocation animation, ModelSpace modelSpace) {
        super(context);
        this.meshLocation = mesh;
        this.animationLocation = animation;
        this.modelSpace = modelSpace == null ? ModelSpace.GEO_EQUIVALENT : modelSpace;
        ObjMeshLib.register(mesh);
        if (animation != null) {
            ObjMeshLib.registerAnimation(animation, mesh);
        }
    }

    // ------------------------------------------------------------------
    // 配置
    // ------------------------------------------------------------------

    /**
     * 实体贴图。给 {@code null} 表示不覆盖，交给材质自己的 {@code map_Kd}
     * （{@code .bbmodel} 通路通常不需要设）；非空时本桥会用它替换 resolver 的图层贴图，
     * 同时 {@link #getTextureLocation(LivingEntity)} 也返回它。
     */
    public final ObjLivingEntityRenderer<T> withTexture(@Nullable ResourceLocation texture) {
        this.textureLocation = texture;
        return this;
    }

    /** 阴影半径（原版 {@code EntityRenderDispatcher} 自己再乘实体缩放）。 */
    public final ObjLivingEntityRenderer<T> withShadowRadius(float radius) {
        this.shadowRadius = radius;
        return this;
    }

    /** 整体模型缩放，等价 GeckoLib 的 {@code withScale}；幼体之类的使用方在这里做。 */
    public final ObjLivingEntityRenderer<T> withScale(float width, float height) {
        this.scaleWidth = width;
        this.scaleHeight = height;
        return this;
    }

    /** 切换 clip 时的淡入秒数，0 即硬切。 */
    public final ObjLivingEntityRenderer<T> withFade(float seconds) {
        this.fadeSeconds = Math.max(0.0F, seconds);
        return this;
    }

    /**
     * 是否按约定名（{@code die} / {@code walk} / {@code idle}…）自动挑 clip。默认开。
     * 关掉后只播 {@link #defaultClip} 给的那一段，其余全靠 {@link #chooseAnimation} 决定。
     */
    public final ObjLivingEntityRenderer<T> useConventionalClips(boolean enabled) {
        this.conventionalClips = enabled;
        return this;
    }

    public ModelSpace modelSpace() {
        return this.modelSpace;
    }

    /** 最近一次渲染记录的模型矩阵；还没画过返回 {@code null}（取证 / 挂点算世界坐标用）。 */
    @Nullable
    public Matrix4f lastModelMatrix() {
        return this.lastModelMatrix;
    }

    /** 含 {@link ModelSpace} 镜像的最终模型矩阵；还没画过返回 {@code null}。 */
    @Nullable
    public Matrix4f lastRenderMatrix() {
        return this.lastRenderMatrix;
    }

    public ResourceLocation meshLocation() {
        return this.meshLocation;
    }

    @Nullable
    public ResourceLocation animationLocation() {
        return this.animationLocation;
    }

    /** 把本空间所需的镜像叠到调用方的 PoseStack 上（护甲 / 挂点一类的复用入口）。 */
    public final void applyModelSpace(PoseStack poseStack) {
        this.modelSpace.apply(poseStack);
    }

    // ------------------------------------------------------------------
    // 每实体实例
    // ------------------------------------------------------------------

    /**
     * 该实体的渲染实例（首次访问时创建并播上 {@link #defaultClip}）。
     * 渲染层（护甲、手持物贴到骨骼上）要用同一份姿态时就取这里。
     */
    public ObjInstance instanceFor(T entity) {
        return boundFor(entity).instance;
    }

    private Bound boundFor(T entity) {
        Bound bound = this.bounds.get(entity);
        if (bound == null) {
            ObjInstance instance = ObjMeshLib.instance(this.meshLocation, this.animationLocation);
            configureInstance(entity, instance);
            String clip = defaultClip(entity, instance);
            if (clip != null) {
                instance.play(clip);
            }
            bound = new Bound(instance);
            this.bounds.put(entity, bound);
        }
        return bound;
    }

    /** 丢弃全部每实体状态（换资源包、换实体模型后用）。 */
    public void clearInstances() {
        this.bounds.clear();
    }

    // ------------------------------------------------------------------
    // 钩子
    // ------------------------------------------------------------------

    /** 实例创建时的一次性配置：在这里 {@code useDebugConfig}、{@code setSpeed} 等。默认空。 */
    protected void configureInstance(T entity, ObjInstance instance) {
    }

    /** 初始 clip。默认取约定名里第一个存在的 {@code idle}，都没有则用第一个可用 clip。 */
    @Nullable
    protected String defaultClip(T entity, ObjInstance instance) {
        String idle = firstAvailable(instance, CLIP_IDLE);
        return idle != null ? idle : firstClipName(instance);
    }

    /**
     * 每帧决定该播哪段动画；返回 {@code null} 表示保持当前。
     *
     * <p>{@code netHeadYaw} / {@code headPitch} 已按原版口径取负（与 GL 的
     * {@code EntityModelData} 一致），可直接喂进骨骼关键帧。
     */
    @Nullable
    protected String chooseAnimation(T entity, ObjInstance instance, float ageInTicks, float limbSwing,
                                     float limbSwingAmount, float netHeadYaw, float headPitch, float partialTick) {
        if (!this.conventionalClips) {
            return null;
        }
        if (entity.deathTime > 0) {
            return firstAvailable(instance, CLIP_DIE);
        }
        return limbSwingAmount > 0.01F ? firstAvailable(instance, CLIP_MOVE) : firstAvailable(instance, CLIP_IDLE);
    }

    /**
     * 推进动画时钟。默认按帧增量 {@code update}；想要「脚步锁定」的使用方可改成
     * 直接 {@code instance.setTime(limbSwing * 周期)}。
     */
    protected void advance(T entity, ObjInstance instance, float deltaSeconds, float partialTick) {
        instance.update(deltaSeconds);
    }

    /** 实体是否可见（原版 {@code isInvisible}）。 */
    protected boolean isBodyVisible(T entity) {
        return !entity.isInvisible();
    }

    /** 受击白闪强度；默认不闪，需要时返回 0..1。 */
    protected float whiteOverlayProgress(T entity, float partialTick) {
        return 0.0F;
    }

    /** 冻结抖动，与原版 / GL 同为「完全结冰才抖」。 */
    protected boolean isShaking(T entity) {
        return entity.isFullyFrozen();
    }

    /** 死亡倒地角度上限。 */
    protected float deathMaxRotation(T entity) {
        return DEFAULT_DEATH_MAX_ROTATION;
    }

    /**
     * 本帧的图层档位。默认逐项对齐原版 {@code LivingEntityRenderer#getRenderType}：
     * 未设 {@link #withTexture} 时整段交给材质，否则按「队伍隐身 → 半透明 / 可见 → 实体层 /
     * 仅发光 → outline / 其余 → 不画」分派。
     */
    protected Layer layerFor(T entity, boolean bodyVisible, boolean invisibleToClient, boolean glowing) {
        if (this.textureLocation == null) {
            return bodyVisible || invisibleToClient || glowing ? Layer.MATERIAL : Layer.SKIP;
        }
        if (invisibleToClient) {
            return Layer.TRANSLUCENT;
        }
        if (bodyVisible) {
            return Layer.SOLID;
        }
        return glowing ? Layer.OUTLINE : Layer.SKIP;
    }

    /** {@code Layer} → {@code RenderType}；{@code null} 表示不覆盖材质推导的图层。 */
    @Nullable
    protected RenderType renderTypeFor(T entity, Layer layer, ResourceLocation texture) {
        return switch (layer) {
            case MATERIAL -> null;
            case SOLID -> RenderType.entityCutoutNoCull(texture, true);
            case TRANSLUCENT -> RenderType.itemEntityTranslucentCull(texture);
            case OUTLINE -> RenderType.outline(texture);
            case SKIP -> null;
        };
    }

    /** 模型提交之前；替代 {@code RenderLivingEvent.Pre}。 */
    protected void beforeModel(T entity, PoseStack poseStack, MultiBufferSource buffers, int packedLight,
                               int packedOverlay, float partialTick) {
    }

    /** 模型提交之后、{@code popPose} 之前；替代 {@code RenderLivingEvent.Post}。护甲层挂这里。 */
    protected void afterModel(T entity, PoseStack poseStack, MultiBufferSource buffers, int packedLight,
                              float partialTick, float ageInTicks) {
    }

    // ------------------------------------------------------------------
    // 渲染
    // ------------------------------------------------------------------

    @Override
    public void render(T entity, float entityYaw, float partialTick, PoseStack poseStack,
                       MultiBufferSource buffers, int packedLight) {
        Bound bound = boundFor(entity);
        ObjInstance instance = bound.instance;

        boolean bodyVisible = isBodyVisible(entity);
        boolean invisibleToClient = !bodyVisible && !entity.isInvisibleTo(Minecraft.getInstance().player);
        boolean glowing = Minecraft.getInstance().shouldEntityAppearGlowing(entity);
        ResourceLocation texture = getTextureLocation(entity);
        Layer layer = layerFor(entity, bodyVisible, invisibleToClient, glowing);
        ObjRenderOptions options = optionsForLayer(entity, bound, layer, texture);

        poseStack.pushPose();
        scaleForRender(entity, poseStack, partialTick);

        float nativeScale = entity.getScale();
        boolean sleeping = entity.hasPose(Pose.SLEEPING);
        boolean shouldSit = entity.isPassenger() && entity.getVehicle() != null && entity.getVehicle().shouldRiderSit();
        float bodyYaw = Mth.rotLerp(partialTick, entity.yBodyRotO, entity.yBodyRot);
        float headYaw = Mth.rotLerp(partialTick, entity.yHeadRotO, entity.yHeadRot);
        float netHeadYaw = headYaw - bodyYaw;
        if (shouldSit && entity.getVehicle() instanceof LivingEntity mount) {
            bodyYaw = Mth.rotLerp(partialTick, mount.yBodyRotO, mount.yBodyRot);
            netHeadYaw = headYaw - bodyYaw;
            float clamped = Mth.clamp(Mth.wrapDegrees(netHeadYaw), -85.0F, 85.0F);
            bodyYaw = headYaw - clamped;
            if (clamped * clamped > 2500.0F) {
                bodyYaw += clamped * 0.2F;
            }
            netHeadYaw = headYaw - bodyYaw;
        }
        float headPitch = Mth.lerp(partialTick, entity.xRotO, entity.getXRot());
        if (LivingEntityRenderer.isEntityUpsideDown(entity)) {
            headPitch *= -1.0F;
            netHeadYaw *= -1.0F;
        }
        // 原版与 GL 都在 scale 之前挪这一格：床的枕位与实体脚原点不重合
        if (sleeping) {
            Direction bed = entity.getBedOrientation();
            if (bed != null) {
                float eyeOffset = entity.getEyeHeight(Pose.STANDING) - 0.1F;
                poseStack.translate(-bed.getStepX() * eyeOffset, 0.0F, -bed.getStepZ() * eyeOffset);
            }
        }

        poseStack.scale(nativeScale, nativeScale, nativeScale);
        float ageInTicks = entity.tickCount + partialTick;
        applyRotations(entity, poseStack, ageInTicks, bodyYaw, partialTick, nativeScale);

        float limbSwing = 0.0F;
        float limbSwingAmount = 0.0F;
        if (!shouldSit && entity.isAlive()) {
            limbSwing = entity.walkAnimation.position(partialTick);
            limbSwingAmount = Math.min(entity.walkAnimation.speed(partialTick), 1.0F);
            if (entity.isBaby()) {
                limbSwing *= 3.0F;
            }
        }

        advance(entity, instance, frameDelta(bound, ageInTicks), partialTick);
        String pick = chooseAnimation(entity, instance, ageInTicks, limbSwing, limbSwingAmount,
                -netHeadYaw, -headPitch, partialTick);
        if (pick != null && !pick.equals(instance.currentClip())) {
            instance.play(pick, this.fadeSeconds);
        }
        bound.lastAge = ageInTicks;

        poseStack.translate(0.0F, 0.01F, 0.0F);
        this.lastModelMatrix = new Matrix4f(poseStack.last().pose());
        this.modelSpace.apply(poseStack);
        this.lastRenderMatrix = new Matrix4f(poseStack.last().pose());
        int overlay = LivingEntityRenderer.getOverlayCoords(entity, whiteOverlayProgress(entity, partialTick));
        beforeModel(entity, poseStack, buffers, packedLight, overlay, partialTick);
        if (layer != Layer.SKIP) {
            instance.render(poseStack, buffers, packedLight, overlay, options);
        }
        if (!entity.isSpectator()) {
            afterModel(entity, poseStack, buffers, packedLight, partialTick, ageInTicks);
        }
        poseStack.popPose();
        super.render(entity, entityYaw, partialTick, poseStack, buffers, packedLight);
    }

    /** {@code nativeScale} 之前的整体缩放，默认套用 {@link #withScale}。 */
    protected void scaleForRender(T entity, PoseStack poseStack, float partialTick) {
        if (this.scaleWidth != 1.0F || this.scaleHeight != 1.0F) {
            poseStack.scale(this.scaleWidth, this.scaleHeight, this.scaleWidth);
        }
    }

    /**
     * 逐项复刻 GeckoLib {@code GeoEntityRenderer#applyRotations}（4.9.3 反编译核对）。
     * 分支互斥：死亡翻转 &gt; 自旋攻击 &gt; 睡床 &gt; 倒立（Dinnerbone）。
     *
     * <p>注意 {@code Ry(180 - bodyYaw)} 只在<b>非睡床</b>时施加，睡床另有三段式角度；
     * 倒立分支的位移要除以 {@code nativeScale}，因为它发生在缩放之后。
     */
    protected void applyRotations(T entity, PoseStack poseStack, float ageInTicks, float rotationYaw,
                                  float partialTick, float nativeScale) {
        float yaw = rotationYaw;
        if (isShaking(entity)) {
            yaw += (float) (Math.cos(entity.tickCount * 3.25D) * Math.PI * 0.4F);
        }
        if (!entity.hasPose(Pose.SLEEPING)) {
            poseStack.mulPose(Axis.YP.rotationDegrees(180.0F - yaw));
        }
        if (entity.deathTime > 0) {
            float progress = ((float) entity.deathTime + partialTick - 1.0F) / 20.0F * 1.6F;
            poseStack.mulPose(Axis.ZP.rotationDegrees(Math.min(Mth.sqrt(progress), 1.0F) * deathMaxRotation(entity)));
        } else if (entity.isAutoSpinAttack()) {
            poseStack.mulPose(Axis.XP.rotationDegrees(-90.0F - entity.getXRot()));
            poseStack.mulPose(Axis.YP.rotationDegrees(((float) entity.tickCount + partialTick) * -75.0F));
        } else if (entity.hasPose(Pose.SLEEPING)) {
            Direction bed = entity.getBedOrientation();
            poseStack.mulPose(Axis.YP.rotationDegrees(bed != null ? BED_ANGLE_BY_ORDINAL[bed.ordinal()] : yaw));
            poseStack.mulPose(Axis.ZP.rotationDegrees(deathMaxRotation(entity)));
            poseStack.mulPose(Axis.YP.rotationDegrees(270.0F));
        } else if (LivingEntityRenderer.isEntityUpsideDown(entity)) {
            poseStack.translate(0.0F, (entity.getBbHeight() + 0.1F) / nativeScale, 0.0F);
            poseStack.mulPose(Axis.ZP.rotationDegrees(180.0F));
        }
    }

    @Override
    public ResourceLocation getTextureLocation(T entity) {
        return this.textureLocation == null ? ObjRenderTypes.WHITE_TEXTURE : this.textureLocation;
    }

    // ------------------------------------------------------------------
    // 内部
    // ------------------------------------------------------------------

    /**
     * 图层 → 生效选项。{@link #renderTypeFor} 返回 {@code null} 时沿用实例自身选项，
     * 否则整模统一换成那一档（实体侧本来就一张贴图一个图层，材质差异留给光照与顶点色）。
     */
    private ObjRenderOptions optionsForLayer(T entity, Bound bound, Layer layer, ResourceLocation texture) {
        if (bound.options != null && bound.layer == layer && Objects.equals(bound.texture, texture)) {
            return bound.options;
        }
        RenderType resolved = renderTypeFor(entity, layer, texture);
        ObjRenderOptions next = resolved == null
                ? bound.instance.options()
                : bound.instance.options().toBuilder().renderTypeResolver(material -> resolved).build();
        bound.layer = layer;
        bound.texture = texture;
        bound.options = next;
        return next;
    }

    /**
     * 帧增量（秒）。首帧记 0，之后钳到 {@code [0, 0.5]}：负值 / 零是同帧重绘，
     * 超大值意味着换世界或存档跳变，一律当作 0 处理，免得动画瞬移。
     */
    private static float frameDelta(Bound bound, float ageInTicks) {
        if (Float.isNaN(bound.lastAge)) {
            return 0.0F;
        }
        float delta = ageInTicks - bound.lastAge;
        return delta <= 0.0F ? 0.0F : Math.min(delta * 0.05F, 0.5F);
    }

    @Nullable
    private static String firstAvailable(ObjInstance instance, String[] candidates) {
        java.util.Set<String> names = instance.clipNames();
        for (String candidate : candidates) {
            if (names.contains(candidate)) {
                return candidate;
            }
        }
        return null;
    }

    @Nullable
    private static String firstClipName(ObjInstance instance) {
        java.util.Set<String> names = instance.clipNames();
        return names.isEmpty() ? null : names.iterator().next();
    }
}
