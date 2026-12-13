package com.example.consumermod.client;

import com.example.consumermod.ConsumerMod;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.BlockEntityWithoutLevelRenderer;
import net.minecraft.resources.ResourceLocation;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.api.distmarker.OnlyIn;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RegisterClientReloadListenersEvent;
import net.neoforged.neoforge.client.extensions.common.IClientItemExtensions;
import net.neoforged.neoforge.client.extensions.common.RegisterClientExtensionsEvent;
import net.neoforged.neoforge.common.NeoForge;
import net.objmeshlib.api.ObjInstance;
import net.objmeshlib.api.ObjMeshLib;

/**
 * 客户端装配：把物品接到 ObjMeshLib。两件事，缺一不可——
 * <ol>
 *     <li><b>声明期</b>登记要预加载的模型（{@link #onClientReloadListeners}）；</li>
 *     <li><b>挂自定义渲染器</b>（{@link #onRegisterExtensions}），让原版把该物品的渲染转交给
 *         {@link SwordItemRenderer}。</li>
 * </ol>
 *
 * <p>第三个必要条件是资源侧的：物品模型 JSON 必须 {@code "parent": "builtin/entity"}，
 * 使 {@code isCustomRenderer()==true}，原版才会调用我们的 {@code renderByItem}。见
 * {@code assets/consumermod/models/item/sword.json}。
 *
 * <p>本例的 {@code sword.bbmodel} 里写了 {@code animations[]}（一个 2 秒循环的 {@code idle}），
 * 所以顺带演示「内嵌动画零配置接管」：不需要 {@code declareAnimation()}，也不需要外部动画文件，
 * 只要 {@code play(剪辑名)} + 每 tick {@code tick()}（见下方两处）。
 */
@OnlyIn(Dist.CLIENT)
public final class ConsumerModClient {
    /** 要渲染的 Blockbench 工程：相对 {@code assets/<ns>/} 的路径。BBModel 会自动按 Blockbench 口径解析。 */
    public static final ResourceLocation SWORD_MODEL =
            ResourceLocation.fromNamespaceAndPath(ConsumerMod.MOD_ID, "models/weapon/sword.bbmodel");

    /** 本例要播的内嵌剪辑名（在 sword.bbmodel 的 {@code animations[]} 里）；找不到就退而取首个。 */
    private static final String DEMO_CLIP = "idle";

    /** 全物品栈共用一份实例（静态展示模型）。顶点/VBO 按 ResourceLocation 全局共享，不重复占显存。 */
    private static ObjInstance shared;
    /** 正在播的内嵌动画剪辑名；{@code null} = 这份模型没有动画，只画静态绑定姿态。 */
    private static String clip;
    /** 只接一次，免得没动画时每帧空转。 */
    private static boolean hooked;
    private static BlockEntityWithoutLevelRenderer renderer;

    private ConsumerModClient() {
    }

    public static void init(IEventBus modBus) {
        modBus.addListener(ConsumerModClient::onClientReloadListeners);
        modBus.addListener(ConsumerModClient::onRegisterExtensions);
        // 动画时钟：库不会自己推进时间，使用方挑一个节奏调 update/tick 即可
        NeoForge.EVENT_BUS.addListener(ConsumerModClient::onClientTick);
        // 仅开发期取证用：带对应属性时才挂，正式使用方无副作用
        if (Boolean.getBoolean("consumermod.dev.autogive")) {
            DevAutoScreenshot.register();
        }
        if (Boolean.getBoolean("consumermod.dev.attach")) {
            DevAttachProbe.register();
        }
    }

    /**
     * 声明期：{@code RegisterClientReloadListenersEvent} 早于实际重载，正好用来登记预加载队列。
     * {@code .bbmodel} 不给选项时会自动套 {@code presetBlockbench()}（scale=1/16，不镜像 Z、不翻 V）。
     */
    private static void onClientReloadListeners(RegisterClientReloadListenersEvent event) {
        ObjMeshLib.meshes().declare(SWORD_MODEL);
        shared = ObjMeshLib.instance(SWORD_MODEL);
        hooked = false;   // 重载后重新接一次内嵌动画
    }

    /**
     * 接内嵌动画：模型里写了 {@code animations[]} 就会随网格一起缓存，
     * 这里只需选一个剪辑 {@code play(...)}；没有动画时保持 {@code clip == null}，
     * 渲染依旧走静态绑定姿态。放在首次取实例时做，是为了避开重载监听器里
     * 提前触发同步加载。
     */
    private static void hookEmbeddedAnimation(ObjInstance inst) {
        if (hooked) {
            return;
        }
        hooked = true;
        java.util.Set<String> names = inst.clipNames();
        if (names.isEmpty()) {
            return;
        }
        clip = names.contains(DEMO_CLIP) ? DEMO_CLIP : names.iterator().next();
        inst.play(clip);
    }

    /** 每 tick 推 0.05 秒；渲染时再用 {@code partial} 插值补平滑（见 SwordItemRenderer）。 */
    private static void onClientTick(ClientTickEvent.Post event) {
        ObjInstance inst = shared;
        if (inst != null && clip != null) {
            inst.tick();
        }
    }

    /** 运行期取实例；万一渲染早于声明（不该发生），这里兜底懒建。 */
    static ObjInstance shared() {
        ObjInstance inst = shared;
        if (inst == null) {
            inst = shared = ObjMeshLib.instance(SWORD_MODEL);
        }
        hookEmbeddedAnimation(inst);
        return inst;
    }

    /**
     * 把自定义 {@link IClientItemExtensions} 绑定到物品上。
     * {@code registerItem} 走模组总线、服务端安全，优于 {@code Item#initializeClient}。
     */
    private static void onRegisterExtensions(RegisterClientExtensionsEvent event) {
        event.registerItem(new IClientItemExtensions() {
            @Override
            public BlockEntityWithoutLevelRenderer getCustomRenderer() {
                if (renderer == null) {
                    Minecraft mc = Minecraft.getInstance();
                    renderer = new SwordItemRenderer(mc.getBlockEntityRenderDispatcher(), mc.getEntityModels());
                }
                return renderer;
            }
        }, ConsumerMod.SWORD.get());
    }
}
