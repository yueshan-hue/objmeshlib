package com.example.consumermod.client;

import com.example.consumermod.ConsumerMod;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.pipeline.TextureTarget;
import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexSorting;
import com.mojang.math.Axis;
import net.minecraft.client.Minecraft;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.client.Screenshot;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RenderGuiEvent;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;
import net.neoforged.neoforge.common.NeoForge;
import net.objmeshlib.api.ObjInstance;
import net.objmeshlib.api.ObjMeshLib;
import net.objmeshlib.api.render.ObjItemPose;
import net.objmeshlib.api.render.ObjMeshRenderer;
import org.joml.Matrix4f;

import java.io.File;

/**
 * 仅开发期、默认关闭的取证工具：<b>不是接入示例的一部分</b>，正式使用方不需要。
 *
 * <p>当客户端带上 JVM 属性 {@code -Dconsumermod.dev.autogive=true} 时才挂载
 * （由 build.gradle 的 {@code -PdevAutoShot} 注入）。它会：进世界若干 tick 后自动
 * {@code /give} 一把武器，然后出两类图：
 *
 * <h2>1) 离屏渲染（窗口无关，必定出图）</h2>
 * 本机 Intel Iris Xe 上 dev 窗口经常不被 present（肉眼看是黑的），后台跑时窗口还可能
 * 失焦、GLFW 把 framebuffer 报成 1×1，于是 {@code getMainRenderTarget()} 截出来是空图。
 * 为了<b>无论窗口状态如何都能证明 {@link ObjItemPose} 的朝向/缩放/锚点算得对</b>，这里自建
 * 一块固定尺寸 {@link RenderTarget}、用正交相机把「实例 + 姿态」直接画进去再抠图。
 * 这条路只验证姿态数学本身，不依赖游戏窗口，所以稳定可复现。
 *
 * <h2>2) 窗口截图（拿得到真实第一人称手持视角）</h2>
 * 若窗口 framebuffer 正常（≥320 宽），顺带用原版 {@link Screenshot} 抓一张完整合成画面，
 * 里面就是玩家实际看到的手持剑。抓不到（1×1）就跳过，不影响离屏取证。
 */
public final class DevAutoScreenshot {
    /** 离屏画布边长（像素）。 */
    private static final int OFF = 256;

    private static int tick;
    private static boolean done;
    /** 离屏姿态图：-1 未排队；>0 倒计时帧数。 */
    private static int offPending = -1;
    private static String offName;
    /** 窗口截图：同上。 */
    private static int winPending = -1;
    private static String winName;
    /** 关卡阶段倒计时到点后，把窗口抓图推迟到同帧的 GUI 之后（那时第一人称手持物品才已入缓冲）。 */
    private static boolean winGrabNextGui;

    private DevAutoScreenshot() {
    }

    /** 由 {@link ConsumerModClient#init} 在属性开启时调用，挂到游戏总线。 */
    public static void register() {
        NeoForge.EVENT_BUS.register(new DevAutoScreenshot());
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
        if (tick == 30) {
            mc.getConnection().sendCommand("give @s " + ConsumerMod.MOD_ID + ":sword 1");
            // 直接把剑塞进快捷栏第 1 格并选中，避免 give 落到其它格导致手持为空
            mc.player.getInventory().setItem(0, new net.minecraft.world.item.ItemStack(ConsumerMod.SWORD.get()));
            mc.player.getInventory().selected = 0;
        } else if (tick == 45) {
            mc.getConnection().sendCommand("gamemode creative @s");
        } else if (tick == 70) {
            // 传到高空：天空做背景，第一人称手持剑高对比入镜；同时避开卡进树叶的暗场景
            mc.getConnection().sendCommand("tp @s ~ 200 ~");
            diag();
        } else if (tick == 120) {
            mc.player.setXRot(-4.0F);   // 基本平视，让右下角手持剑露出
            queueWindow("sky_hand_a");
        } else if (tick == 150) {
            queueWindow("sky_hand_b");
        } else if (tick == 180) {
            // 离屏姿态图作为朝向自检的辅助（窗口无关）
            queueOffscreen("pose_hand");
        } else if (tick == 210) {
            queueOffscreen("pose_gui");
        } else if (tick == 230) {
            // 代码动画：大幅旋转后离屏取证，证明 setAnimation 改变了姿态
            queueOffscreen("code_anim");
        } else if (tick >= 270 && offPending < 0 && winPending < 0) {
            done = true;
            System.out.println("[consumermod-dev] 自动取证完成，可关闭客户端");
        }
    }

