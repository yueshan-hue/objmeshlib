package net.objmeshlib.tools;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.jetbrains.annotations.Nullable;

/**
 * 逐帧采样之上的运动判据：跳变、循环首末缝、常量轨道、非有限值、世界包围盒失控。
 *
 * <h2>为什么判据与采样分开</h2>
 * 采样只有一份（{@link Pair#run}），判据读的是同一份 {@link Pair.Motion}。若这里再跑一遍
 * {@code AnimationPlayer}，就会出现「屏幕上动了、结论里没动」这种最难解释的分叉。
 *
 * <h2>阈值口径</h2>
 * 位移与角度都是<b>骨骼局部单位</b>：geo/bbmodel 的 {@code position} 通道按库约定是像素
 * （见 {@code docs/接入教程.md}），几何顶点却已经按 {@code scale=1/16} 换算成格。
 * 所以 {@code pose_jump} 用局部单位、{@code motion_blowup} 用「相对绑定态的倍数」而不是绝对格数，
 * 每条都只报数字与放大关系，把「是不是本意」留给作者判——工具不该替美术单位下结论。
 *
 * <h2>采样密度会影响判据</h2>
 * {@code pose_jump} 是相邻采样点之差。默认每段剪辑只 5 帧，一段 0.2 秒内甩 30 像素的快速动画
 * 本就会超阈值；所以每条跳变都带上 {@code dt}，先加密 {@code at} 再决定是否算问题。
 */
final class AnimSampler {
    /** 相邻采样点之间允许的骨骼位移（局部单位）。 */
    static final float JUMP_DISTANCE = 24.0F;
    /** 相邻采样点之间允许的欧拉角变化（度）。 */
    static final float JUMP_ANGLE = 120.0F;
    /** 循环剪辑首末之间允许的缝隙（局部单位）。 */
    static final float LOOP_GAP = 0.5F;
    /** 动画后的世界包围盒相对绑定态最多能大多少倍。 */
    static final float BLOWUP_FACTOR = 4.0F;

    private AnimSampler() {
    }

    /** 一条汇总：把剪辑数、帧数写进事实表，判据写进 {@code warn>}/{@code err>}。 */
    static void check(@Nullable List<Pair.Motion> motions, Report rep) {
        if (motions == null || motions.isEmpty()) {
            rep.line("motion", "none");
            return;
        }
        int frames = 0;
        for (Pair.Motion motion : motions) {
            frames += motion.frames().size();
        }
        rep.line("motion_clips", motions.size());
        rep.line("motion_frames", frames);
        for (Pair.Motion motion : motions) {
            checkMotion(motion, rep);
        }
    }

    private static void checkMotion(Pair.Motion motion, Report rep) {
        Map<String, List<Pair.Frame>> byBone = new LinkedHashMap<>();
        for (Pair.Frame frame : motion.frames()) {
            byBone.computeIfAbsent(frame.bone(), k -> new ArrayList<>()).add(frame);
        }
        for (Map.Entry<String, List<Pair.Frame>> entry : byBone.entrySet()) {
            String bone = entry.getKey();
            List<Pair.Frame> list = entry.getValue();
            boolean moved = false;
            for (int i = 0; i < list.size(); i++) {
                Pair.Frame frame = list.get(i);
                if (!frame.finite()) {
                    rep.error("non_finite_pose clip=" + motion.clip() + " bone=" + bone + " t=" + Report.f(frame.time())
                            + "（姿态里出现 NaN/Inf，矩阵一旦污染，游戏内表现为整模消失）");
                    continue;
                }
                if (i > 0) {
                    moved |= reportJump(motion, bone, list.get(i - 1), frame, rep);
                }
            }
            if (list.size() >= 3 && !moved) {
                rep.warn("track_constant clip=" + motion.clip() + " bone=" + bone
                        + " 的 " + list.size() + " 帧姿态完全相同（轨道在，值不动：多半是通道写成常量或被表达式判空丢弃）");
            }
            if (motion.loop()) {
                reportLoopGap(motion, bone, list, rep);
            }
        }
        reportWorldBoxes(motion, rep);
    }

