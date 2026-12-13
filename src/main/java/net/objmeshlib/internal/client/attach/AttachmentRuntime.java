package net.objmeshlib.internal.client.attach;

import net.minecraft.client.Minecraft;
import net.minecraft.client.model.geom.EntityModelSet;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderDispatcher;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.FastColor;
import net.objmeshlib.api.ObjInstance;
import net.objmeshlib.api.ObjMeshLib;
import net.objmeshlib.api.attach.AttachAnchor;
import net.objmeshlib.api.attach.AttachRule;
import net.objmeshlib.api.attach.ObjAttachmentStore;
import net.objmeshlib.api.render.ObjItemBlockEntityRenderer;
import net.objmeshlib.api.render.ObjItemPose;
import net.objmeshlib.api.render.ObjRenderOptions;
import org.jetbrains.annotations.Nullable;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 挂点通路的运行期支撑（内部实现）：实例缓存、渲染选项合成、动画推进与节流落盘。
 *
 * <h2>为什么要有「每规则一个实例」这一层</h2>
 * {@link AttachRule} 只有数据，真正要画还得靠 {@link ObjInstance}（网格 + 骨骼动画状态）。
 * 规则数量是个位数，实例按 {@code rule.id()} 长期持有即可；但 {@code model} 在编辑器里
 * 是可以改的，所以额外记一份「签名」，签名变了就重建实例，避免改了模型还在画旧的。
 *
 * <h2>为什么每个 tick 丢掉几何缓存</h2>
 * {@link ObjInstance#geometry()} 会记住第一次拿到的网格。F3+T 之后管理器换代并释放了旧
 * VBO，那份引用就成了悬空句柄。挂点实例是长期持有的，因此这里每 tick 主动
 * {@code clearGeometryCache()}：代价只是每帧多一次哈希表查询，换来改完模型文件立刻能见。
 *
 * <h2>缓冲区来源</h2>
 * 护甲那条路拿不到调用方的 {@link MultiBufferSource}（{@code HumanoidArmorLayer#renderModel}
 * 只递给 {@code Model#renderToBuffer} 一个已经绑定护甲贴图的 VertexConsumer），
 * 所以统一取 {@code Minecraft.renderBuffers().bufferSource()} —— 世界实体、手持、GUI 三条路
 * 原版用的都是这同一个实例，因此 {@code endBatch} 的时机与我们直接复用调用方来源时完全一致。
 */
public final class AttachmentRuntime {
    /** 规则 id → 实例槽；规则数量小，直接常驻。 */
    private static final Map<String, Slot> SLOTS = new ConcurrentHashMap<>();
    /** 落盘节流：最快 2 秒一次（40 tick），与 {@code DebugConfigAutoSave} 同约定。 */
    private static final int SAVE_INTERVAL_TICKS = 40;

    private static int saveCooldown;

    private AttachmentRuntime() {
    }

    private static final class Slot {
        final AttachRule rule;
        final String signature;
        final ObjInstance instance;
        @Nullable
        ObjItemBlockEntityRenderer renderer;

        Slot(AttachRule rule, String signature, ObjInstance instance) {
            this.rule = rule;
            this.signature = signature;
            this.instance = instance;
        }
    }

    /** 规则对应的显示实例；模型路径 / 动画 / 剪辑任一改变时重建。没写 {@code model} 返回 {@code null}。 */
    @Nullable
    public static ObjInstance instanceFor(AttachRule rule) {
        ResourceLocation model = rule.model();
        if (model == null) {
            return null;
        }
        String signature = signatureOf(rule);
        Slot slot = SLOTS.get(rule.id());
        if (slot == null || !slot.signature.equals(signature)) {
            ObjInstance instance = ObjInstance.of(model, rule.animation());
            String clip = rule.clip();
            if (clip != null && !clip.isEmpty()) {
                instance.play(clip);
            }
            slot = new Slot(rule, signature, instance);
            SLOTS.put(rule.id(), slot);
        }
        return slot.instance;
    }

    private static String signatureOf(AttachRule rule) {
        return rule.model() + "|" + rule.animation() + "|" + rule.clip();
    }

    /**
     * 手持 / GUI 通路的渲染器：复用库里的 {@link ObjItemBlockEntityRenderer}，
     * 只把「按显示场景取姿态」接到规则上。没配到姿态的场景回落到
     * {@link ObjItemPose#IDENTITY}（按包围盒居中、不额外缩放）而不是原版裸矩阵，
     * 因为 {@code builtin/entity} 的模型通常压根没有 {@code display} 段。
     */
    @Nullable
    public static ObjItemBlockEntityRenderer rendererFor(AttachRule rule) {
        if (instanceFor(rule) == null) {
            return null;
        }
        Slot slot = SLOTS.get(rule.id());
        if (slot == null) {
            return null;
        }
        if (slot.renderer == null) {
            Minecraft mc = Minecraft.getInstance();
            BlockEntityRenderDispatcher dispatcher = mc.getBlockEntityRenderDispatcher();
            EntityModelSet models = mc.getEntityModels();
            slot.renderer = new ObjItemBlockEntityRenderer(dispatcher, models, stack -> instanceFor(rule),
                    (stack, context) -> {
                        ObjItemPose pose = rule.poseFor(context);
                        return pose != null ? pose : ObjItemPose.IDENTITY;
                    });
        }
        return slot.renderer;
    }

    /**
     * 合成这一帧真正生效的渲染选项。
     *
     * @param layerTint 原版护甲层染色（{@code getArmorLayerTintColor} 的结果）；非护甲通路传
     *                  {@code 0xFFFFFFFF}
     * @param anchor    挂点级着色；{@code null} 表示只按规则整体着色
     */
    public static ObjRenderOptions optionsFor(AttachRule rule, @Nullable AttachAnchor anchor, int layerTint) {
        int tint = 0xFF_FF_FF_FF;
        if (layerTint != 0xFF_FF_FF_FF) {
            tint = multiply(tint, layerTint);
        }
        // 规则级着色两条通路都生效；挂点级再叠一层
        tint = multiply(tint, rule.tintARGB());
        float alpha = FastColor.ARGB32.alpha(rule.tintARGB()) / 255.0F;
        if (anchor != null) {
            tint = multiply(tint, anchor.tintARGB());
            alpha = anchor.alpha();
        }
        // 一旦 tint 不是纯白，ObjMeshRenderer 会自动放弃常驻 VBO 改走 CPU 提交，
        // 这正是我们想要的：着色 / 透明度必须每帧参与顶点色。
        return ObjRenderOptions.builder()
                .gpuBuffers(true)
                .useMaterialColor(rule.useMaterialColor())
                .tint(tint)
                .alpha(alpha)
                .doubleSided(rule.doubleSided())
                .build();
    }

    /** 逐通道相乘（0..255 整数，四舍五入 alpha），与 {@code ObjMeshRenderer#resolveColor} 同口径。 */
    private static int multiply(int a, int b) {
        int alpha = Math.round(FastColor.ARGB32.alpha(a) * FastColor.ARGB32.alpha(b) / 255.0F);
        int red = FastColor.ARGB32.red(a) * FastColor.ARGB32.red(b) / 255;
        int green = FastColor.ARGB32.green(a) * FastColor.ARGB32.green(b) / 255;
        int blue = FastColor.ARGB32.blue(a) * FastColor.ARGB32.blue(b) / 255;
        return FastColor.ARGB32.color(alpha, red, green, blue);
    }

    /** 资源重载 / 规则重读后丢弃全部实例，下一次渲染重新绑定网格。 */
    public static void clear() {
        SLOTS.clear();
    }

    /** 原版实体渲染用的「无覆层」常量，集中一处免得每个类都 import。 */
    public static int overlay() {
        return OverlayTexture.NO_OVERLAY;
    }

    /** 当前帧的共享缓冲来源；客户端未就绪时返回 {@code null}，调用方直接放弃本帧。 */
    @Nullable
    public static MultiBufferSource.BufferSource buffers() {
        Minecraft mc = Minecraft.getInstance();
        return mc == null ? null : mc.renderBuffers().bufferSource();
    }

    /**
     * 客户端 tick：推进各规则的骨骼动画、丢弃过期几何缓存，并把编辑器改脏的配置写盘。
     * 由 {@code AttachmentClient} 挂在 {@code ClientTickEvent.Post} 上。
     */
    public static void onClientTick() {
        if (SLOTS.isEmpty() && !isStoreDirty()) {
            return;
        }
        float delta = deltaSeconds();
        for (Slot slot : SLOTS.values()) {
            slot.instance.update(delta);
            slot.instance.clearGeometryCache();
            // 规则级开关（材质色 / 双面 / useMaterialColor）是编辑器随时能改的，
            // 而手持那条路走的是实例自带选项，所以每 tick 同步一次。
            slot.instance.withOptions(optionsFor(slot.rule, null, 0xFF_FF_FF_FF));
        }
        if (saveCooldown > 0) {
            saveCooldown--;
            return;
        }
        ObjMeshLib.flushAttachmentsIfDirty();
        saveCooldown = SAVE_INTERVAL_TICKS;
    }

    private static boolean isStoreDirty() {
        ObjAttachmentStore store = ObjMeshLib.attachmentsIfPresent();
        return store != null && store.isDirty();
    }

    private static float deltaSeconds() {
        // 这里是 ClientTick，一个 tick 就是固定的 1/20 秒。刻意不读帧时长：一帧里可能连跑多个
        // tick（卡顿），也可能一个 tick 都不跑（高帧率），拿帧时长推骨骼会让动画速度跟 FPS 挂钩。
        // 代价是动画只有 20 Hz，但对护甲/武器这种跟随体而言看不出来。
        return 0.05F;
    }
}
