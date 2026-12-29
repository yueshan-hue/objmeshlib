package net.objmeshlib.api.render;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.ShaderInstance;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.FastColor;
import net.objmeshlib.api.anim.Skeleton;
import net.objmeshlib.api.anim.SkeletonPose;
import net.objmeshlib.api.debug.IDebugTransform;
import net.objmeshlib.api.mesh.ObjGeometry;
import net.objmeshlib.api.mesh.ObjMaterial;
import net.objmeshlib.api.mesh.ObjMaterialGroup;
import net.objmeshlib.api.mesh.SkinWeights;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.api.distmarker.OnlyIn;
import org.jetbrains.annotations.Nullable;
import org.joml.Matrix3f;
import org.joml.Matrix4f;
import org.joml.Vector3f;

import java.util.List;

/**
 * 网格渲染器（需求 4 的底层部分）：把 {@link ObjGeometry} + {@link SkeletonPose} 画进
 * 任意 {@link MultiBufferSource}，遵循 NeoForge 1.21.1 的「PoseStack + RenderType + VertexConsumer」管线。
 *
 * <h2>两条提交路径</h2>
 * <ol>
 *     <li><b>CPU 路径（默认）</b>：每帧把顶点乘上当前矩阵后写进 {@link VertexConsumer}。
 *         动态光照、整体 tint、透明度、每帧改姿态全都生效，且完全参与原版批次排序。</li>
 *     <li><b>VBO 路径</b>：网格已常驻显存时，只做一次 {@code glDrawElements} + 换模型矩阵。
 *         代价是顶点色 / 光照 / overlay 已在装箱时烘进显存，因此只有当本次渲染恰好是
 *         「全亮 + 无 tint + 无 overlay + 采用材质色」时才会启用（见 {@link #canUseGpu}）。
 *         需要动态光照或整模染色时会自动退回 CPU 路径。</li>
 * </ol>
 *
 * <h2>退化四边形</h2>
 * 原版 {@code ENTITY_*} 图层的顶点模式是 {@code QUADS}，索引由「每 4 个顶点一组」隐式生成。
 * 因此两条路径都必须把每个三角形写成 {@code (a, b, c, c)}：第二块三角形 (c, a, c) 面积为零。
 * 少写第四个顶点会让整批索引错位，表现为模型随机缺面。
 *
 * <h2>变换顺序</h2>
 * {@code 调用方 PoseStack（display 变换） → 调试变换 → 骨骼模型矩阵 → 顶点}。
 * 未绑定骨骼（{@link ObjMaterialGroup#boneName()} 为 null 或骨架里查不到）的分组
 * 使用 {@link SkeletonPose#rootMatrix} —— 这样根骨骼的位移能带动整个模型，
 * 而没有动画时根矩阵恰好是单位阵。
 *
 * <p>本类无实例状态（暂存矩阵走 {@link ThreadLocal}），可直接用 {@link #INSTANCE}。
 */
@OnlyIn(Dist.CLIENT)
public final class ObjMeshRenderer {
    /** 全亮光照（block 15 + sky 15），与 VBO 装箱时烘入的值一致。 */
    public static final int FULL_BRIGHT_LIGHT = 0x00F000F0;

    /** 单例；本库不要求使用方自己 new。 */
    public static final ObjMeshRenderer INSTANCE = new ObjMeshRenderer();

    /**
     * 显存句柄提供者。由内部实现（{@code MeshManagerImpl}）在构造时
     * {@link #installGpuBuffers} 注册，使本 API 类不必直接依赖 {@code internal} 包。
     */
    @OnlyIn(Dist.CLIENT)
    public interface GpuBuffers {
        /** 该网格是否已有可用的显存对象（没有则直接走 CPU）。 */
        boolean has(ResourceLocation source);

        /** 已装箱但尚未上传时，在渲染线程补一次上传。 */
        void ensureUploaded(ResourceLocation source);

        /**
         * 画一个分组，保持调用方当前的 {@code RenderType} GL 状态。
         *
         * @return false 表示显存对象不存在或已失效，渲染器会自动改走 CPU 路径
         */
        boolean draw(ResourceLocation source, int groupIndex, ShaderInstance shader, Matrix4f modelView, Matrix4f projection);
    }

    @Nullable
    private static volatile GpuBuffers gpuBuffers;

    @Nullable
    private static volatile Runnable beforeDraw;

    /**
     * 内部用：登记一个在每次绘制开始前、渲染线程上执行的回调（管理器用来补装懒加载的内嵌贴图）。
     * 传 {@code null} 取消。
     */
    @org.jetbrains.annotations.ApiStatus.Internal
    public static void installBeforeDraw(@Nullable Runnable hook) {
        beforeDraw = hook;
    }

