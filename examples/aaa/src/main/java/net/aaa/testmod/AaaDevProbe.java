package net.aaa.testmod;

import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.level.block.state.BlockState;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.common.NeoForge;
import net.objmeshlib.api.ObjInstance;
import net.objmeshlib.api.ObjMeshLib;
import net.objmeshlib.api.ObjMeshManager;
import net.objmeshlib.api.mesh.ObjGeometry;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

/**
 * 仅开发期（-Daaa.dev.shot=true）的验收序列：摆方块 → 截图 → 删模型文件重载（验收 D）
 * → 还原并连续两次重载（验收 E）→ 动画取证（摆 anim 方块，多帧截图验证在动、
 * stop/play 切换、重载换代后动画仍在）。不属于接入示例，正式使用方不需要。
 */
public final class AaaDevProbe {
    private static int tick;
    private static boolean done;
    private static int stage = 10;
    private static Path objFile;
    private static Path objBackup;

    private AaaDevProbe() {
    }

    public static void register() {
        NeoForge.EVENT_BUS.register(new AaaDevProbe());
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
        switch (stage) {
            case 10 -> {
                if (tick >= 60) {
                    locateFiles(mc);
                    place(mc);
                    stage = 20;
                }
            }
            case 20 -> {
                if (tick >= 120) {
                    survey(mc);
                    diag("baseline");
                    shot(mc, "aaa_a_baseline");
                    stage = 30;
                }
            }
            case 30 -> {   // 验收 D：删掉 OBJ 文件后重载（重载进度屏走完才截图，否则只拍到 Mojang 读条面）
                if (tick >= 150) {
                    if (objFile != null && objBackup != null) {
                        move(objFile, objBackup);
                        mc.execute(() -> mc.reloadResourcePacks());
                        System.out.println("[aaa-dev] temporarily removed " + objFile.getFileName() + " and reloaded");
                    }
                    stage = 40;
                }
            }
            case 40 -> {
                if (tick >= 330) {
                    diag("after-delete-reload");
                    shot(mc, "aaa_d_missing_after_delete");
                    stage = 50;
                }
            }
            case 50 -> {   // 还原 + 第一次重载
                if (tick >= 360) {
                    if (objFile != null && objBackup != null) {
                        move(objBackup, objFile);
                        mc.execute(() -> mc.reloadResourcePacks());
                        System.out.println("[aaa-dev] restored file and triggered recovery reload #1");
                    }
                    stage = 60;
                }
            }
            case 60 -> {
                if (tick >= 530) {
                    diag("after-restore-reload1");
                    mc.execute(() -> mc.reloadResourcePacks());      // 第 2 次连续重载
                    System.out.println("[aaa-dev] triggered consecutive reload #2");
                    stage = 70;
                }
            }
            case 70 -> {
                if (tick >= 700) {
                    diag("after-restore-reload2");
                    shot(mc, "aaa_e_after_two_reloads");
                    stage = 80;
                }
            }
            case 80 -> {   // 静态 A/B/D/E 取证完成，转入动画取证
                if (tick >= 760) {
                    diag("final");
                    stage = 90;
                }
            }
            case 90 -> {
                if (tick >= 800) {
                    placeAnim(mc);
                    stage = 95;
                }
            }
            case 95 -> {   // working 循环 4 秒：t0 / +2s / +4s 三帧，帧间像素差就是“在动”的证据
                if (tick >= 860) {
                    diagAnim("anim-baseline");
                    shot(mc, "aaa_anim_t0");
                    stage = 100;
                }
            }
            case 100 -> {
                if (tick >= 940) {
                    shot(mc, "aaa_anim_t2");
                    stage = 110;
                }
            }
            case 110 -> {
                if (tick >= 1020) {
                    shot(mc, "aaa_anim_t4");
                    stage = 120;
                }
            }
            case 120 -> {  // stop() 应回绑定姿态：后续两帧应与运动帧不同且彼此相同
                if (tick >= 1060) {
                    if (AaaClient.AaaBlockRenderer.lastAnim != null) {
                        AaaClient.AaaBlockRenderer.lastAnim.stop();
                    }
                    diagAnim("anim-stopped");
                    stage = 125;
                }
            }
            case 125 -> {
                if (tick >= 1120) {
                    shot(mc, "aaa_anim_stopped");
                    if (AaaClient.AaaBlockRenderer.lastAnim != null) {
                        AaaClient.AaaBlockRenderer.lastAnim.play(AaaClient.ANIM_CLIP);
                    }
                    stage = 130;
                }
            }
            case 130 -> {  // 重载 → generation +1，动画缓存换代；player() 应自动重建并把剪辑接回去
                if (tick >= 1160) {
                    mc.execute(() -> mc.reloadResourcePacks());
                    System.out.println("[aaa-dev] reload triggered (animation cache generation bump)");
                    stage = 140;
                }
            }
            case 140 -> {
                if (tick >= 1330) {
                    diagAnim("anim-after-reload");
                    shot(mc, "aaa_anim_reload_t0");
                    stage = 150;
                }
            }
            case 150 -> {
                if (tick >= 1410) {
                    shot(mc, "aaa_anim_reload_t2");
                    stage = 160;
                }
            }
            case 160 -> {
                if (tick >= 1450) {
                    diagAnim("anim-final");
                    done = true;
                    System.out.println("[aaa-dev] animation evidence collection done, client can be closed");
                }
            }
            default -> {   // 超时兜底：序列卡住也能退出
                if (tick >= 2200) {
                    diagAnim("timeout-fallback");
                    done = true;
                }
            }
        }
    }

