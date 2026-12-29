package net.aaa.testmod;

import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.MobSpawnType;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.AABB;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.common.NeoForge;
import net.objmeshlib.api.render.ObjLivingEntityRenderer;
import org.joml.Matrix4f;

import java.io.File;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/**
 * 仅开发期（{@code -PabTest} → {@code -Daaa.dev.ab=true}）的实体桥 A/B 取证序列。
 *
 * <p>做法：同一片空地上并排放三只 {@link AbTestMob}——GeckoLib 渲染器一只、本桥 geo 一只、
 * 本桥 bbmodel 一只；每只的姿态由本探针<b>逐帧写死</b>（{@link #applyPose}），然后逐相位定格：
 * 朝北 / 朝南 / 朝西 / 朝东 / 行走带 yaw 插值 / 死亡倒地四档 / 幼体缩放。
 *
 * <p>每个相位出两条硬证据，都不靠肉眼看图：
 * <ol>
 *     <li>{@link #dumpMatrices}：把两边的模型矩阵（抓取点同为 GL 的
 *         {@code modelRenderTranslations}）取 3×3 线性部分逐元素相减，附最大值。
 *         相机旋转对两边是同一个，线性部分相等即等价于「本地方正链」相等；
 *         平移列含两只怪各自的世界坐标，故不参与判定。</li>
 *     <li>{@link #dumpMirror}：本桥 {@code lastRenderMatrix · lastModelMatrix⁻¹} 应为
 *         {@code diag(-1,1,1)}（geo 通路）或单位阵（bbmodel 通路），逐元素核对。</li>
 * </ol>
 * 另外 {@link #hashAssets} 会把两份 coffin 几何的 SHA-256 打出来，坐实「同一份文件」。
 * 截图只是留档给人复核，判定以上面两条为准。
 */
public final class AbTestProbe {
    /** 与 {@code AaaDevProbe} 同套路：刻数、阶段、收尾放掉存档锁的倒计时。 */
    private static int tick;
    private static int stage = 10;
    private static boolean done;
    private static int quitCountdown = -1;
    /** 两只对照怪之间的 X 间距（格）。同 Y/Z，只有位置不同，所以线性部分仍可比。 */
    private static final double GAP = 4.0D;
    /** bbmodel 那只再往右挪这么多，免得跟 coffin 重叠。 */
    private static final double BB_OFFSET = 6.0D;
    /**
     * 同位单飞时把不当主角的那只往东挪这么远：够出画面（相机在目标点东侧 5 格、朝正北，
     * 有 35° 半视角），又仍在 {@code clientTrackingRange(64)} 内，不会被取消跟踪。 */
    private static final double HIDE = 60.0D;

    private static volatile UUID glId;
    private static volatile UUID objId;
    private static volatile UUID bbId;
    private static boolean spawned;
    /** 客户端侧按 UUID 找回来的三只实体（{@code ClientLevel} 没有 getEntity(UUID)，只能扫）。 */
    private static AbTestMob glMob;
    private static AbTestMob objMob;
    private static AbTestMob bbMob;
    /** GL 那只的出生点，{@link #soloGl}/{@link #soloObj} 要把两只轮流摆回同一个点上。 */
    private static double px;
    private static double py;
    private static double pz;
    /** 同位对比用的截图区域（native 像素，以 854x480 窗口为准）。 */
    static final int SOLO_X = 206;
    static final int SOLO_Y = 262;
    static final int SOLO_W = 190;
    static final int SOLO_H = 150;

    // —— 当前相位（每个客户端刻都写进三只客户端实体）——
    private static float yaw;
    private static float yawLag;       // yBodyRotO = yaw - yawLag，制造帧间插值
    private static float walkStep;     // walkAnimation.update(amount, 1)
    private static int deathTime;
    private static boolean baby;

    private AbTestProbe() {
    }

    public static void register() {
        NeoForge.EVENT_BUS.register(new AbTestProbe());
    }

