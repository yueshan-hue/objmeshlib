package net.objmeshlib.api.render;

import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.block.model.ItemTransform;
import net.minecraft.client.renderer.block.model.ItemTransforms;
import net.minecraft.client.renderer.entity.ItemRenderer;
import net.minecraft.client.resources.model.BakedModel;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.objmeshlib.api.anim.SkeletonPose;
import net.objmeshlib.api.mesh.ObjGeometry;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.api.distmarker.OnlyIn;
import org.jetbrains.annotations.Nullable;
import org.joml.Matrix4f;

/**
 * 物品渲染辅助（需求 4）：把原版 item 的 display 变换（{@code firstperson_righthand} 等）
 * 与本库的骨骼动画矩阵拼到同一条变换链上，交给 {@link ObjMeshRenderer} 提交。
 *
 * <h2>最终变换链</h2>
 * <pre>
 * 调用方 PoseStack（世界 / GUI 矩阵）
 *   → display 变换          ← 本类负责
 *   → -0.5 居中             ← 本类负责，与原版 ItemRenderer 一致
 *   → 调试变换              ← ObjRenderOptions.debugTransform
 *   → 骨骼模型矩阵          ← ObjMeshRenderer 按分组取
 *   → 顶点
 * </pre>
 *
 * <h2>陷阱：在 {@code renderByItem} 里不要重复叠加 display 变换</h2>
 * 原版 {@code ItemRenderer.render} 的分派顺序是
 * 「{@code handleCameraTransforms} 应用相机/display 变换 → {@code translate(-0.5)} → 才调
 * {@code renderByItem}」，所以进入 {@code renderByItem} 时 PoseStack <b>已经</b>带上了
 * {@code firstperson_righthand} 等变换。再叠加一次会让模型整体飞掉。
 * 因此本类提供两种入口：
 * <ul>
 *     <li>{@link #renderItem} —— 自己接管渲染时机时用（完整链，含 display + 居中）。</li>
 *     <li>{@link #renderAnimated} —— 在 {@code renderByItem} 内部用（只叠动画与调试变换）。
 *         {@link ObjItemBlockEntityRenderer} 走的就是这一条。</li>
 * </ul>
 *
 * <h2>为什么默认还要减 0.5</h2>
 * 原版 {@code ItemRenderer.render} 在 {@code handleCameraTransforms} 之后固定做
 * {@code translate(-0.5, -0.5, -0.5)}，因为方块模型的顶点落在 {@code [0,1]³}。
 * OBJ 顶点通常已按模型原点建模，若源模型本身就是居中坐标，可用
 * {@link Context#withoutCentering()} 关掉这一步。
 *
 * <p>本类不注册任何渲染钩子：使用方要么在 {@code IClientItemExtensions#getCustomRenderer()}
 * 返回的 {@code BlockEntityWithoutLevelRenderer#renderByItem} 里调用它（见
 * {@link ObjItemBlockEntityRenderer}），要么自己接管渲染时机。
 */
@OnlyIn(Dist.CLIENT)
public final class ObjItemRenderHelper {
    public static final ObjItemRenderHelper INSTANCE = new ObjItemRenderHelper();

    /** 复用同一个 PoseStack 来把 display 变换展平成矩阵，避免每次 new。 */
    private static final ThreadLocal<PoseStack> FLATTEN_STACK = ThreadLocal.withInitial(PoseStack::new);

    private final ObjMeshRenderer renderer;

    private ObjItemRenderHelper() {
        this(ObjMeshRenderer.INSTANCE);
    }

    public ObjItemRenderHelper(ObjMeshRenderer renderer) {
        this.renderer = renderer;
    }