    private static void runBeforeDraw() {
        Runnable hook = beforeDraw;
        if (hook != null) {
            hook.run();
        }
    }

    private ObjMeshRenderer() {
    }

    /** 内部用：注册显存句柄；传 {@code null} 可彻底关闭 VBO 路径。 */
    public static void installGpuBuffers(@Nullable GpuBuffers buffers) {
        gpuBuffers = buffers;
    }

    @Nullable
    public static GpuBuffers installedGpuBuffers() {
        return gpuBuffers;
    }

    // ------------------------------------------------------------------
    // 入口
    // ------------------------------------------------------------------

    /** 用默认选项渲染（静态模型常用）。 */
    public void render(
            ObjGeometry geometry,
            @Nullable SkeletonPose pose,
            PoseStack poseStack,
            MultiBufferSource buffers,
            int light,
            int overlay
    ) {
        render(geometry, pose, poseStack, buffers, light, overlay, ObjRenderOptions.DEFAULT);
    }

    /**
     * 渲染整份网格。
     *
     * @param pose 骨骼姿态；{@code null} 表示所有分组都走单位变换（纯静态）
     */
    public void render(
            ObjGeometry geometry,
            @Nullable SkeletonPose pose,
            PoseStack poseStack,
            MultiBufferSource buffers,
            int light,
            int overlay,
            ObjRenderOptions options
    ) {
        runBeforeDraw();
        List<ObjMaterialGroup> groups = geometry.groups();
        if (groups.isEmpty() || geometry.vertexCount() == 0) {
            return;
        }
        Scratch s = SCRATCH.get();
        int tint = combineTint(options);
        boolean skinned = geometry.hasSkinWeights() && pose != null;
        // 平滑蒙皮顶点属性不在 VBO 布局里；有权重时强制 CPU
        boolean gpuAllowed = !skinned && canUseGpu(options, light, overlay, tint);

        for (int i = 0, n = groups.size(); i < n; i++) {
            ObjMaterialGroup group = groups.get(i);
            if (group.triangleCount() == 0) {
                continue;
            }
            if (isGroupHidden(pose, group.boneName())) {
                continue;
            }
            ObjMaterial material = resolveMaterial(group.material(), options);
            RenderType renderType = options.renderTypeResolver().apply(material);

            poseStack.pushPose();
            // 蒙皮时分组骨矩阵改由每顶点混合，这里只叠调试变换
            applyTransforms(poseStack, skinned ? null : pose, skinned ? null : group.boneName(), options, s);
            if (gpuAllowed && drawGpu(geometry.source(), i, renderType, poseStack, s)) {
                poseStack.popPose();
                continue;
            }
            submitCpu(geometry, group, material, options, renderType, poseStack, buffers, light, overlay, tint,
                    skinned ? pose : null);
            poseStack.popPose();
        }
    }

    /** 只渲染单个分组（做选中框 / 局部高亮时用）。 */
    public void renderGroup(
            ObjGeometry geometry,
            int groupIndex,
            @Nullable SkeletonPose pose,
            PoseStack poseStack,
            MultiBufferSource buffers,
            int light,
            int overlay,
            ObjRenderOptions options
    ) {
        runBeforeDraw();
        List<ObjMaterialGroup> groups = geometry.groups();
        if (groupIndex < 0 || groupIndex >= groups.size()) {
            return;
        }
        ObjMaterialGroup group = groups.get(groupIndex);
        if (group.triangleCount() == 0) {
            return;
        }
        if (isGroupHidden(pose, group.boneName())) {
            return;
        }
        Scratch s = SCRATCH.get();
        int tint = combineTint(options);
        ObjMaterial material = resolveMaterial(group.material(), options);
        RenderType renderType = options.renderTypeResolver().apply(material);

        boolean skinned = geometry.hasSkinWeights() && pose != null;
        poseStack.pushPose();
        applyTransforms(poseStack, skinned ? null : pose, skinned ? null : group.boneName(), options, s);
        if (!skinned && canUseGpu(options, light, overlay, tint)
                && drawGpu(geometry.source(), groupIndex, renderType, poseStack, s)) {
            poseStack.popPose();
            return;
        }
        submitCpu(geometry, group, material, options, renderType, poseStack, buffers, light, overlay, tint,
                skinned ? pose : null);
        poseStack.popPose();
    }