    @SubscribeEvent
    public void onClientTick(ClientTickEvent.Post event) {
        Minecraft mc = Minecraft.getInstance();
        if (done) {
            if (quitCountdown >= 0 && ++quitCountdown > 40) {
                quitCountdown = -1;
                System.out.println("[ab] shutting client down to release the world lock");
                mc.stop();
            }
            return;
        }
        if (mc.player == null || mc.level == null || mc.getConnection() == null) {
            return;
        }
        tick++;
        applyPose(mc);
        switch (stage) {
            case 10 -> {
                if (tick >= 60) {
                    spawn(mc);
                    aimCamera(mc);
                    hashAssets(mc);
                    stage = 20;
                }
            }
            case 20 -> {
                if (tick >= 90) {   // 等实体同步上来并至少画过一帧
                    if (ready()) {
                        stage = 30;
                    } else if (tick >= 200) {
                        log("entities never showed up client-side: gl=" + glId + " obj=" + objId);
                        finish();
                    }
                }
            }
            // —— 四个朝向：90/270 那一对是「左右镜像」类错误唯一藏不住的观察角度 ——
            case 30 -> {
                if (phase(110, "yaw0_south", () -> pose(0.0F, 0.0F, 0.0F, 0, false))) {
                    stage = 40;
                }
            }
            case 40 -> {
                if (phase(150, "yaw180_north", () -> pose(180.0F, 0.0F, 0.0F, 0, false))) {
                    stage = 50;
                }
            }
            case 50 -> {
                if (phase(190, "yaw90_west", () -> pose(90.0F, 0.0F, 0.0F, 0, false))) {
                    stage = 60;
                }
            }
            case 60 -> {
                if (phase(230, "yaw270_east", () -> pose(270.0F, 0.0F, 0.0F, 0, false))) {
                    stage = 70;
                }
            }
            // —— 行走 + body yaw 帧间插值（yBodyRotO != yBodyRot）——
            case 70 -> {
                if (phase(270, "walk_interp", () -> pose(45.0F, 30.0F, 0.35F, 0, false))) {
                    stage = 80;
                }
            }
            // —— 死亡倒地四档：Rz(min(sqrt(p),1)*90) 的四个取样点 ——
            case 80 -> {
                if (phase(310, "death01", () -> pose(180.0F, 0.0F, 0.0F, 1, false))) {
                    stage = 90;
                }
            }
            case 90 -> {
                if (phase(350, "death06", () -> pose(180.0F, 0.0F, 0.0F, 6, false))) {
                    stage = 100;
                }
            }
            case 100 -> {
                if (phase(390, "death12", () -> pose(180.0F, 0.0F, 0.0F, 12, false))) {
                    stage = 110;
                }
            }
            case 110 -> {
                if (phase(430, "death20", () -> pose(180.0F, 0.0F, 0.0F, 20, false))) {
                    stage = 120;
                }
            }
            // —— 幼体缩放（getScale() 那一步）——
            case 120 -> {
                if (phase(470, "baby_scale", () -> pose(180.0F, 0.0F, 0.0F, 0, true))) {
                    stage = 130;
                }
            }
            // —— bbmodel 那只：单独看它自己的 ModelSpace override ——
            case 130 -> {
                if (tick >= 510) {
                    dumpMirror("bb_modelspace", AaaAbTestRender.lastBb);
                    dumpMesh("bb_modelspace");
                    shot(mc, "ab_13_bb_modelspace");
                    stage = 131;
                }
            }
            // —— 同位单飞：把两只轮流摆到完全相同的坐标，另两只挪出画面。
            //    这样两张截图里目标棺材的相机视角一模一样，规掉了透视视差，
            //    裁剪区直接逐像素比就能判「画出来的是不是同一个东西」。
            case 131 -> {
                if (tick >= 524) {
                    pose(90.0F, 0.0F, 0.0F, 0, false);
                    soloGl();
                    stage = 132;
                }
            }
            case 132 -> {
                if (tick >= 546) {
                    dumpSolo("solo_gl");
                    shot(mc, "ab_solo_gl");
                    stage = 133;
                }
            }
            case 133 -> {
                if (tick >= 556) {
                    soloObj();
                    stage = 134;
                }
            }
            case 134 -> {
                if (tick >= 578) {
                    dumpSolo("solo_obj");
                    shot(mc, "ab_solo_obj");
                    stage = 140;
                }
            }
            case 140 -> {
                if (tick >= 598) {
                    finish();
                }
            }
            default -> {
                if (tick >= 700) {
                    finish();
                }
            }
        }
    }

