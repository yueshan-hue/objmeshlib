package net.objmeshlib.internal.client.attach;

import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.api.distmarker.OnlyIn;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.loading.FMLEnvironment;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RegisterClientCommandsEvent;
import net.neoforged.neoforge.client.event.RegisterKeyMappingsEvent;
import net.neoforged.neoforge.client.extensions.common.RegisterClientExtensionsEvent;
import net.neoforged.neoforge.client.settings.KeyConflictContext;
import net.neoforged.neoforge.common.NeoForge;
import net.objmeshlib.api.ObjMeshLib;
import net.objmeshlib.api.ObjMeshManager;
import net.objmeshlib.api.attach.AttachRule;
import net.objmeshlib.api.attach.ObjAttachmentStore;
import net.objmeshlib.internal.util.ObjLog;
import org.lwjgl.glfw.GLFW;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 挂点通路的客户端装配（内部实现）。
 *
 * <h2>绑定策略：为什么必须「接管未认领物品」</h2>
 * {@link RegisterClientExtensionsEvent} 在模组加载期触发，而且<b>整个客户端生命周期只触发一次</b>
 * （{@code ClientExtensionsManager#init} 里有 {@code initialized} 守卫），此刻标签数据还没读，
 * 压根没法枚举 {@code #sword} 里有哪些物品。为了让「往 JSON 里加一条规则、不用重启就生效」成立，
 * 本类在没有别的 mod 认领某件物品时，先把位置占住，真正是否命中推迟到渲染时逐栈判定。
 *
 * <p>占位的扩展是<b>严格放行</b>的（见 {@link AttachmentItemExtensions} 的类注释）：没有规则命中时
 * 每个方法都落回接口默认实现，语义与「我们压根没注册」完全等价。
 *
 * <h2>{@code EventPriority.LOWEST} 不是可选项</h2>
 * {@code ClientExtensionsManager#register} 撞到重复注册会直接抛
 * {@code IllegalStateException} 崩游戏。用最低优先级是为了让别的内容 mod 先占位，
 * 我们只捡空位；同一个物品已经被占了就跳过并记一条日志。
 * 关掉 {@code claimUnclaimedItems} 后只注册规则里点名的物品，就不会与任何人抢。
 *
 * <h2>开发期工具</h2>
 * 绑定与渲染本身是正式功能，生产环境也要跑；快捷键与 {@code /objattach} 属于调参工具，
 * 与 {@code /objpreview} 一样用 {@link FMLEnvironment#production} 门控。
 */
@OnlyIn(Dist.CLIENT)
public final class AttachmentClient {
    /** 打开挂点编辑器的快捷键；与 {@code /objattach edit} 等价。 */
    static final KeyMapping OPEN_EDITOR = new KeyMapping(
            "key.objmeshlib.open_attach_editor",
            KeyConflictContext.IN_GAME,
            InputConstants.Type.KEYSYM.getOrCreate(GLFW.GLFW_KEY_K),
            "key.categories.objmeshlib");

    private static boolean registered;
    private static int boundCount;

    private AttachmentClient() {
    }

    /** 幂等挂载，由 {@code ClientBootstrap#register} 调用。 */
    public static synchronized void register(IEventBus modBus) {
        if (registered) {
            return;
        }
        registered = true;
        modBus.addListener(EventPriority.LOWEST, RegisterClientExtensionsEvent.class,
                AttachmentClient::onRegisterExtensions);
        NeoForge.EVENT_BUS.addListener(EventPriority.NORMAL, ClientTickEvent.Post.class,
                (event) -> onClientTick());
        if (!FMLEnvironment.production) {
            modBus.addListener(RegisterKeyMappingsEvent.class, AttachmentClient::onRegisterKeys);
            NeoForge.EVENT_BUS.addListener(RegisterClientCommandsEvent.class,
                    (event) -> AttachCommands.register(event.getDispatcher()));
            ObjLog.info("开发环境：已挂载挂点编辑器快捷键与 /objattach 命令");
        }
    }

    /** 声明期：把规则引用到的网格 / 动画登记给管理器，交给重载流水线预加载。 */
    public static void declareAssets(ObjMeshManager manager) {
        ObjAttachmentStore store = ObjMeshLib.attachments();
        int n = store.declareAll(manager);
        if (n > 0) {
            ObjLog.info("挂点表已登记 {} 个网格（含动画），随资源重载预加载", n);
        }
    }

    private static void onRegisterKeys(RegisterKeyMappingsEvent event) {
        event.register(OPEN_EDITOR);
    }

    private static void onClientTick() {
        AttachmentRuntime.onClientTick();
        if (FMLEnvironment.production) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc != null && OPEN_EDITOR.consumeClick() && mc.screen == null) {
            AttachEditorScreen.open(null);
        }
    }

    /** 已经把扩展位占下的物品数，供 {@code /objattach info} 显示。 */
    public static int boundCount() {
        return boundCount;
    }

    // ------------------------------------------------------------------
    // 绑定
    // ------------------------------------------------------------------

    private static void onRegisterExtensions(RegisterClientExtensionsEvent event) {
        ObjAttachmentStore store = ObjMeshLib.attachments();
        List<AttachRule> rules = store.rules();
        if (rules.isEmpty()) {
            ObjLog.debug("挂点表为空，不接管任何物品扩展");
            return;
        }
        boundCount = 0;
        Set<Item> explicitItems = collectNamedItems(store);
        List<Item> targets = new ArrayList<>();
        if (store.isClaimUnclaimedItems()) {
            // 宽接管：先把没人认领的都拿下来，规则以后随便加，不用重启
            for (Item item : BuiltInRegistries.ITEM) {
                if (item != null && !event.isItemRegistered(item)) {
                    targets.add(item);
                }
            }
        }
        int stolen = 0;
        for (Item item : explicitItems) {
            if (event.isItemRegistered(item)) {
                stolen++;
            } else if (!targets.contains(item)) {
                targets.add(item);
            }
        }
        for (Item item : targets) {
            if (event.isItemRegistered(item)) {
                continue;   // 双保险：addListener 之后仍可能被同优先级的后来者抢先
            }
            event.registerItem(new AttachmentItemExtensions(item), item);
            boundCount++;
        }
        if (stolen > 0) {
            ObjLog.warn("挂点表点名的 {} 件物品已被其它 mod 占用扩展位，这些物品不会生效", stolen);
        }
        ObjLog.info("挂点通路已接管 {} 件物品的客户端扩展（规则 {} 条，接管未认领物品={}）",
                boundCount, rules.size(), store.isClaimUnclaimedItems());
    }

    /** 把规则里写死的物品 id 换成注册表里的真身；找不到的记日志（多半是拼错或那个 mod 没装）。 */
    private static Set<Item> collectNamedItems(ObjAttachmentStore store) {
        Set<Item> out = new LinkedHashSet<>();
        for (ResourceLocation id : store.allExplicitItems()) {
            Item item = BuiltInRegistries.ITEM.get(id);
            if (item == null) {
                ObjLog.warn("挂点规则点名的物品不存在，已跳过：{}", id);
                continue;
            }
            out.add(item);
        }
        return out;
    }

    /**
     * 规则改动后由命令 / 编辑器调用：丢掉实例与命中缓存。
     * 已经占下的扩展位不需要重新申请（渲染时是逐栈查规则的）。
     */
    public static void refreshAfterReload() {
        AttachmentRuntime.clear();
        ObjMeshLib.attachments().invalidate();
    }

    /** 命令里给玩家回显：当前是否已经接管过扩展位。 */
    public static boolean isBound() {
        return boundCount > 0;
    }

    /** 供 {@code /objattach} 复用的一次性提示，避免每个子命令都拼一遍长句。 */
    static String needExtensionHint() {
        return isBound() ? "" : "\n!注意：本世界启动时还没有接管物品扩展，新加的规则要重启客户端才会生效。";
    }
}