    /**
     * 强制全部材质走同一个 {@link RenderType}（例如整体画成半透明轮廓）。
     * 这条路径永远走 CPU 提交，因为顶点必须落到同一个批次里。
     */
    public void renderSingleLayer(
            ObjGeometry geometry,
            @Nullable SkeletonPose pose,
            PoseStack poseStack,
            MultiBufferSource buffers,
            int light,
            int overlay,
            RenderType renderType,
            ObjRenderOptions options
    ) {
        runBeforeDraw();
        Scratch s = SCRATCH.get();
        int tint = combineTint(options);
        boolean skinned = geometry.hasSkinWeights() && pose != null;
        for (ObjMaterialGroup group : geometry.groups()) {
            if (group.triangleCount() == 0) {
                continue;
            }
            if (isGroupHidden(pose, group.boneName())) {
                continue;
            }
            poseStack.pushPose();
            applyTransforms(poseStack, skinned ? null : pose, skinned ? null : group.boneName(), options, s);
            submitCpu(geometry, group, resolveMaterial(group.material(), options), options,
                    renderType, poseStack, buffers, light, overlay, tint, skinned ? pose : null);
            poseStack.popPose();
        }
    }

    /** 静态渲染（等价于 {@code render(geometry, null, ...)}）。 */
    public void renderStatic(
            ObjGeometry geometry,
            PoseStack poseStack,
            MultiBufferSource buffers,
            int light,
            int overlay,
            ObjRenderOptions options
    ) {
        render(geometry, null, poseStack, buffers, light, overlay, options);
    }

    /**
     * 同模型多实例提交（变换批处理）。
     *
     * <p>对每个非空 {@code instanceTransforms[i]}：在 {@code poseStack} 上乘上该矩阵后调用
     * {@link #render}。常驻 VBO 仍按实例分别 {@code glDraw}（共享同一份显存对象，只换模型矩阵），
     * 不是硬件 {@code glDrawElementsInstanced}——那需要改 shader / 顶点格式，会破坏既有上传契约。
     *
     * <p>{@code instanceTransforms} 为 {@code null} 或空时直接返回。默认单实例路径不变。
     */
    public void renderBatch(
            ObjGeometry geometry,
            @Nullable SkeletonPose pose,
            PoseStack poseStack,
            @Nullable Matrix4f[] instanceTransforms,
            MultiBufferSource buffers,
            int light,
            int overlay,
            ObjRenderOptions options
    ) {
        if (instanceTransforms == null || instanceTransforms.length == 0) {
            return;
        }
        Scratch s = SCRATCH.get();
        for (Matrix4f inst : instanceTransforms) {
            if (inst == null) {
                continue;
            }
            poseStack.pushPose();
            poseStack.last().pose().mul(inst);
            poseStack.last().normal().mul(s.normalOf.set(inst).normal());
            render(geometry, pose, poseStack, buffers, light, overlay, options);
            poseStack.popPose();
        }
    }



    // ------------------------------------------------------------------
    // 内部实现
    // ------------------------------------------------------------------

    /** 暂存矩阵，避免每帧、每分组分配。 */
    private static final class Scratch {
        final Matrix4f bone = new Matrix4f();
        final Matrix4f modelView = new Matrix4f();
        final Matrix4f skin = new Matrix4f();
        final Matrix4f skinAccum = new Matrix4f();
        final Matrix3f normalOf = new Matrix3f();
        final Matrix3f skinNormal = new Matrix3f();
        final float[] skinAcc = new float[16];
        final float[] skinTmp = new float[16];
    }

    private static final ThreadLocal<Scratch> SCRATCH = ThreadLocal.withInitial(Scratch::new);

    /** putVertex 复用的变换结果向量，避免每顶点 new（渲染只在渲染线程跑，线程局部足够）。 */
    private static final ThreadLocal<Vector3f> POS = ThreadLocal.withInitial(Vector3f::new);
    private static final ThreadLocal<Vector3f> NRM = ThreadLocal.withInitial(Vector3f::new);

    /** 材质色 × tint × 额外 alpha，得到写进顶点的最终 ARGB。 */
    private static int combineTint(ObjRenderOptions options) {
        int tint = options.tintARGB();
        float alphaMul = options.alpha();
        if (alphaMul >= 0.999F) {
            return tint;
        }
        int a = (int) (FastColor.ARGB32.alpha(tint) * alphaMul);
        return FastColor.ARGB32.color(
                Math.clamp(a, 0, 255),
                FastColor.ARGB32.red(tint),
                FastColor.ARGB32.green(tint),
                FastColor.ARGB32.blue(tint)
        );
    }

    /** 把 {@code doubleSidedOverride} 落到材质副本上，让 resolver 只看材质就能得到正确剔除设置。 */
    private static ObjMaterial resolveMaterial(ObjMaterial material, ObjRenderOptions options) {
        Boolean override = options.doubleSidedOverride();
        return override == null ? material : material.withDoubleSided(override);
    }