    /** 一个相位：前 {@code settle} 刻写姿态，再往后取证 + 截图，然后报完成。 */
    private static boolean phase(int settle, String tag, Runnable poseChange) {
        if (tick == settle) {
            poseChange.run();
        }
        if (tick != settle + 12) {
            return false;
        }
        Minecraft mc = Minecraft.getInstance();
        log(tag + " | yaw=" + f(yaw) + " lag=" + f(yawLag) + " walk=" + f(walkStep)
                + " death=" + deathTime + " baby=" + baby + " | " + describeClients(mc));
        dumpMatrices(tag);
        dumpMirror("obj_modelspace", AaaAbTestRender.lastObj);
        shot(mc, "ab_" + tag);
        return true;
    }

    private static void pose(float targetYaw, float targetLag, float step, int death, boolean isBaby) {
        yaw = targetYaw;
        yawLag = targetLag;
        walkStep = step;
        deathTime = death;
        baby = isBaby;
    }

    /**
     * 把当前相位逐帧写进三只客户端实体。
     *
     * <p>必须写在 {@code ClientTickEvent.Post}：世界 tick 里原版 {@code baseTick} 刚把
     * {@code yBodyRotO = yBodyRot}、{@code tickHeadTurn} 又按 0.3 收敛过一次，写完紧接着
     * 这一帧就送去渲染，值才是我们要的那个。
     */
    private static void applyPose(Minecraft mc) {
        for (AbTestMob mob : clients(mc)) {
            if (mob == null) {
                continue;
            }
            mob.setYRot(yaw);
            mob.setXRot(0.0F);
            mob.xRotO = 0.0F;
            mob.yHeadRot = yaw;
            mob.yHeadRotO = yaw;
            mob.yBodyRot = yaw;
            mob.yBodyRotO = yaw - yawLag;
            mob.walkAnimation.update(walkStep, 1.0F);
            mob.deathTime = deathTime;
            mob.setAge(baby ? -200 : 0);
        }
    }

    /** 三格对齐的当前客户端实体；槽位没填上时该格是 null，调用方自己判。 */
    private static List<AbTestMob> clients(Minecraft mc) {
        UUID[] ids = { glId, objId, bbId };
        AbTestMob[] held = { glMob, objMob, bbMob };
        ArrayList<AbTestMob> out = new ArrayList<>(3);
        for (int i = 0; i < 3; i++) {
            AbTestMob mob = held[i] != null && !held[i].isRemoved() ? held[i] : lookup(mc, ids[i]);
            switch (i) {
                case 0 -> glMob = mob;
                case 1 -> objMob = mob;
                default -> bbMob = mob;
            }
            out.add(mob);
        }
        return out;
    }

    private static AbTestMob lookup(Minecraft mc, UUID id) {
        if (id == null) {
            return null;
        }
        for (Entity entity : mc.level.entitiesForRendering()) {
            if (entity instanceof AbTestMob mob && mob.getUUID().equals(id)) {
                return mob;
            }
        }
        return null;
    }

    private static boolean ready() {
        var gl = AaaAbTestRender.lastGl;
        var obj = AaaAbTestRender.lastObj;
        return gl != null && obj != null
                && gl.lastModelMatrix() != null && obj.lastModelMatrix() != null;
    }

    /** 只留 GL 那只在目标点，另两只挪出画面。 */
    private static void soloGl() {
        warp(px, px + HIDE, px + HIDE);
    }

    /** 只留本桥那只在<b>同一个</b>目标点上，另两只挪出画面。 */
    private static void soloObj() {
        warp(px + HIDE, px, px + HIDE);
    }

