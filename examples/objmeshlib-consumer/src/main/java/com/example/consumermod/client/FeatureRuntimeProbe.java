package com.example.consumermod.client;

import java.io.File;
import java.io.PrintWriter;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.resources.ResourceLocation;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.api.distmarker.OnlyIn;
import net.objmeshlib.api.anim.AnimationClip;
import net.objmeshlib.api.anim.AnimationPlayer;
import net.objmeshlib.api.anim.AnimationResource;
import net.objmeshlib.api.anim.BoneTrack;
import net.objmeshlib.api.anim.Skeleton;
import net.objmeshlib.api.mesh.SkinWeights;
import net.objmeshlib.api.render.ObjMeshRenderer;
import net.objmeshlib.api.render.ObjRenderOptions;
import net.objmeshlib.api.render.ObjTextureFilter;
import org.joml.Vector3f;

@OnlyIn(Dist.CLIENT)
public final class FeatureRuntimeProbe {
    private static boolean ran;
    private FeatureRuntimeProbe() {}

    public static void runOnce() {
        if (ran) return;
        ran = true;
        int pass = 0, fail = 0;
        List<String> lines = new ArrayList<>();
        lines.add("FeatureRuntimeProbe begin");
        try {
            Skeleton sk = Skeleton.builder().bone("root", null).bone("arm", "root").build();
            Map<String, AnimationClip> clips = new LinkedHashMap<>();
            clips.put("idle", posClip("idle", 1f, true, 0, 2, 0));
            clips.put("once", posClip("once", 0.2f, false, 0, 0, 3));
            clips.put("over", posClip("over", 1f, true, 0, 0, 3));
            AnimationResource res = new AnimationResource(
                    ResourceLocation.fromNamespaceAndPath("consumermod", "featprobe"), sk, clips);
            int arm = sk.boneIndex("arm");

            AnimationPlayer ov = res.createPlayer();
            ov.play("idle"); ov.playOverlay("over"); ov.update(0f);
            Vector3f t = ov.pose().translation(arm);
            if (near(t.y, 0) && near(t.z, 3)) { pass++; lines.add("PASS overlay_override"); }
            else { fail++; lines.add("FAIL overlay_override t=" + t); }

            AnimationPlayer ad = res.createPlayer();
            ad.setOverlayAdditive(true); ad.play("idle"); ad.playOverlay("over"); ad.update(0f);
            Vector3f t2 = ad.pose().translation(arm);
            if (near(t2.y, 2) && near(t2.z, 3)) { pass++; lines.add("PASS overlay_additive"); }
            else { fail++; lines.add("FAIL overlay_additive t=" + t2); }

            AnimationPlayer cb = res.createPlayer();
            List<String> fired = new ArrayList<>();
            cb.onFinished((p, n, l) -> fired.add(l + ":" + n));
            cb.play("idle"); cb.playOverlay("once");
            for (int i = 0; i < 30; i++) cb.update(0.05f);
            if (cb.isOverlayFinished()) { pass++; lines.add("PASS overlay_finished_flag"); } else { fail++; lines.add("FAIL overlay_finished_flag"); }
            if (fired.contains("OVERLAY:once")) { pass++; lines.add("PASS overlay_callback"); } else { fail++; lines.add("FAIL overlay_callback " + fired); }
            if (cb.isPlaying() && "idle".equals(cb.currentClipName())) { pass++; lines.add("PASS base_still_after_overlay"); } else { fail++; lines.add("FAIL base_still_after_overlay"); }

            AnimationPlayer base = res.createPlayer();
            List<String> baseFire = new ArrayList<>();
            base.onFinished((p, n, l) -> baseFire.add(l + ":" + n));
            base.play("once");
            for (int i = 0; i < 20; i++) base.update(0.05f);
            if (base.isFinished() && baseFire.contains("BASE:once")) { pass++; lines.add("PASS base_completion"); } else { fail++; lines.add("FAIL base_completion"); }

            AnimationPlayer loop = res.createPlayer();
            int[] c = {0};
            loop.onFinished((p, n, l) -> c[0]++);
            loop.play("idle");
            for (int i = 0; i < 40; i++) loop.update(0.05f);
            if (c[0] == 0) { pass++; lines.add("PASS loop_no_completion"); } else { fail++; lines.add("FAIL loop_no_completion"); }

            SkinWeights.Builder wb = new SkinWeights.Builder(2);
            wb.set(0, 0, 0, 0.75f); wb.set(0, 1, 1, 0.25f); wb.set(1, 0, 1, 1f);
            SkinWeights w = wb.build();
            if (SkinWeights.MAX_INFLUENCES == 4) { pass++; lines.add("PASS skin_max4"); } else { fail++; lines.add("FAIL skin_max4"); }
            if (w.boneIndex(0, 0) == 0 && near(w.weight(0, 0), 0.75f)) { pass++; lines.add("PASS skin_blend"); } else { fail++; lines.add("FAIL skin_blend"); }

            ObjRenderOptions opt = ObjRenderOptions.builder().uvScroll(0.5f, -0.25f).build();
            if (opt.hasUvScroll() && near(opt.uvScrollU(), 0.5f) && near(opt.uvScrollV(), -0.25f)) { pass++; lines.add("PASS uv_scroll"); } else { fail++; lines.add("FAIL uv_scroll"); }

            if (!ObjTextureFilter.generateMipmaps() && near(ObjTextureFilter.maxAnisotropy(), 1f)) { pass++; lines.add("PASS filter_default_off"); } else { fail++; lines.add("FAIL filter_default_off"); }
            ObjTextureFilter.setGenerateMipmaps(true); ObjTextureFilter.setMaxAnisotropy(8f);
            if (ObjTextureFilter.generateMipmaps() && near(ObjTextureFilter.maxAnisotropy(), 8f)) { pass++; lines.add("PASS filter_set"); } else { fail++; lines.add("FAIL filter_set"); }
            ObjTextureFilter.reset();
            if (!ObjTextureFilter.generateMipmaps()) { pass++; lines.add("PASS filter_reset"); } else { fail++; lines.add("FAIL filter_reset"); }

            boolean hasBatch = false;
            for (Method m : ObjMeshRenderer.class.getDeclaredMethods()) if ("renderBatch".equals(m.getName())) hasBatch = true;
            if (hasBatch) { pass++; lines.add("PASS renderBatch_method"); } else { fail++; lines.add("FAIL renderBatch_method"); }

            Class.forName("net.objmeshlib.api.ObjMeshLib");
            pass++; lines.add("PASS ObjMeshLib_class");
        } catch (Throwable t) {
            fail++;
            lines.add("FAIL exception " + t);
            t.printStackTrace(System.out);
        }
        lines.add("passed=" + pass + " failed=" + fail);
        System.out.println("[feature-probe] passed=" + pass + " failed=" + fail);
        for (String line : lines) System.out.println("[feature-probe] " + line);
        try {
            File out = new File("feature-runtime-probe.txt");
            try (PrintWriter pw = new PrintWriter(out, java.nio.charset.StandardCharsets.UTF_8)) {
                for (String line : lines) pw.println(line);
            }
            System.out.println("[feature-probe] wrote " + out.getAbsolutePath());
        } catch (Throwable t) {
            System.out.println("[feature-probe] write failed " + t);
        }
    }

    private static boolean near(float a, float b) { return Math.abs(a - b) < 1e-4f; }

    private static AnimationClip posClip(String name, float dur, boolean loop, float x, float y, float z) {
        BoneTrack.VectorKey[] k = {
            new BoneTrack.VectorKey(0f, new Vector3f(x, y, z), BoneTrack.Interpolation.LINEAR)
        };
        return new AnimationClip(name, dur, loop, 1f,
                List.of(new BoneTrack("arm", k, new BoneTrack.RotationKey[0], new BoneTrack.VectorKey[0])));
    }
}