    /** 姿态要求隐藏该骨（或祖先）时跳过分组。无姿态 / 无绑骨 → 画。 */
    private static boolean isGroupHidden(@Nullable SkeletonPose pose, @Nullable String boneName) {
        return pose != null && boneName != null && !pose.isHierarchyVisible(boneName);
    }

    /** 调试变换 + 骨骼模型矩阵，依次叠加到已经 push 过的栈顶。 */
    private void applyTransforms(
            PoseStack poseStack,
            @Nullable SkeletonPose pose,
            @Nullable String boneName,
            ObjRenderOptions options,
            Scratch s
    ) {
        IDebugTransform debug = options.debugTransform();
        if (debug != null) {
            debug.apply(poseStack);
        }
        if (pose == null) {
            return;
        }
        Skeleton skeleton = pose.skeleton();
        int bone = boneName == null ? -1 : skeleton.boneIndex(boneName);
        if (bone >= 0) {
            pose.modelMatrix(bone, s.bone);
        } else {
            // 未绑定 / 骨架里找不到：跟随根骨骼，保证整体位移仍然作用到该分组
            pose.rootMatrix(s.bone);
        }
        poseStack.mulPose(s.bone);
    }

    /** VBO 路径的准入判定，理由见类注释。 */
    private static boolean canUseGpu(ObjRenderOptions options, int light, int overlay, int tint) {
        if (!options.gpuBuffers()) {
            return false;
        }
        if (options.hasUvScroll()) {
            // VBO 顶点 UV 已烘进显存，滚动只能走 CPU
            return false;
        }
        GpuBuffers gpu = gpuBuffers;
        return gpu != null
                && light == FULL_BRIGHT_LIGHT
                && overlay == OverlayTexture.NO_OVERLAY
                && tint == 0xFF_FF_FF_FF
                && options.useMaterialColor()
                && options.alpha() >= 0.999F
                && options.doubleSidedOverride() == null;
    }

    private static boolean drawGpu(
            ResourceLocation source,
            int groupIndex,
            RenderType renderType,
            PoseStack poseStack,
            Scratch s
    ) {
        GpuBuffers gpu = gpuBuffers;
        if (gpu == null || !gpu.has(source)) {
            return false;
        }
        gpu.ensureUploaded(source);
        // 与 CPU 路径保持同一套矩阵约定：原版最终写进 ModelViewMat 的是
        // {@code RenderSystem.getModelViewMatrix()}（{@code BufferUploader.drawWithShader} 里取的），
        // 世界渲染时 LevelRenderer 会把相机旋转压进这个全局矩阵（此时 PoseStack 只有
        // 「物体 - 相机位移」），手持 / GUI 时它又是单位阵（旋转全在 PoseStack 里）。
        // 所以 VBO 路径必须乘上这份全局矩阵，否则在世界里画出来会不跟着相机转。
        s.modelView.set(RenderSystem.getModelViewMatrix());
        s.modelView.mul(poseStack.last().pose());
        renderType.setupRenderState();
        boolean drawn;
        try {
            ShaderInstance shader = RenderSystem.getShader();
            drawn = shader != null && gpu.draw(source, groupIndex, shader, s.modelView, RenderSystem.getProjectionMatrix());
        } finally {
            renderType.clearRenderState();
        }
        return drawn;
    }

    /** CPU 路径：逐三角形写四个顶点（第四个重复第三个）到 {@code VertexConsumer}。 */
    private static void submitCpu(
            ObjGeometry geometry,
            ObjMaterialGroup group,
            ObjMaterial material,
            ObjRenderOptions options,
            RenderType renderType,
            PoseStack poseStack,
            MultiBufferSource buffers,
            int light,
            int overlay,
            int tint,
            @Nullable SkeletonPose skinPose
    ) {
        VertexConsumer out = buffers.getBuffer(renderType);
        PoseStack.Pose entry = poseStack.last();
        Matrix4f m = entry.pose();
        Matrix3f nm = entry.normal();
        int color = resolveColor(material, options, tint);
        float[] src = geometry.vertices();
        int[] indices = group.triangleIndices();
        float uOff = options.uvScrollU();
        float vOff = options.uvScrollV();
        SkinWeights skin = skinPose == null ? null : geometry.skinWeights();
        Scratch scratch = skin == null ? null : SCRATCH.get();
        for (int t = 0, e = indices.length; t < e; t += 3) {
            int a = indices[t];
            int b = indices[t + 1];
            int c = indices[t + 2];
            putVertex(out, src, a, m, nm, color, overlay, light, uOff, vOff, skinPose, skin, scratch);
            putVertex(out, src, b, m, nm, color, overlay, light, uOff, vOff, skinPose, skin, scratch);
            putVertex(out, src, c, m, nm, color, overlay, light, uOff, vOff, skinPose, skin, scratch);
            putVertex(out, src, c, m, nm, color, overlay, light, uOff, vOff, skinPose, skin, scratch);
        }
    }