    /** 从资源管理器拿到模型文件的真实磁盘路径（开发期是目录资源包）。 */
    private static void locateFiles(Minecraft mc) {
        String rel = "build/resources/main/assets/aaa/models/block/foo.obj";
        java.util.List<Path> roots = new java.util.ArrayList<>();
        roots.add(Path.of("").toAbsolutePath());
        roots.add(Path.of("..").toAbsolutePath());
        try {
            roots.add(new File(AaaMod.class.getProtectionDomain().getCodeSource().getLocation().toURI())
                    .toPath());
        } catch (Throwable ignored) {
        }
        for (Path root : roots) {
            Path cursor = root;
            for (int depth = 0; cursor != null && depth < 8; depth++, cursor = cursor.getParent()) {
                Path candidate = cursor.resolve(rel);
                if (Files.isRegularFile(candidate)) {
                    objFile = candidate;
                    objBackup = candidate.resolveSibling("foo.obj.probe_bak");
                    System.out.println("[aaa-dev] located model file=" + objFile);
                    return;
                }
            }
        }
        System.out.println("[aaa-dev] cannot locate foo.obj on disk, skip acceptance D/E");
    }

    /** 客户端本地摆方块（BE 同步生成），并把视角对准它们。 */
    private static void place(Minecraft mc) {
        BlockPos feet = mc.player.blockPosition();
        BlockPos p1 = feet.north(5).west(2);
        BlockPos p2 = p1.east(4);
        mc.level.setBlockAndUpdate(p1, AaaMod.FOO.get().defaultBlockState());
        mc.level.setBlockAndUpdate(p2, AaaMod.BAR.get().defaultBlockState());
        // 摆在空中，不开创造飞行的话玩家会掉下去，导致后半程两个方块离开视锥（ber 不再被调）
        mc.player.getAbilities().mayfly = true;
        mc.player.getAbilities().flying = true;
        mc.player.onUpdateAbilities();
        mc.player.moveTo(p1.getX() + 3.0, p1.getY() + 1.0, p1.getZ() + 8.0, 180.0F, 12.0F);
        System.out.println("[aaa-dev] placed foo(OBJ)@" + p1 + " bar(JSON)@" + p2
                + " cam=" + mc.player.getX() + "," + mc.player.getY() + "," + mc.player.getZ());
    }

    /** 扫一围非原版方块，用于确认画面里出现的其它立方到底是谁放的（仅取证）。 */
    private static void survey(Minecraft mc) {
        BlockPos feet = mc.player.blockPosition();
        int shown = 0;
        for (int dx = -14; dx <= 14 && shown < 24; dx++) {
            for (int dz = -14; dz <= 14 && shown < 24; dz++) {
                for (int dy = -8; dy <= 8 && shown < 24; dy++) {
                    BlockPos p = feet.offset(dx, dy, dz);
                    BlockState state = mc.level.getBlockState(p);
                    if (state.isAir()) {
                        continue;
                    }
                    String namespace = BuiltInRegistries.BLOCK.getKey(state.getBlock()).getNamespace();
                    if (namespace.equals("minecraft")) {
                        continue;
                    }
                    System.out.println("[aaa-dev] survey " + p + " -> " + namespace + ":"
                            + BuiltInRegistries.BLOCK.getKey(state.getBlock()).getPath()
                            + " renderShape=" + state.getRenderShape());
                    shown++;
                }
            }
        }
        System.out.println("[aaa-dev] survey done, non-vanilla blocks=" + shown);
    }