    private static void queueOffscreen(String name) {
        offName = name;
        offPending = 2;   // 等 2 帧确保已在渲染阶段
    }

    private static void queueWindow(String name) {
        winName = name;
        winPending = 2;
    }

    /** 把网格加载状态打到日志，判断到底是“没加载”还是“加载了但变换不对”。 */
    private static void diag() {
        try {
            var mgr = ObjMeshLib.meshes();
            var rl = ConsumerModClient.SWORD_MODEL;
            var geom = mgr.geometry(rl);
            var inst = ConsumerModClient.shared();
            System.out.println("[consumermod-dev] isLoaded=" + mgr.isLoaded(rl)
                    + " failed=" + mgr.failedMeshes()
                    + " geomNull=" + (geom == null)
                    + " instHasGeom=" + inst.hasGeometry()
                    + " clips=" + inst.clipNames()
                    + " playing=" + inst.currentClip()
                    + " bounds=" + inst.bounds());
        } catch (Throwable t) {
            System.out.println("[consumermod-dev] 诊断异常：" + t);
        }
    }

    @SubscribeEvent
    public void onRenderLevel(RenderLevelStageEvent event) {
        if (event.getStage() != RenderLevelStageEvent.Stage.AFTER_PARTICLES) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        if (offPending > 0 && --offPending == 0) {
            grabOffscreen(mc, offName);
        }
        // 窗口截图不能在此抓：第一人称手持物品是关卡渲染之后才画的，此刻主帧缓冲里还没有手。
        // 倒计时到点只置标志，真正抠图放到同帧的 RenderGuiEvent.Post（手 + 物品 + HUD 都已入缓冲）。
        if (winPending > 0 && --winPending == 0) {
            winGrabNextGui = true;
        }
    }

    /** GUI 之后：主帧缓冲已含第一人称手持物品，此时抓才是玩家真正看到的那一帧。 */
    @SubscribeEvent
    public void onRenderGui(RenderGuiEvent.Post event) {
        if (!winGrabNextGui) {
            return;
        }
        winGrabNextGui = false;
        grabWindow(Minecraft.getInstance(), winName);
    }

    /**
     * 离屏：把「实例 + 指定姿态」画进自建 {@link RenderTarget}，用正交相机取景，
     * 完全不依赖游戏窗口，所以窗口黑屏 / 失焦 / 1×1 都能出图。
     */
    private static void grabOffscreen(Minecraft mc, String name) {
        ObjInstance inst = ConsumerModClient.shared();
        if (inst == null || !inst.hasGeometry()) {
            System.out.println("[consumermod-dev] 离屏跳过：实例无网格");
            return;
        }
        boolean codeAnim = "code_anim".equals(name);
        if (codeAnim) {
            applyCodeAnimProbe(inst);
        }
        // 与 SwordItemRenderer 同一套自动姿态，便于离屏核对 forDisplay 数学
        boolean gui = name.endsWith("gui");
        ItemDisplayContext ctx = gui
                ? ItemDisplayContext.GUI
                : ItemDisplayContext.FIRST_PERSON_RIGHT_HAND;
        ObjItemPose pose = ObjItemPose.forDisplay(ctx, inst.bounds(), ObjItemPose.GripEnd.MAX_Y);
        // 离屏不在 renderByItem 语境里，没有原版 -0.5 需要抵消，关掉它以免整体偏移半格
        pose = pose.toBuilder().neutralizeVanillaOffset(false).build();

        RenderTarget main = mc.getMainRenderTarget();
        Matrix4f savedProj = new Matrix4f(RenderSystem.getProjectionMatrix());
        RenderTarget off = new TextureTarget(OFF, OFF, true, true);
        off.setClearColor(0.10F, 0.10F, 0.13F, 1.0F);
        try {
            off.bindWrite(true);
            // 正交相机：以原点为中心，覆盖约 1.2 格；yDown=true 贴合 MC 屏幕坐标
            RenderSystem.setProjectionMatrix(
                    new Matrix4f().ortho(-0.6F, 0.6F, -0.6F, 0.6F, -10.0F, 10.0F, true),
                    VertexSorting.ORTHOGRAPHIC_Z);

            PoseStack ps = new PoseStack();
            ps.setIdentity();
            // 姿态把「锚点」放到原点：手持用 anchorTop（柄端在原点、剑身向上），
            // 这里再往下挪半条剑身，让整把剑大致落进画面中央
            ps.translate(0.0F, gui ? 0.0F : -0.30F, 0.0F);
            ps.mulPose(Axis.XP.rotationDegrees(6.0F));   // 轻微俯角，露出一点立体感
            pose.apply(ps, inst.bounds());
            inst.setInterpolation(1.0F);

            MultiBufferSource.BufferSource buffers = mc.renderBuffers().bufferSource();
            inst.render(ps, buffers, ObjMeshRenderer.FULL_BRIGHT_LIGHT, OverlayTexture.NO_OVERLAY);
            buffers.endBatch();

            NativeImage img = Screenshot.takeScreenshot(off);
            write(img, name, "离屏");
        } catch (Throwable t) {
            System.out.println("[consumermod-dev] 离屏取证失败：" + t);
        } finally {
            RenderSystem.setProjectionMatrix(savedProj, VertexSorting.DISTANCE_TO_ORIGIN);
            main.bindWrite(false);
        }
    }

