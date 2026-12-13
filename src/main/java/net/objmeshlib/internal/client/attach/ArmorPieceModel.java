package net.objmeshlib.internal.client.attach;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.model.HumanoidModel;
import net.minecraft.client.model.Model;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.world.entity.EquipmentSlot;
import net.objmeshlib.api.ObjInstance;
import net.objmeshlib.api.attach.AttachAnchor;
import net.objmeshlib.api.attach.AttachPart;
import net.objmeshlib.api.attach.AttachRule;
import net.objmeshlib.api.mesh.ObjGeometry;
import net.objmeshlib.api.mesh.ObjMaterialGroup;
import org.jetbrains.annotations.Nullable;
import org.joml.Vector3f;

import java.util.List;

/**
 * 护甲通路的适配器（内部实现）：把「一份 OBJ 网格按分组挂到原版骨骼上」伪装成一个
 * {@link Model}，交给原版 {@code HumanoidArmorLayer} 去驱动。
 *
 * <h2>为什么走 {@code getGenericArmorModel} 而不是自己加 RenderLayer</h2>
 * 原版在 {@code renderArmorPiece} 里已经替我们做完了几件麻烦事：把玩家当前姿态
 * {@code copyPropertiesTo} 到护甲模型、按装备槽设置部件可见性、算好每层护甲的染色、
 * 以及提供 {@code light}。我们自己挂图层反而要重新实现这些，还会与模组自定义的渲染器打架。
 *
 * <h2>骨骼跟随是怎么来的</h2>
 * {@link HumanoidModel} 的 {@code head}/{@code hat}/{@code body}/{@code rightArm}/…
 * 都是 {@code root} 的直接子部件（见 {@code HumanoidModel#createMesh}），
 * 原版 {@code ModelPart#render} 也确实是「从根姿态出发逐个 {@code translateAndRotate}」。
 * 所以本类只要对每个分组拿到对应部件调一次 {@link ModelPart#translateAndRotate(PoseStack)}，
 * 得到的就是与原版护甲完全一致的骨骼矩阵 —— 转身、摆臂、低头、潜行全都免费。
 *
 * 渲染逻辑：{@link #renderToBuffer} 在 {@code armed} 时按 {@code geometry.groups()} 逐分组查
 * {@code rule.anchorFor(group)}（<b>骨骼名优先，cube 名次之</b>，见该方法注释）→
 * {@code applyBone(poseStack, original, resolvePart(anchor))} 借原版 {@code ModelPart#translateAndRotate}
 * 免费拿到转身/摆臂/低头 → {@code anchor.transform().apply()} → {@code instance.renderGroup(i, ...)}；
 * 一条挂点都没配则 {@code renderWholeModel} 退化到 {@code AttachPart.defaultForSlot(slot)}。
 *
 * <h2>{@code armed} 这个标志为什么必须有</h2>
 * 同一次 {@code renderArmorPiece} 里，我们的 {@code renderToBuffer} 可能被调用多次：
 * 护甲材质每层一次，外加纹饰（trim）与附魔闪光（glint）各一次。后两者走
 * {@code Model} 的四参重载（{@code final}，内部把 color 填成 {@code -1}）转调本方法，
 * 光看参数分不出是哪一趟，所以由 {@code AttachmentItemExtensions} 在渲染循环<b>之前</b>
 * 预判「这一趟到底有没有要画的层」来决定是否上膛，画完立即卸膛。
 */
final class ArmorPieceModel extends Model {
    @Nullable
    private HumanoidModel<?> original;
    @Nullable
    private AttachRule rule;
    @Nullable
    private EquipmentSlot slot;
    private boolean armed;

    ArmorPieceModel() {
        // 本类从不使用父类的 renderType(...)：网格纹理由 ObjMeshRenderer 自己解析
        super(RenderType::entityCutoutNoCull);
    }

