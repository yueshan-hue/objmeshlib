package com.example.consumermod.client;

import com.example.consumermod.ConsumerMod;
import net.minecraft.client.CameraType;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RenderFrameEvent;
import net.neoforged.neoforge.common.NeoForge;
import net.objmeshlib.api.ObjInstance;
import net.objmeshlib.api.ObjMeshLib;
import net.objmeshlib.api.attach.AttachRule;
import net.objmeshlib.internal.client.attach.AttachEditorScreen;

import java.io.File;

/**
 * 仅开发期、默认关闭的取证工具：<b>不是接入示例的一部分</b>，正式使用方不需要。
 *
 * <p>带 {@code -Dconsumermod.dev.attach=true}（即 {@code -PdevAttach}）时才挂载。它验的是
 * 「挂点表 → 游戏画面」这整条链，而不是某个数学函数：
 * <ol>
 *     <li>把 {@code consumermod:cutter}（客户端零 Java 代码）塞进快捷栏，证明武器画在手上；</li>
 *     <li>把 {@code minecraft:leather_chestplate} 直接写进胸甲槽，证明护甲画在身体对应骨骼上，
 *         并且 {@code layerTint} / 挂点 {@code tint} 的着色生效；</li>
 *     <li>打开挂点编辑器面板截一张图，证明面板里的玩家预览与外部视图一致。</li>
 * </ol>
 *
 * <p>与 {@link DevAutoScreenshot} 不同，这里<b>只走窗口截图</b>：离屏画布复现不了原版
 * {@code HumanoidArmorLayer} 与手持变换，验不到真正要验的东西。抓图挂在
 * {@link RenderFrameEvent.Post}——它在 {@code GameRenderer#render} 整帧（含 GUI / 面板）画完
 * 之后触发，所以面板那一张也抓得到。窗口 framebuffer 塌掉时打日志跳过，不硬凑证据。
 */
public final class DevAttachProbe {
    private static int tick;
    private static boolean done;
    /** -1 = 没排队；>0 = 还剩几帧。 */
    private static int shotIn = -1;
    private static String shotName = "";

    private DevAttachProbe() {
    }

    public static void register() {
        NeoForge.EVENT_BUS.register(new DevAttachProbe());
    }