    private static void diag(String tag) {
        ObjMeshManager mgr = ObjMeshLib.meshes();
        ObjGeometry foo = mgr.geometry(AaaClient.FOO_MODEL);
        ObjGeometry bar = mgr.geometry(AaaClient.BAR_MODEL);
        System.out.println("[aaa-dev] " + tag
                + " | registered=" + mgr.registeredMeshes().size()
                + " loaded=" + mgr.loadedMeshes().size()
                + " failed=" + mgr.failedMeshes()
                + " foo=" + describe(foo) + " bar=" + describe(bar)
                + " fooBounds=" + bounds(AaaClient.FOO_MODEL) + " barBounds=" + bounds(AaaClient.BAR_MODEL)
                + " | uploadedMeshes=" + mgr.uploadedMeshCount()
                + " uploadedTris=" + mgr.uploadedTriangles()
                + " uploadedBytes=" + mgr.uploadedBytes()
                + " generation=" + mgr.generation()
                + " berCalls=" + AaaClient.AaaBlockRenderer.RENDER_CALLS.get());
    }

    private static String describe(ObjGeometry g) {
        return g == null ? "null" : (g.isMissing() ? "missing" : g.groups().size() + "groups/" + g.vertexCount() + "v");
    }

    /** 取当前缓存网格的包围盒（不走实例，避免污染取证计数）。 */
    private static String bounds(net.minecraft.resources.ResourceLocation id) {
        ObjGeometry g = ObjMeshLib.meshes().geometry(id);
        return g == null || g.isMissing() ? "null" : g.bounds().toString();
    }

    /** 摆动画方块（bbmodel）：与 foo/bar 同一排（z 北 5），相机不动即可同框。 */
    private static void placeAnim(Minecraft mc) {
        BlockPos feet = mc.player.blockPosition();
        BlockPos p = feet.north(5);
        mc.level.setBlockAndUpdate(p, AaaMod.ANIM.get().defaultBlockState());
        System.out.println("[aaa-dev] placed anim(bbmodel)@" + p);
    }

    /** 动画诊断：几何侧（骨骼/剪辑） + 实例侧（当前剪辑/动画时间） + 管理器换代。 */
    private static void diagAnim(String tag) {
        ObjMeshManager mgr = ObjMeshLib.meshes();
        ObjGeometry anim = mgr.geometry(AaaClient.ANIM_MODEL);
        String geo = anim == null ? "null" : (anim.isMissing() ? "missing"
                : "groups=" + anim.groups().size() + " v=" + anim.vertexCount()
                + " hasAnim=" + anim.hasAnimation()
                + " bones=" + (anim.embeddedAnimation() == null ? -1
                        : anim.embeddedAnimation().skeleton().boneCount()));
        ObjInstance inst = AaaClient.AaaBlockRenderer.lastAnim;
        String instStr = inst == null ? "no-render-yet"
                : "hasAnim=" + inst.hasAnimation() + " clips=" + inst.clipNames()
                + " current=" + inst.currentClip()
                + " t=" + String.format("%.2f", inst.animationTime());
        System.out.println("[aaa-dev] " + tag
                + " | animGeo=" + geo
                + " | inst=" + instStr
                + " | registeredAnims=" + mgr.registeredAnimations().size()
                + " loadedAnims=" + mgr.loadedAnimations().size()
                + " generation=" + mgr.generation()
                + " failed=" + mgr.failedMeshes()
                + " berCalls=" + AaaClient.AaaBlockRenderer.RENDER_CALLS.get());
    }

    private static void move(Path from, Path to) {
        try {
            Files.move(from, to, StandardCopyOption.REPLACE_EXISTING);
        } catch (Throwable t) {
            System.out.println("[aaa-dev] file move failed: " + t);
        }
    }

    private static void shot(Minecraft mc, String name) {
        var target = mc.getMainRenderTarget();
        if (target.width < 320 || target.height < 240) {
            System.out.println("[aaa-dev] render target too small " + target.width + "x" + target.height + ", skip shot");
            return;
        }
        mc.execute(() -> {
            try (com.mojang.blaze3d.platform.NativeImage img = Screenshot.takeScreenshot(mc.getMainRenderTarget())) {
                File dir = new File("screenshots");
                dir.mkdirs();
                img.writeToFile(new File(dir, name + ".png"));
                System.out.println("[aaa-dev] screenshot saved: " + new File(dir, name + ".png").getAbsolutePath());
            } catch (Throwable t) {
                System.out.println("[aaa-dev] screenshot failed: " + t);
            }
        });
    }
}