    /**
     * 上膛。由 {@code IClientItemExtensions#setupModelAnimations}（每趟渲染恰好调用一次、
     * 且在护甲层循环之前）触发。
     *
     * @param willDraw 调用方已预判过这一趟确有要画的层；false 时保持卸膛，
     *                 好让后面的纹饰 / 闪光 pass 什么都不画
     */
    void arm(HumanoidModel<?> original, AttachRule rule, @Nullable EquipmentSlot slot, boolean willDraw) {
        this.original = original;
        this.rule = rule;
        this.slot = slot;
        this.armed = willDraw;
    }

    @Override
    public void renderToBuffer(PoseStack poseStack, VertexConsumer consumer, int light, int overlay, int color) {
        if (!this.armed) {
            // 第二层护甲、纹饰、附魔闪光：我们的网格只画一份，后续 pass 一律忽略
            return;
        }
        this.armed = false;
        AttachRule rule = this.rule;
        HumanoidModel<?> original = this.original;
        if (rule == null || original == null) {
            return;
        }
        MultiBufferSource.BufferSource buffers = AttachmentRuntime.buffers();
        ObjInstance instance = AttachmentRuntime.instanceFor(rule);
        if (buffers == null || instance == null) {
            return;
        }
        ObjGeometry geometry = instance.geometry();
        if (geometry == null || geometry.vertexCount() == 0) {
            return;
        }
        List<ObjMaterialGroup> groups = geometry.groups();
        if (groups.isEmpty() || !rule.hasAnchors()) {
            // 没有分组可拆 / 一条挂点都没配 → 整模走退化路径
            renderWholeModel(poseStack, buffers, instance, rule, original, light, overlay, color);
            return;
        }
        for (int i = 0, n = groups.size(); i < n; i++) {
            AttachAnchor anchor = rule.anchorFor(groups.get(i));
            if (anchor == null || !anchor.enabled()) {
                continue;
            }
            poseStack.pushPose();
            applyBone(poseStack, original, resolvePart(anchor));
            if (anchor.centerOnGroup()) {
                Vector3f center = geometry.boundsOfGroup(i).center();
                poseStack.translate(-center.x, -center.y, -center.z);
            }
            anchor.transform().apply(poseStack);
            instance.renderGroup(i, poseStack, buffers, light, overlay,
                    AttachmentRuntime.optionsFor(rule, anchor, color));
            poseStack.popPose();
        }
    }

    /**
     * 一条挂点都没配时的退化路径：整模挂到该装备槽的原位骨骼上。
     * 这样「JSON 里只写 model 和 items」也能穿对位置，编辑器的滑杆再用来微调。
     */
    private void renderWholeModel(
            PoseStack poseStack,
            MultiBufferSource buffers,
            ObjInstance instance,
            AttachRule rule,
            HumanoidModel<?> original,
            int light,
            int overlay,
            int color
    ) {
        poseStack.pushPose();
        applyBone(poseStack, original, AttachPart.defaultForSlot(this.slot));
        instance.render(poseStack, buffers, light, overlay, AttachmentRuntime.optionsFor(rule, null, color));
        poseStack.popPose();
    }

    /** 挂点没写 {@code part} 时按装备槽兜底（{@code "part"} 是可选字段）。 */
    private AttachPart resolvePart(AttachAnchor anchor) {
        AttachPart part = anchor.part();
        return part != null ? part : AttachPart.defaultForSlot(this.slot);
    }

    /**
     * 施加一根骨骼的局部矩阵。
     * {@link AttachPart#ROOT} 传 {@code null}，表示「就用实体根坐标系，不跟骨骼」，
     * 背包、悬浮装置这类不随四肢摆动的附件用得到。
     */
    private static void applyBone(PoseStack poseStack, HumanoidModel<?> model, AttachPart part) {
        ModelPart bone = boneOf(model, part);
        if (bone != null) {
            bone.translateAndRotate(poseStack);
        }
    }

    @Nullable
    private static ModelPart boneOf(HumanoidModel<?> model, AttachPart part) {
        return switch (part) {
            case HEAD -> model.head;
            case HAT -> model.hat;
            case BODY -> model.body;
            case RIGHT_ARM -> model.rightArm;
            case LEFT_ARM -> model.leftArm;
            case RIGHT_LEG -> model.rightLeg;
            case LEFT_LEG -> model.leftLeg;
            case ROOT -> null;
        };
    }
}