    /**
     * 一次物品渲染所需的上下文（不可变）。
     *
     * @param transforms    要叠加的 display 变换，{@code null} 视作 {@link ItemTransforms#NO_TRANSFORMS}
     * @param leftHanded    左手镜像；一般由 {@code ctx} 推导，见 {@link #isLeftHanded}
     * @param applyDisplay  是否由本库叠加 display 变换。在 {@code renderByItem} 里必须为 {@code false}
     * @param centering     是否额外做 {@code -0.5} 居中（仅在 {@code applyDisplay} 为真时生效）
     * @param seed          取模型用的随机种子（用 {@code ItemStack#getRepairCost()} 之外的稳定值即可）
     */
    public record Context(
            @Nullable ItemTransforms transforms,
            boolean leftHanded,
            boolean applyDisplay,
            boolean centering,
            int seed
    ) {
        public static Context of(@Nullable ItemTransforms transforms, ItemDisplayContext ctx) {
            return new Context(transforms, isLeftHanded(ctx), true, true, 0);
        }

        /**
         * 已经在 {@code ItemRenderer} 的变换链里（典型：{@code renderByItem} 内部）：
         * 只叠骨骼动画与调试变换，不碰 display 与居中。
         */
        public static Context alreadyTransformed(ItemDisplayContext ctx, @Nullable ItemTransforms transforms) {
            return new Context(transforms, isLeftHanded(ctx), false, false, 0);
        }

        /** 模型本身已经居中（OBJ 常见）时用它。 */
        public Context withoutCentering() {
            return new Context(this.transforms, this.leftHanded, this.applyDisplay, false, this.seed);
        }

        /** 只跳过 display 变换，但仍保留居中（自己已经乘过 display 矩阵的情形）。 */
        public Context withoutDisplayTransform() {
            return new Context(this.transforms, this.leftHanded, false, this.centering, this.seed);
        }

        public Context withSeed(int seed) {
            return new Context(this.transforms, this.leftHanded, this.applyDisplay, this.centering, seed);
        }

        public ItemTransforms transformsOrEmpty() {
            return this.transforms == null ? ItemTransforms.NO_TRANSFORMS : this.transforms;
        }
    }

    /** {@code ctx} 是否左手（原版靠这个决定 x 取反与 y/z 旋转取反）。 */
    public static boolean isLeftHanded(ItemDisplayContext ctx) {
        return ctx == ItemDisplayContext.THIRD_PERSON_LEFT_HAND || ctx == ItemDisplayContext.FIRST_PERSON_LEFT_HAND;
    }

    // ------------------------------------------------------------------
    // display 变换
    // ------------------------------------------------------------------

    /** 直接走原版 {@link ItemTransform#apply}，因此 NeoForge 追加的 {@code right_hand_rotation} 也生效。 */
    public void applyDisplayTransform(
            PoseStack poseStack,
            @Nullable ItemTransforms transforms,
            ItemDisplayContext ctx,
            boolean leftHanded
    ) {
        ItemTransforms source = transforms == null ? ItemTransforms.NO_TRANSFORMS : transforms;
        source.getTransform(ctx).apply(leftHanded, poseStack);
    }

    /** 只叠加单个 {@link ItemTransform}（外部想精确指定 {@code firstperson_righthand} 而不走 ctx 查找时用）。 */
    public void applyTransform(PoseStack poseStack, @Nullable ItemTransform transform, boolean leftHanded) {
        if (transform != null) {
            transform.apply(leftHanded, poseStack);
        }
    }

    /** 原版物品渲染里把模型拉回原点的 {@code -0.5} 平移。 */
    public void applyCentering(PoseStack poseStack) {
        poseStack.translate(-0.5F, -0.5F, -0.5F);
    }

    /**
     * 把 display 变换摊平成矩阵写入 {@code dest}。
     *
     * <p>用途：外部已经有自己的矩阵链（例如想把 display 烘进 VBO 路径的 modelView），
     * 不想再动 {@link PoseStack}。内部就是拿一个临时 PoseStack 跑一遍 {@link ItemTransform#apply}，
     * 因此语义与原版完全一致。
     */
    public Matrix4f displayMatrix(@Nullable ItemTransforms transforms, ItemDisplayContext ctx, boolean leftHanded, Matrix4f dest) {
        PoseStack stack = FLATTEN_STACK.get();
        stack.setIdentity();
        applyDisplayTransform(stack, transforms, ctx, leftHanded);
        Matrix4f out = dest == null ? new Matrix4f() : dest;
        return out.set(stack.last().pose());
    }

    // ------------------------------------------------------------------
    // 从 ItemStack 解析 display 变换
    // ------------------------------------------------------------------

    /**
     * 取某个 {@link ItemStack} 在当前 {@code ctx} 下应当使用的 {@link ItemTransforms}。
     *
     * <p>走的是原版 {@link ItemRenderer#getModel} —— 因此模组通过 {@code IClientItemExtensions}
     * 覆写 {@code getModelTransform} 的结果也会被尊重。渲染线程外（如构建线程）返回 null。
     */
    @Nullable
    @SuppressWarnings("deprecation")
    public ItemTransforms resolveTransforms(ItemStack stack, ItemDisplayContext ctx, @Nullable Level level, @Nullable LivingEntity entity, int seed) {
        if (level == null) {
            level = Minecraft.getInstance().level;
        }
        ItemRenderer itemRenderer = minecraftItemRenderer();
        if (itemRenderer == null) {
            return null;
        }
        try {
            BakedModel model = itemRenderer.getModel(stack, level, entity, seed);
            // 1.21.1 上这是唯一可用入口：原版把 getTransforms() 标了 deprecation并指向
            // applyTransform(ctx, poseStack, leftHanded)，但那个默认方法要到更新版本才存，
            // 本库需要拿 ItemTransforms 本身去算矩阵，不能只“应用”到栈上。
            return model.getTransforms();
        } catch (RuntimeException e) {
            // 模型尚未就绪（启动早期 / 资源包切换瞬间）不应炸掉整帧
            return null;
        }
    }