    /** 材质色（无贴图时为 Kd，有贴图时为纯白以免整图偏色）与 tint 相乘。 */
    private static int resolveColor(ObjMaterial material, ObjRenderOptions options, int tint) {
        int base = options.useMaterialColor()
                ? material.vertexColorARGB(material.hasColorTexture())
                : 0xFF_FF_FF_FF;
        int a = (int) Math.clamp(FastColor.ARGB32.alpha(base) * FastColor.ARGB32.alpha(tint) / 255.0F + 0.5F, 0.0F, 255.0F);
        int r = FastColor.ARGB32.red(base) * FastColor.ARGB32.red(tint) / 255;
        int g = FastColor.ARGB32.green(base) * FastColor.ARGB32.green(tint) / 255;
        int b = FastColor.ARGB32.blue(base) * FastColor.ARGB32.blue(tint) / 255;
        return FastColor.ARGB32.color(a, r, g, b);
    }

    /**
     * 写一个顶点到 {@code VertexConsumer}。
     *
     * <p>位置 / 法线的变换交给 joml 自己的 {@code transformPosition} / {@code transform}，而不是
     * 手写 {@code m00*x + m01*y + m02*z + m03}。后者看着像「行向量点乘」，但 {@code org.joml.Matrix4f}
     * 是列主序、按 {@code v' = M * v} 解释，其 {@code transformPosition} 实际取的是 {@code m10/m20/m30}
     * 那一组下标——手写版把行列写反了，等于乘了转置矩阵，于是整模顶点全部落到错误位置（看起来就是
     * 「网格画不出来」，而只吃位置、走 {@code addVertex(Pose,...)} 的线框却正常）。
     *
     * <p>为兼顾原注释想避免的「每顶点 new {@code Vector3f}」，这里复用线程局部的 scratch 向量，
     * 既走 joml 正确变换，又不产生分配。
     */
    private static void putVertex(
            VertexConsumer out,
            float[] src,
            int index,
            Matrix4f m,
            Matrix3f nm,
            int color,
            int overlay,
            int light,
            float uOff,
            float vOff,
            @Nullable SkeletonPose skinPose,
            @Nullable SkinWeights skin,
            @Nullable Scratch scratch
    ) {
        int o = index * ObjGeometry.STRIDE_FLOATS;
        float x = src[o];
        float y = src[o + 1];
        float z = src[o + 2];
        float nx = src[o + 3];
        float ny = src[o + 4];
        float nz = src[o + 5];
        if (skin != null && skinPose != null && scratch != null) {
            // 线性混合蒙皮：逐元素 sum(w_i * M_i)，不能用 Matrix4f.scale（会破坏仿射齐次项）
            java.util.Arrays.fill(scratch.skinAcc, 0.0F);
            boolean any = false;
            for (int k = 0; k < SkinWeights.MAX_INFLUENCES; k++) {
                int bi = skin.boneIndex(index, k);
                float w = skin.weight(index, k);
                if (bi < 0 || w <= 0.0F) {
                    continue;
                }
                skinPose.modelMatrix(bi, scratch.skin);
                scratch.skin.get(scratch.skinTmp);
                for (int i = 0; i < 16; i++) {
                    scratch.skinAcc[i] += scratch.skinTmp[i] * w;
                }
                any = true;
            }
            if (any) {
                scratch.skinAccum.set(scratch.skinAcc);
                Vector3f lp = scratch.skinAccum.transformPosition(x, y, z, POS.get());
                x = lp.x();
                y = lp.y();
                z = lp.z();
                scratch.skinNormal.set(scratch.skinAccum).normal();
                Vector3f ln = scratch.skinNormal.transform(nx, ny, nz, NRM.get());
                nx = ln.x();
                ny = ln.y();
                nz = ln.z();
            }
        }
        Vector3f p = m.transformPosition(x, y, z, POS.get());
        Vector3f n = nm.transform(nx, ny, nz, NRM.get());
        out.addVertex(p.x(), p.y(), p.z())
                .setColor(color)
                .setUv(src[o + 6] + uOff, src[o + 7] + vOff)
                .setOverlay(overlay)
                .setLight(light)
                .setNormal(n.x(), n.y(), n.z());
    }
}