    /**
     * 三只轮流上台：传送必须走<b>服务端</b>。
     *
     * <p>直改客户端实体会被原版的周期性 teleport 包（{@code ServerEntity} 每 400 刻一次的
     * 防飘移回正）拉回服务端记录的位置，同位对比就作废了；在服务端传送则两边一致。
     */
    private static void warp(double glX, double objX, double bbX) {
        var server = Minecraft.getInstance().getSingleplayerServer();
        if (server == null) {
            log("no integrated server, cannot warp");
            return;
        }
        server.execute(() -> {
            ServerLevel level = server.overworld();
            warp(level, glId, glX);
            warp(level, objId, objX);
            warp(level, bbId, bbX);
        });
    }

    private static void warp(ServerLevel level, UUID id, double x) {
        if (id != null && level.getEntity(id) instanceof AbTestMob mob) {
            mob.teleportTo(x, py, pz);
        }
    }

    private static String posOf(AbTestMob mob) {
        return mob == null ? "none"
                : "pos=" + mob.getX() + "," + mob.getY() + "," + mob.getZ();
    }

    private static void dumpSolo(String tag) {
        log(tag + " | gl{" + posOf(glMob) + "} obj{" + posOf(objMob) + "} bb{" + posOf(bbMob) + "}"
                + " | " + describeClients(Minecraft.getInstance()));
    }

    private static String describeClients(Minecraft mc) {
        StringBuilder sb = new StringBuilder();
        int i = 0;
        for (AbTestMob mob : clients(mc)) {
            sb.append(i++ == 0 ? "" : " / ");
            sb.append(mob == null ? "none" : "age=" + mob.getAge() + " scale=" + f(mob.getScale())
                    + " bodyO=" + f(mob.yBodyRotO) + " body=" + f(mob.yBodyRot)
                    + " walkPos=" + f(mob.walkAnimation.position())
                    + " walkSpd=" + f(mob.walkAnimation.speed()));
        }
        return sb.toString();
    }

    /** 主证据：两边同位抓取点的矩阵，3×3 线性部分逐元素相减。 */
    private static void dumpMatrices(String tag) {
        Matrix4f gl = AaaAbTestRender.lastGl == null ? null : AaaAbTestRender.lastGl.lastModelMatrix();
        Matrix4f obj = AaaAbTestRender.lastObj == null ? null : AaaAbTestRender.lastObj.lastModelMatrix();
        if (gl == null || obj == null) {
            log(tag + " MATRIX n/a gl=" + (gl != null) + " obj=" + (obj != null));
            return;
        }
        float[] a = linear(gl);
        float[] b = linear(obj);
        float max = 0.0F;
        StringBuilder each = new StringBuilder();
        for (int i = 0; i < 9; i++) {
            float d = Math.abs(a[i] - b[i]);
            max = Math.max(max, d);
            each.append(i == 0 ? "" : ",").append(f(d));
        }
        log(tag + " | linear maxdiff=" + f(max) + " each=[" + each + "]");
        log(tag + " | glLin=[" + join(a) + "]");
        log(tag + " | objLin=[" + join(b) + "]");
        log(tag + " | glPos=[" + f(gl.get(3, 0)) + "," + f(gl.get(3, 1)) + "," + f(gl.get(3, 2)) + "]"
                + " objPos=[" + f(obj.get(3, 0)) + "," + f(obj.get(3, 1)) + "," + f(obj.get(3, 2)) + "]");
    }