    /** {@link #resolveTransforms} 的常用重载，附带 {@link Context} 组装（完整链，自己接管渲染时用）。 */
    public Context contextFor(ItemStack stack, ItemDisplayContext ctx, @Nullable LivingEntity entity) {
        int seed = stack.isEmpty() ? 0 : Long.hashCode(stack.getDamageValue() * 31L + ctx.ordinal());
        ItemTransforms transforms = resolveTransforms(stack, ctx, null, entity, seed);
        return new Context(transforms, isLeftHanded(ctx), true, true, seed);
    }

    /** 在 {@code renderByItem} 里用的上下文：只记录左手信息，不再叠加 display / 居中。 */
    public Context contextInsideItemRenderer(ItemStack stack, ItemDisplayContext ctx, @Nullable LivingEntity entity) {
        int seed = stack.isEmpty() ? 0 : Long.hashCode(stack.getDamageValue() * 31L + ctx.ordinal());
        ItemTransforms transforms = resolveTransforms(stack, ctx, null, entity, seed);
        return new Context(transforms, isLeftHanded(ctx), false, false, seed);
    }

    @Nullable
    private static ItemRenderer minecraftItemRenderer() {
        Minecraft mc = Minecraft.getInstance();
        return mc == null ? null : mc.getItemRenderer();
    }

    // ------------------------------------------------------------------
    // 一步式渲染
    // ------------------------------------------------------------------

    /**
     * 完整画一次物品模型：display 变换（受 {@link Context#applyDisplay()} 控制）
     * → 居中 → 调试变换 → 骨骼动画 → 顶点提交。
     *
     * @param pose 动画姿态；{@code null} 表示静态模型
     */
    public void renderItem(
            ObjGeometry geometry,
            @Nullable SkeletonPose pose,
            Context context,
            ItemDisplayContext ctx,
            PoseStack poseStack,
            MultiBufferSource buffers,
            int light,
            int overlay,
            ObjRenderOptions options
    ) {
        poseStack.pushPose();
        if (context.applyDisplay()) {
            applyDisplayTransform(poseStack, context.transformsOrEmpty(), ctx, context.leftHanded());
            if (context.centering()) {
                applyCentering(poseStack);
            }
        }
        this.renderer.render(geometry, pose, poseStack, buffers, light, overlay, options);
        poseStack.popPose();
    }

    /**
     * 只叠加「调试变换 + 骨骼动画」，不动 display 变换与居中。
     *
     * <p>在 {@code BlockEntityWithoutLevelRenderer#renderByItem} 里必须用这个入口，
     * 因为原版 {@code ItemRenderer} 已经应用过相机变换与 {@code -0.5} 位移。
     */
    public void renderAnimated(
            ObjGeometry geometry,
            @Nullable SkeletonPose pose,
            PoseStack poseStack,
            MultiBufferSource buffers,
            int light,
            int overlay,
            ObjRenderOptions options
    ) {
        this.renderer.render(geometry, pose, poseStack, buffers, light, overlay, options);
    }

    /** 用默认渲染选项 + 从 ItemStack 现取 display 变换的便捷重载。 */
    public void renderItem(
            ObjGeometry geometry,
            @Nullable SkeletonPose pose,
            ItemStack stack,
            ItemDisplayContext ctx,
            @Nullable LivingEntity entity,
            PoseStack poseStack,
            MultiBufferSource buffers,
            int light,
            int overlay
    ) {
        renderItem(geometry, pose, contextFor(stack, ctx, entity), ctx, poseStack, buffers, light, overlay, ObjRenderOptions.DEFAULT);
    }

    /** 静态模型（无动画）版本。 */
    public void renderStaticItem(
            ObjGeometry geometry,
            Context context,
            ItemDisplayContext ctx,
            PoseStack poseStack,
            MultiBufferSource buffers,
            int light,
            int overlay,
            ObjRenderOptions options
    ) {
        renderItem(geometry, null, context, ctx, poseStack, buffers, light, overlay, options);
    }
}
