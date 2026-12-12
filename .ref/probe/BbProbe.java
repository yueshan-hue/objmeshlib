// Headless probe for the bbmodel parser (dev tool, NOT part of the library jar).
// Run: java -cp <cp> BbProbe <file.bbmodel> [scale] [mirrorZ] [flipV] [doubleSided]
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.minecraft.resources.ResourceLocation;
import net.objmeshlib.api.ObjParseOptions;
import net.objmeshlib.api.mesh.ObjGeometry;
import net.objmeshlib.api.mesh.ObjMaterial;
import net.objmeshlib.api.mesh.ObjMaterialGroup;
import net.objmeshlib.internal.bb.BbModelParser;

import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;

public final class BbProbe {
    public static void main(String[] args) throws Exception {
        if (args.length < 1) {
            System.out.println("usage: BbProbe <file.bbmodel> [scale] [mirrorZ] [flipV] [doubleSided]");
            return;
        }
        Path file = Path.of(args[0]);
        float scale = args.length > 1 ? Float.parseFloat(args[1]) : 1.0F / 16.0F;
        boolean mirrorZ = args.length > 2 ? Boolean.parseBoolean(args[2]) : true;
        boolean flipV = args.length > 3 ? Boolean.parseBoolean(args[3]) : true;
        boolean doubleSided = args.length > 4 ? Boolean.parseBoolean(args[4]) : true;

        String text = Files.readString(file, StandardCharsets.UTF_8);
        System.out.println("file: " + file);
        System.out.println("bytes: " + text.length());
        census(JsonParser.parseString(text).getAsJsonObject());

        ObjParseOptions options = ObjParseOptions.builder()
                .scale(scale)
                .convertToMinecraftSpace(mirrorZ)
                .flipUvV(flipV)
                .doubleSided(doubleSided)
                .build();
        ResourceLocation id = ResourceLocation.fromNamespaceAndPath("objmeshlib", "dev/probe");
        long t0 = System.nanoTime();
        ObjGeometry g;
        try (Reader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            g = new BbModelParser().parse(id, reader, options);
        }
        long ms = (System.nanoTime() - t0) / 1_000_000L;
        System.out.println("");
        System.out.println("parsed in " + ms + " ms");
        System.out.println("vertices=" + g.vertexCount() + " triangles=" + g.triangleCount()
                + " groups=" + g.groups().size() + " bones=" + g.boneNames());
        System.out.println("bounds " + fmt(g.bounds().minX()) + "," + fmt(g.bounds().minY()) + "," + fmt(g.bounds().minZ())
                + " .. " + fmt(g.bounds().maxX()) + "," + fmt(g.bounds().maxY()) + "," + fmt(g.bounds().maxZ())
                + "  size " + fmt(g.bounds().maxX() - g.bounds().minX()) + ","
                + fmt(g.bounds().maxY() - g.bounds().minY()) + ","
                + fmt(g.bounds().maxZ() - g.bounds().minZ()));

        float[] v = g.vertices();
        int nan = 0;
        float minU = Float.MAX_VALUE, maxU = -Float.MAX_VALUE, minV2 = Float.MAX_VALUE, maxV2 = -Float.MAX_VALUE;
        int zeroNormals = 0;
        for (int i = 0; i < v.length; i += ObjGeometry.STRIDE_FLOATS) {
            for (int k = 0; k < 6; k++) {
                if (Float.isNaN(v[i + k]) || Float.isInfinite(v[i + k])) {
                    nan++;
                }
            }
            float u = v[i + 6], vv = v[i + 7];
            minU = Math.min(minU, u);
            maxU = Math.max(maxU, u);
            minV2 = Math.min(minV2, vv);
            maxV2 = Math.max(maxV2, vv);
            float nx = v[i + 3], ny = v[i + 4], nz = v[i + 5];
            if (Math.abs(nx) + Math.abs(ny) + Math.abs(nz) < 1.0E-4F) {
                zeroNormals++;
            }
        }
        System.out.println("uv range u[" + fmt(minU) + "," + fmt(maxU) + "] v[" + fmt(minV2) + "," + fmt(maxV2)
                + "]  nanComponents=" + nan + "  zeroNormals=" + zeroNormals + "/" + g.vertexCount());

        System.out.println("");
        for (ObjMaterialGroup group : g.groups()) {
            ObjMaterial m = group.material();
            System.out.println("  group " + quote(group.name()) + " bone=" + quote(group.boneName())
                    + " tris=" + group.triangleCount()
                    + " mtl=" + quote(m.name())
                    + " tex=" + (m.colorTexture() == null ? "-" : m.colorTexture())
                    + " alpha=" + fmt(m.alpha())
                    + " doubleSided=" + m.doubleSided());
        }
        System.out.println("");
        int dump = Math.min(4, g.vertexCount());
        for (int i = 0; i < dump; i++) {
            int b = i * ObjGeometry.STRIDE_FLOATS;
            System.out.println("  v" + i + " p=" + fmt(v[b]) + "," + fmt(v[b + 1]) + "," + fmt(v[b + 2])
                    + " n=" + fmt(v[b + 3]) + "," + fmt(v[b + 4]) + "," + fmt(v[b + 5])
                    + " uv=" + fmt(v[b + 6]) + "," + fmt(v[b + 7]));
        }
    }