    /**
     * 本桥实际施加的那次镜像：{@code after = before · diag(-1,1,1)}，
     * 即 joml 的<b>第 0 列</b>取负、其余三列不变。
     * 列而不是行，是因为 {@code PoseStack.scale} 是后乘；joml 的 {@code mIJ} 是「第 I 列第 J 行」。
     */
    private static void dumpMirror(String tag, ObjLivingEntityRenderer<?> renderer) {
        if (renderer == null) {
            log(tag + " MIRROR n/a (renderer not created)");
            return;
        }
        Matrix4f before = renderer.lastModelMatrix();
        Matrix4f after = renderer.lastRenderMatrix();
        if (before == null || after == null) {
            log(tag + " MIRROR n/a (not rendered yet)");
            return;
        }
        boolean mirrored = renderer.modelSpace().mirrored();
        float max = 0.0F;
        for (int col = 0; col < 4; col++) {
            for (int row = 0; row < 4; row++) {
                float expect = col == 0 && mirrored ? -before.get(col, row) : before.get(col, row);
                max = Math.max(max, Math.abs(after.get(col, row) - expect));
            }
        }
        log(tag + " | space=" + renderer.modelSpace() + " expectMirrored=" + mirrored
                + " mirrorMaxdiff=" + f(max) + (max < 1.0E-4F ? " PASS" : " FAIL"));
    }

    /** 网格侧的静态事实：顶点数 / 骨骼数 / 包围盒，用来排除「根本没画上」。 */
    private static void dumpMesh(String tag) {
        var obj = AaaAbTestRender.lastObj;
        var bb = AaaAbTestRender.lastBb;
        log(tag + " | geoMesh=" + describe(obj == null ? null : obj.meshLocation())
                + " bbMesh=" + describe(bb == null ? null : bb.meshLocation()));
    }

    private static String describe(ResourceLocation id) {
        if (id == null) {
            return "null";
        }
        var geo = net.objmeshlib.api.ObjMeshLib.meshes().geometry(id);
        if (geo == null) {
            return "unloaded";
        }
        if (geo.isMissing()) {
            return "missing";
        }
        return "v" + geo.vertexCount() + " g" + geo.groups().size()
                + " bones" + (geo.embeddedAnimation() == null ? 0 : geo.embeddedAnimation().skeleton().boneCount())
                + " bounds" + geo.bounds();
    }

    /** 前 3 列 × 前 3 行（第 3 列即平移，不参与比较）。joml 的 {@code get(col, row)}。 */
    private static float[] linear(Matrix4f m) {
        return new float[]{
                m.get(0, 0), m.get(0, 1), m.get(0, 2),
                m.get(1, 0), m.get(1, 1), m.get(1, 2),
                m.get(2, 0), m.get(2, 1), m.get(2, 2),
        };
    }

    private static String join(float[] v) {
        StringBuilder sb = new StringBuilder();
        for (float x : v) {
            sb.append(sb.length() == 0 ? "" : ",").append(f(x));
        }
        return sb.toString();
    }

    private static String f(float value) {
        return String.format(Locale.ROOT, "%.6f", value);
    }

    private static void log(String message) {
        System.out.println("[ab] " + message);
    }

    /** 服务端侧摆三只怪：无重力 / 免伤 / 不 despawn，位置在玩家北面上方一格。 */
    private static void spawn(Minecraft mc) {
        if (spawned) {
            return;
        }
        var server = mc.getSingleplayerServer();
        if (server == null) {
            log("no integrated server, cannot spawn");
            return;
        }
        spawned = true;
        Player player = mc.player;
        BlockPos feet = player.blockPosition();
        double x0 = feet.getX() + 1.5D;
        double y0 = feet.getY() + 1.0D;
        double z0 = feet.getZ() - 6.0D;
        px = x0;
        py = y0;
        pz = z0;
        server.execute(() -> {
            ServerLevel level = server.overworld();
            // 上一次跑留下的同种怪先清掉，否则同位截图里会混进旧模型
            for (AbTestMob old : level.getEntitiesOfClass(AbTestMob.class,
                    new AABB(x0 - 96.0D, y0 - 16.0D, z0 - 96.0D, x0 + 96.0D, y0 + 24.0D, z0 + 96.0D))) {
                old.discard();
            }
            clearBox(level, (int) x0 - 2, (int) y0 - 1, (int) z0 - 2, 16, 4, 4);
            glId = place(level, AaaAbTest.COFFIN_GL.get(), x0, y0, z0);
            objId = place(level, AaaAbTest.COFFIN_OBJ.get(), x0 + GAP, y0, z0);
            bbId = place(level, AaaAbTest.BB_OBJ.get(), x0 + GAP + BB_OFFSET, y0, z0);
            log("spawned gl=" + glId + " obj=" + objId + " bb=" + bbId + " at " + x0 + "," + y0 + "," + z0);
        });
    }

