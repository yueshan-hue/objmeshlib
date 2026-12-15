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
 * stop/play 切换、重载换代后动画仍在）→ GeckoLib 通路取证（摆 coffin 方块，
 * .geo.json 出骨架 + 配对 .animation.json 出剪辑）：先实时推进一轮，再用
 * pause()+setTime() 把 open 的 0.6/1.05/1.5s 与 close 的 0.5/1.0s 逐一定格截图，
 * 并把 lid 骨骼的局部欧拉角/位移打到日志，与关键帧手算值对照。
 * 不属于接入示例，正式使用方不需要。
 */
public final class AaaDevProbe {
    private static int tick;
    private static boolean done;
    /** 取证完成后自行关客户端的倒计时；-1 表示不关。留着会占住 run/saves 的目录锁，下一轮 quickPlay 直接失败。 */
    private static int quitCountdown = -1;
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
        Minecraft mc = Minecraft.getInstance();
        if (done) {
            if (quitCountdown >= 0 && ++quitCountdown > 40) {
                quitCountdown = -1;
                System.out.println("[aaa-dev] shutting client down to release the world lock");
                mc.stop();
            }
            return;
        }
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
                    stage = 170;
                }
            }
            // —— GeckoLib 通路（coffin.geo.json + coffin.animation.json）——
            case 170 -> {   // 先自播一轮，证明「实时推进」这条链是通的
                if (tick >= 1470) {
                    placeCoffin(mc);
                    stage = 172;
                }
            }
            case 172 -> {
                if (tick >= 1482) {   // 0.6s：open 的前段，位移在动、旋转还未起
                    diagGeo("geo-free");
                    stage = 173;
                }
            }
            // 之后全部 pause()+setTime() 定格取相位：截图与关键帧手算值一一对得上
            case 173 -> {
                if (tick >= 1492) {
                    freeze(AaaClient.AaaBlockRenderer.lastGeo, 0.60F);
                    diagGeo("geo-p060");
                    shot(mc, "aaa_geo_p060");
                    stage = 174;
                }
            }
            case 174 -> {
                if (tick >= 1502) {
                    freeze(AaaClient.AaaBlockRenderer.lastGeo, 1.05F);
                    diagGeo("geo-p105");
                    shot(mc, "aaa_geo_p105");
                    stage = 176;
                }
            }
            case 176 -> {   // 末帧：hold_on_last_frame 应钉在 rot z=-50 / pos=(3,-19,0)
                if (tick >= 1512) {
                    freeze(AaaClient.AaaBlockRenderer.lastGeo, 1.50F);
                    diagGeo("geo-p150");
                    shot(mc, "aaa_geo_p150");
                    stage = 178;
                }
            }
            case 178 -> {   // 运行时换剪辑：close 中段（手算 rot z≈-0.12 / pos y≈0.50）
                if (tick >= 1522) {
                    ObjInstance lid = AaaClient.AaaBlockRenderer.lastGeo;
                    if (lid != null) {
                        lid.play("animation.coffin_close");
                    }
                    freeze(lid, 0.50F);
                    diagGeo("geo-c050");
                    shot(mc, "aaa_geo_c050");
                    stage = 180;
                }
            }
            case 180 -> {   // close 末帧回到闭合（手算 rot/pos 全 0）
                if (tick >= 1532) {
                    freeze(AaaClient.AaaBlockRenderer.lastGeo, 1.00F);
                    diagGeo("geo-c100");
                    shot(mc, "aaa_geo_close");
                    stage = 160;
                }
            }
            case 160 -> {
                if (tick >= 1450) {
                    diagAnim("anim-final");
                    done = true;
                    quitCountdown = 0;
                    System.out.println("[aaa-dev] animation evidence collection done, client can be closed");
                }
            }
            default -> {   // 超时兜底：序列卡住也能退出
                if (tick >= 2200) {
                    diagAnim("timeout-fallback");
                    done = true;
                    quitCountdown = 0;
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

    /** 摆 GeckoLib 通路方块：单独把相机给对齐，棺材比原先生成的方块宽得多。 */
    private static void placeCoffin(Minecraft mc) {
        BlockPos p = mc.player.blockPosition().north(5).west(9);
        mc.level.setBlockAndUpdate(p, AaaMod.COFFIN.get().defaultBlockState());
        mc.player.moveTo(p.getX() + 1.5, p.getY() + 6.0, p.getZ() + 14.0, 180.0F, 20.0F);
        System.out.println("[aaa-dev] placed coffin(geo+animation)@" + p
                + " cam=" + mc.player.getX() + "," + mc.player.getY() + "," + mc.player.getZ());
    }

    /**
     * GeckoLib 通路取证：骨架只能来自几何的 {@code bones[]}，剪辑只能来自配对动画，
     * 两边都打到日志才能证明「嫁接」而不是「各自为政」。
     */
    private static void diagGeo(String tag) {
        ObjMeshManager mgr = ObjMeshLib.meshes();
        ObjGeometry geo = mgr.geometry(AaaClient.COFFIN_MODEL);
        String geoStr = geo == null ? "null" : (geo.isMissing() ? "missing"
                : "groups=" + geo.groups().size() + " v=" + geo.vertexCount()
                + " hasAnim=" + geo.hasAnimation()
                + " bones=" + (geo.embeddedAnimation() == null ? -1
                        : geo.embeddedAnimation().skeleton().boneCount()));
        net.objmeshlib.api.anim.AnimationResource coffin = mgr.animation(AaaClient.COFFIN_ANIM);
        String coffinStr = coffin == null ? "null"
                : "bones=" + coffin.skeleton().boneCount() + " clips=" + coffin.clipNames()
                + " open[" + describeClip(coffin.clip("animation.coffin_open"))
                + "] close[" + describeClip(coffin.clip("animation.coffin_close")) + "]";
        // chest 不摆放，只用来验 pre/post 把手、乱序关键帧与 animation.<对象>.<剪辑> 的短名映射
        net.objmeshlib.api.anim.AnimationResource chest = mgr.animation(AaaClient.CHEST_ANIM);
        String chestStr = chest == null ? "null"
                : "bones=" + chest.skeleton().boneCount() + " clips=" + chest.clipNames()
                + " opening[" + describeClip(chest.clip("animation.chest.opening"))
                + "] short-closing[" + describeClip(chest.clip("closing")) + "]";
        ObjInstance inst = AaaClient.AaaBlockRenderer.lastGeo;
        String instStr = inst == null ? "no-render-yet"
                : "hasAnim=" + inst.hasAnimation() + " clips=" + inst.clipNames()
                + " current=" + inst.currentClip()
                + " t=" + String.format("%.2f", inst.animationTime())
                + " lid[" + describePose(inst, "lid") + "]";
        System.out.println("[aaa-dev] " + tag
                + " | coffinGeo=" + geoStr
                + " | coffinAnim=" + coffinStr
                + " | chestAnim=" + chestStr
                + " | inst=" + instStr
                + " | registeredAnims=" + mgr.registeredAnimations().size()
                + " loadedAnims=" + mgr.loadedAnimations().size()
                + " generation=" + mgr.generation()
                + " failed=" + mgr.failedMeshes()
                + " berCalls=" + AaaClient.AaaBlockRenderer.RENDER_CALLS.get());
    }

    /** 定格到指定秒：先暂停（{@code update} 不再推进），再 setTime 当场重算姿态。 */
    private static void freeze(ObjInstance inst, float seconds) {
        if (inst == null) {
            return;
        }
        inst.pause();
        inst.setTime(seconds);
    }

    /**
     * 定格姿态取证：把 {@code bone} 的局部欧拉角与局部位移打出来，与
     * {@code coffin.animation.json} 关键帧的手算线性插值值对照；对得上才说明
     * 「轴序 XYZ + 符号 + position 是绕 pivot 的增量」这三条都成立。
     */
    private static String describePose(ObjInstance inst, String bone) {
        net.objmeshlib.api.anim.SkeletonPose pose = inst.pose();
        int i = pose.skeleton().boneIndex(bone);
        if (i < 0) {
            return "<no " + bone + ">";
        }
        org.joml.Vector3f e = net.objmeshlib.api.math.ObjMath.quaternionToEulerDegrees(pose.rotation(i));
        org.joml.Vector3f t = pose.translation(i);
        org.joml.Vector3f p = pose.skeleton().bindPivot(i);
        return String.format(java.util.Locale.ROOT,
                "rot=(%.2f,%.2f,%.2f) pos=(%.2f,%.2f,%.2f) pivot=(%.1f,%.1f,%.1f)",
                e.x, e.y, e.z, t.x, t.y, t.z, p.x, p.y, p.z);
    }

    /** 剪辑摘要：时长 / 循环 / 轨道数 / 关键帧总数（关键帧全丢时 keys 会明显偏小）。 */
    private static String describeClip(net.objmeshlib.api.anim.AnimationClip clip) {
        if (clip == null) {
            return "none";
        }
        int keys = 0;
        for (net.objmeshlib.api.anim.BoneTrack track : clip.tracks()) {
            keys += track.keyCount();
        }
        return "dur=" + String.format("%.2f", clip.durationSeconds())
                + " loop=" + clip.loop() + " tracks=" + clip.tracks().size() + " keys=" + keys;
    }

    /** 动画诊断：几何侧（骨骼/剪辑）+ 实例侧（当前剪辑/动画时间）+ 管理器换代。 */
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