    private static void census(JsonObject root) {
        System.out.println("format_version=" + root.get("format_version")
                + " name=" + (root.has("name") ? root.get("name") : "-")
                + " modded=" + (root.has("modded_entity_version") ? root.get("modded_entity_version") : "-"));
        JsonObject res = obj(root, "resolution");
        System.out.println("resolution=" + (res == null ? "-" : res.get("width") + "x" + res.get("height")));

        JsonArray elements = arr(root, "elements");
        int cubes = 0, meshes = 0, other = 0, hidden = 0, faces = 0;
        if (elements != null) {
            for (JsonElement e : elements) {
                if (!e.isJsonObject()) {
                    continue;
                }
                JsonObject o = e.getAsJsonObject();
                String type = o.has("type") ? o.get("type").getAsString() : "cube";
                if ("mesh".equals(type)) {
                    meshes++;
                } else if ("cube".equals(type)) {
                    cubes++;
                } else {
                    other++;
                }
                if (o.has("visibility") && !o.get("visibility").getAsBoolean()) {
                    hidden++;
                }
                JsonObject fo = obj(o, "faces");
                if (fo != null) {
                    faces += fo.size();
                }
            }
            System.out.println("elements=" + elements.size() + " (cube=" + cubes + " mesh=" + meshes
                    + " other=" + other + ") hidden=" + hidden + " faces=" + faces);
        } else {
            System.out.println("elements=MISSING");
        }

        JsonArray groups = arr(root, "groups");
        JsonArray outliner = arr(root, "outliner");
        JsonArray textures = arr(root, "textures");
        System.out.println("groups=" + len(groups) + " outliner_roots=" + len(outliner) + " textures=" + len(textures));
        if (groups != null) {
            for (JsonElement e : groups) {
                if (e.isJsonObject()) {
                    JsonObject o = e.getAsJsonObject();
                    System.out.println("  grp " + quote(str(o, "name", "?"))
                            + " visible=" + (o.has("visibility") ? o.get("visibility") : true)
                            + " origin=" + arrText(o, "origin")
                            + " rotation=" + arrText(o, "rotation")
                            + " translate=" + arrText(o, "translate")
                            + " children=" + len(arr(o, "children")));
                }
            }
        }
        if (textures != null) {
            for (JsonElement e : textures) {
                if (e.isJsonObject()) {
                    JsonObject o = e.getAsJsonObject();
                    String pp = str(o, "path", "");
                    System.out.println("  tex " + quote(str(o, "name", "?"))
                            + " uv=" + str(o, "uv_width", "-") + "x" + str(o, "uv_height", "-")
                            + " data=" + (o.has("data") ? o.get("data").getAsString().length() : 0)
                            + " layers=" + len(arr(o, "layers"))
                            + " path=" + (pp.length() > 60 ? pp.substring(pp.length() - 60) : pp));
                }
            }
        }
        if (outliner != null) {
            System.out.println("  outliner: " + brief(outliner));
        }
    }

    private static String brief(JsonArray a) {
        String s = a.toString();
        return s.length() > 400 ? s.substring(0, 400) + "..." : s;
    }

    private static JsonArray arr(JsonObject o, String key) {
        JsonElement e = o.get(key);
        return e != null && e.isJsonArray() ? e.getAsJsonArray() : null;
    }

    private static JsonObject obj(JsonObject o, String key) {
        JsonElement e = o.get(key);
        return e != null && e.isJsonObject() ? e.getAsJsonObject() : null;
    }

    private static int len(JsonArray a) {
        return a == null ? -1 : a.size();
    }

    private static String str(JsonObject o, String key, String fallback) {
        JsonElement e = o.get(key);
        return e == null || !e.isJsonPrimitive() ? fallback : e.getAsString();
    }

    private static String arrText(JsonObject o, String key) {
        JsonArray a = arr(o, key);
        if (a == null) {
            return "-";
        }
        StringBuilder sb = new StringBuilder();
        for (JsonElement e : a) {
            if (sb.length() > 0) {
                sb.append(' ');
            }
            sb.append(e.getAsFloat());
        }
        return sb.toString();
    }

    private static String quote(String s) {
        return "\"" + s + "\"";
    }

    private static String fmt(float f) {
        return String.format(Locale.ROOT, "%.4f", f);
    }
}