    private static UUID place(ServerLevel level, EntityType<AbTestMob> type, double x, double y, double z) {
        AbTestMob mob = type.create(level);
        if (mob == null) {
            return null;
        }
        mob.setNoGravity(true);
        mob.setInvulnerable(true);
        mob.setPersistenceRequired();
        mob.moveTo(x, y, z, 180.0F, 0.0F);
        mob.finalizeSpawn(level, level.getCurrentDifficultyAt(mob.blockPosition()),
                MobSpawnType.COMMAND, null);
        level.addFreshEntity(mob);
        return mob.getUUID();
    }

    /** 清出一块空气，别让树冠 / 方块挡在两只怪中间。 */
    private static void clearBox(ServerLevel level, int x, int y, int z, int sx, int sy, int sz) {
        for (int dx = 0; dx < sx; dx++) {
            for (int dy = 0; dy < sy; dy++) {
                for (int dz = 0; dz < sz; dz++) {
                    BlockPos p = BlockPos.containing(x + dx, y + dy, z - dz);
                    if (!level.isEmptyBlock(p)) {
                        level.setBlockAndUpdate(p, Blocks.AIR.defaultBlockState());
                    }
                }
            }
        }
    }

    /** 相机摆到两只 coffin 的正南方，朝北看（yaw 180），bbmodel 那只落在画面最右。 */
    private static void aimCamera(Minecraft mc) {
        var abilities = mc.player.getAbilities();
        abilities.mayfly = true;
        abilities.flying = true;
        mc.player.onUpdateAbilities();
        double cx = mc.player.blockPosition().getX() + 1.5D + GAP / 2.0D + BB_OFFSET / 2.0D;
        double cy = mc.player.blockPosition().getY() + 2.5D;
        double cz = mc.player.blockPosition().getZ() + 5.0D;
        mc.player.moveTo(cx, cy, cz, 180.0F, -4.0F);
        log("camera=" + cx + "," + cy + "," + cz + " yaw=180");
    }

    /** 坐实「同一份 coffin.geo.json」：两份副本的字节摘要必须一致。 */
    private static void hashAssets(Minecraft mc) {
        log("coffinHash gl=" + sha256(mc, AaaAbTest.Assets.GL_GEO)
                + " obj=" + sha256(mc, AaaAbTest.Assets.OBJ_GEO)
                + " texture=" + sha256(mc, AaaAbTest.Assets.TEXTURE));
    }

    private static String sha256(Minecraft mc, ResourceLocation id) {
        try (var in = mc.getResourceManager().open(id)) {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) {
                digest.update(buf, 0, n);
            }
            byte[] hash = digest.digest();
            StringBuilder sb = new StringBuilder(16);
            for (int i = 0; i < 8; i++) {
                sb.append(String.format(Locale.ROOT, "%02x", hash[i]));
            }
            return sb.toString();
        } catch (Throwable t) {
            return "ERR(" + t.getClass().getSimpleName() + ")";
        }
    }

    private static void finish() {
        done = true;
        quitCountdown = 0;
        log("A/B evidence collection done, client can be closed");
    }

    private static void shot(Minecraft mc, String name) {
        var target = mc.getMainRenderTarget();
        if (target.width < 320 || target.height < 240) {
            log("render target too small " + target.width + "x" + target.height + ", skip shot " + name);
            return;
        }
        mc.execute(() -> {
            try (com.mojang.blaze3d.platform.NativeImage img = Screenshot.takeScreenshot(mc.getMainRenderTarget())) {
                File dir = new File("screenshots");
                dir.mkdirs();
                File out = new File(dir, name + ".png");
                img.writeToFile(out);
                log("screenshot saved: " + out.getAbsolutePath());
            } catch (Throwable t) {
                log("screenshot failed: " + t);
            }
        });
    }
}