    @SubscribeEvent
    public void onClientTick(ClientTickEvent.Post event) {
        if (done) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || mc.level == null || mc.getConnection() == null) {
            return;
        }
        tick++;
        switch (tick) {
            case 20 -> {
                mc.getConnection().sendCommand("gamemode creative @s");
                // 白天 + 晴：夜晚的树冠背景里根本看不出 layerTint / 挂点 tint 到底染上了没有
                mc.getConnection().sendCommand("time set day");
                mc.getConnection().sendCommand("weather clear");
                // 传到高空用天空做背景，暗场景里橙色网格几乎看不出来
                mc.getConnection().sendCommand("tp @s ~ 200 ~");
                // 手持：走挂点表的物品，直接塞快捷栏第 1 格并选中
                mc.player.getInventory().setItem(0, new ItemStack(ConsumerMod.CUTTER.get()));
                mc.player.getInventory().selected = 0;
                // 穿戴：只写装备槽，不碰背包，所以不会 duppe 任何东西
                mc.player.setItemSlot(EquipmentSlot.CHEST, new ItemStack(Items.LEATHER_CHESTPLATE));
                diag();
            }
            // 抓图最早从 250 开始：指令回显会在聊天框里停留 10 秒（200 tick），
            // 早先那几张整个下半身都被 “Teleported Dev to …” 盖住了
            case 250 -> queue(mc, "attach_third_back", CameraType.THIRD_PERSON_BACK, -6.0F, true);
            case 300 -> queue(mc, "attach_first", CameraType.FIRST_PERSON, 0.0F, false);
            case 350 -> {
                // 摆一下手臂，好让「挂点跟着骨骼走」这件事在静态截图里看得出来：
                // right_arm 上的那组护手会随 attackTime 抬起来，不跟骨骼的话就留在原地
                mc.player.swing(InteractionHand.MAIN_HAND);
                queue(mc, "attach_third_front", CameraType.THIRD_PERSON_FRONT, 4.0F, true);
            }
            case 400 -> {
                mc.options.hideGui = false;
                mc.options.setCameraType(CameraType.THIRD_PERSON_BACK);
                AttachEditorScreen.open(null);
            }
            case 450 -> {
                shotName = "attach_editor";
                shotIn = 6;
            }
            case 490 -> mc.setScreen(null);
            case 520 -> {
                System.out.println("[consumermod-dev] 挂点取证完成，关闭客户端");
                mc.stop();
                done = true;
            }
            default -> {
                // 其它 tick 什么都不做
            }
        }
    }

    private static void queue(Minecraft mc, String name, CameraType camera, float pitch, boolean cleanHud) {
        mc.options.setCameraType(camera);
        // 第三人称那两张只要模型：F1 那套 hideGui 一并把聊天回显和快捷栏拿掉，
        // 否则背景再干净，下半身也还是被文字盖着
        mc.options.hideGui = cleanHud;
        mc.player.setXRot(pitch);
        // 创造模式不飞的话照样受重力，tick 20 那次 tp 到 200 格早就掉回树冠了；
        // 每次抓图前重新钉一次高度（tp 会清掉下落速度），保证背景是干净的天空
        mc.getConnection().sendCommand("tp @s ~ 200 ~");
        shotName = name;
        shotIn = 6;   // 等几帧，让相机切换和骨骼动画落定
    }

    /**
     * 把挂点表与网格的加载状态导到 {@code run/attach-diag.txt}，用来区分「没读到规则」和
     * 「读了但没挂上」，也用来确认真实的骨骼名与 {@code anchors} 的键对得上。
     *
     * <p>写文件而不是只打 stdout：gradle 控制台会把中文转码，取证时看不出分组名到底叫什么。
     */
    private static void diag() {
        StringBuilder sb = new StringBuilder();
        try {
            sb.append("挂点表：\n").append(ObjMeshLib.attachments().describe()).append('\n');
            for (AttachRule rule : ObjMeshLib.attachments().rules()) {
                ObjInstance inst = ObjMeshLib.instance(rule.model());
                sb.append('\n').append(rule.id())
                        .append(" kind=").append(rule.kind().key())
                        .append(" enabled=").append(rule.enabled())
                        .append(" loaded=").append(ObjMeshLib.meshes().isLoaded(rule.model()))
                        .append(" hasGeom=").append(inst.hasGeometry())
                        .append(" groups=").append(inst.groupCount())
                        .append(" clips=").append(inst.clipNames()).append('\n');
                sb.append("  骨骼（挂点该用这些名字）: ").append(AttachEditorScreen.boneCandidates(rule)).append('\n');
                for (int i = 0; i < inst.groupCount(); i++) {
                    sb.append("  [").append(i).append(']').append(inst.groupName(i))
                            .append("  ← ").append(inst.boneNameOf(i)).append('\n');
                }
            }
        } catch (Throwable t) {
            sb.append("诊断异常：").append(t).append('\n');
        }
        try {
            java.nio.file.Files.writeString(java.nio.file.Path.of("attach-diag.txt"),
                    sb.toString(), java.nio.charset.StandardCharsets.UTF_8);
            System.out.println("[consumermod-dev] 诊断已写入 run/attach-diag.txt");
        } catch (Throwable t) {
            System.out.println("[consumermod-dev] 诊断写盘失败：" + t);
        }
    }

    @SubscribeEvent
    public void onFrame(RenderFrameEvent.Post event) {
        if (shotIn > 0 && --shotIn == 0) {
            grabWindow(Minecraft.getInstance(), shotName);
        }
    }

    private static void grabWindow(Minecraft mc, String name) {
        var main = mc.getMainRenderTarget();
        int w = main.width;
        int h = main.height;
        System.out.println("[consumermod-dev] " + name + " 主渲染目标=" + w + "x" + h
                + " 窗口=" + mc.getWindow().getWidth() + "x" + mc.getWindow().getHeight());
        if (w < 320 || h < 240) {
            System.out.println("[consumermod-dev] " + name + " 跳过：窗口失焦/最小化，抓不到有效画面");
            return;
        }
        try {
            var img = Screenshot.takeScreenshot(main);
            File dir = new File("screenshots");
            dir.mkdirs();
            File out = new File(dir, name + ".png");
            img.writeToFile(out);
            System.out.println("[consumermod-dev] 截图已保存（" + img.getWidth() + "x" + img.getHeight() + "）："
                    + out.getAbsolutePath());
            img.close();
        } catch (Throwable t) {
            System.out.println("[consumermod-dev] " + name + " 截图失败：" + t);
        }
    }
}