    /** @return 这一帧相对上一帧是否有任何位移 */
    private static boolean reportJump(Pair.Motion motion, String bone, Pair.Frame from, Pair.Frame to, Report rep) {
        float dt = to.time() - from.time();
        float distance = distance(to.translation(), from.translation());
        float modelDistance = distance(to.modelTranslation(), from.modelTranslation());
        float angle = 0.0F;
        for (int i = 0; i < 3; i++) {
            angle = Math.max(angle, Math.abs(to.eulerDegrees()[i] - from.eulerDegrees()[i]));
        }
        boolean moved = distance > 1.0E-4F || angle > 1.0E-4F || modelDistance > 1.0E-4F;
        if (distance > JUMP_DISTANCE || angle > JUMP_ANGLE) {
            rep.warn("pose_jump clip=" + motion.clip() + " bone=" + bone
                    + " t=" + Report.f(from.time()) + "->" + Report.f(to.time())
                    + " dt=" + Report.f(dt) + " dpos=" + Report.f(distance)
                    + " drot=" + Report.f(angle) + "（阈值 " + JUMP_DISTANCE + "/" + JUMP_ANGLE
                    + "；采样太稀也会触发，先加密 at 再判）");
        }
        return moved;
    }

    /**
     * 首末缝用 {@link Pair#LOOP_TAIL} 的探帧量，而不是 {@code t=duration}：
     * 循环剪辑的 {@code resolveTime(duration)} 会折回 0，拿它比首帧永远得到 0 缝。
     */
    private static void reportLoopGap(Pair.Motion motion, String bone, List<Pair.Frame> list, Report rep) {
        if (motion.loopTail().isEmpty() || list.isEmpty()) {
            rep.line("loop_gap " + bone, "not_probed");
            return;
        }
        Pair.Frame tail = motion.loopTail().get(motion.loopTail().size() - 1);
        Pair.Frame first = list.get(0);
        if (!tail.bone().equals(bone)) {
            return;
        }
        float gap = distance(tail.translation(), first.translation());
        float angle = 0.0F;
        for (int i = 0; i < 3; i++) {
            angle = Math.max(angle, Math.abs(tail.eulerDegrees()[i] - first.eulerDegrees()[i]));
        }
        rep.line("loop_gap " + bone, Report.f(gap) + "/" + Report.f(angle) + "度");
        if (gap > LOOP_GAP || angle > 1.0F) {
            rep.warn("loop_open clip=" + motion.clip() + " bone=" + bone + " gap=" + Report.f(gap)
                    + " drot=" + Report.f(angle) + "度 循环回到起点时会弹一下（首末关键帧没接上）");
        }
    }

    /** 逐帧世界包围盒：只报数值与相对绑定态的倍数，越界与否交回作者判断。 */
    private static void reportWorldBoxes(Pair.Motion motion, Report rep) {
        if (motion.boxes().isEmpty()) {
            return;
        }
        Pair.WorldBox first = motion.boxes().get(0);
        float bindSpan = span(first);
        for (Pair.WorldBox box : motion.boxes()) {
            if (!box.finite()) {
                rep.error("world_box_non_finite clip=" + motion.clip() + " t=" + Report.f(box.time())
                        + "（变换后顶点出现 NaN，游戏内表现为该帧整模消失）");
                continue;
            }
            float span = span(box);
            rep.raw("box t=" + Report.f(box.time()) + " min=" + vector(box.min()) + " max=" + vector(box.max())
                    + " span=" + Report.f(span));
            if (bindSpan > 1.0E-4F && span > bindSpan * BLOWUP_FACTOR) {
                rep.warn("motion_blowup clip=" + motion.clip() + " t=" + Report.f(box.time())
                        + " span=" + Report.f(span) + "格 vs 绑定态 " + Report.f(bindSpan)
                        + "格（放大 " + Report.f(span / bindSpan) + "倍；若使用方没对骨骼矩阵再乘 1/16，"
                        + "像素单位的 position 通道就会把模型甩出画面）");
            }
        }
    }

    private static float distance(float[] a, float[] b) {
        float dx = a[0] - b[0];
        float dy = a[1] - b[1];
        float dz = a[2] - b[2];
        return (float) Math.sqrt(dx * dx + dy * dy + dz * dz);
    }

    private static float span(Pair.WorldBox box) {
        return Math.max(box.max()[0] - box.min()[0],
                Math.max(box.max()[1] - box.min()[1], box.max()[2] - box.min()[2]));
    }

    private static String vector(float[] v) {
        return Report.f(v[0]) + "," + Report.f(v[1]) + "," + Report.f(v[2]);
    }
}