    /** 窗口截图：framebuffer 正常时抓真实第一人称画面；塌成 1×1 就跳过。 */
    private static void grabWindow(Minecraft mc, String name) {
        RenderTarget main = mc.getMainRenderTarget();
        int w = main.width;
        int h = main.height;
        System.out.println("[consumermod-dev] 窗口 framebuffer=" + mc.getWindow().getWidth() + "x" + mc.getWindow().getHeight()
                + " 主渲染目标=" + w + "x" + h);
        if (w < 320 || h < 240) {
            System.out.println("[consumermod-dev] 窗口目标过小（失焦/最小化），跳过窗口截图，仅用离屏取证");
            return;
        }
        try {
            NativeImage img = Screenshot.takeScreenshot(main);
            write(img, name, "窗口");
        } catch (Throwable t) {
            System.out.println("[consumermod-dev] 窗口截图失败：" + t);
        }
    }

    /** 绑定一段代码构建的动画并采样到中间帧，供离屏对比。 */
    private static void applyCodeAnimProbe(ObjInstance inst) {
        try {
            var geom = inst.geometry();
            var embedded = geom == null ? null : geom.embeddedAnimation();
            var skeleton = embedded != null ? embedded.skeleton() : net.objmeshlib.api.anim.Skeleton.SINGLE_ROOT;
            String bone = skeleton.boneCount() > 1 ? skeleton.boneName(1) : "root";
            var anim = net.objmeshlib.api.anim.AnimationBuilder
                    .of(net.objmeshlib.api.ObjMeshLib.id("consumermod:anims/code_probe"), skeleton)
                    .clip("tilt", 1.0F, true, clipCfg -> clipCfg.bone(bone, trackCfg -> trackCfg
                            .rotationEuler(0.0F, 0, 0, 0)
                            .rotationEuler(0.5F, 0, 0, 70)
                            .rotationEuler(1.0F, 0, 0, 0)))
                    .build();
            inst.setAnimation(anim).play("tilt").setTime(0.5F);
            inst.update(0.0F);
            System.out.println("[consumermod-dev] code_anim bound bone=" + bone
                    + " clip=" + inst.currentClip()
                    + " time=" + inst.animationTime());
        } catch (Throwable t) {
            System.out.println("[consumermod-dev] code_anim 绑定失败：" + t);
        }
    }

    private static void write(NativeImage img, String name, String tag) {
        try {
            File dir = new File("screenshots");
            dir.mkdirs();
            File out = new File(dir, name + ".png");
            img.writeToFile(out);
            System.out.println("[consumermod-dev] " + tag + "截图已保存（" + img.getWidth() + "x" + img.getHeight() + "）："
                    + out.getAbsolutePath());
        } catch (Throwable t) {
            System.out.println("[consumermod-dev] " + tag + "截图写盘失败：" + t);
        } finally {
            img.close();
        }
    }
}
