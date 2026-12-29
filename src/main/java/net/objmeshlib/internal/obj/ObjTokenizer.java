package net.objmeshlib.internal.obj;

import net.objmeshlib.api.ObjParseException;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.ApiStatus;

/**
 * OBJ / MTL 的行内分词器（内部实现，不对外暴露）。
 *
 * <p>规则与 Wavefront 惯例一致，并额外容忍 Blockbench / Blender 导出时常见的怪写法：
 * <ul>
 *     <li>{@code #} 之后整行视为注释（包括行中注释 {@code v 1 2 3 # note}）</li>
 *     <li>任意连续空白（空格 / 制表符 / 回车）分隔，行首行尾空白忽略</li>
 *     <li>材质名、贴图名允许用 {@code "..."} 包裹，其中可含空格</li>
 * </ul>
 *
 * <p>复用同一个实例可避免每行新建数组：{@link #tokenize(String)} 返回的内部数组在下次调用前有效。
 */
@ApiStatus.Internal
public final class ObjTokenizer {
    private String[] tokens = new String[16];
    private int count;

    /** 切分一行，返回有效 token 数量；数组内容通过 {@link #get(int)}/{@link #tokens()} 读取。 */
    public int tokenize(@Nullable String line) {
        this.count = 0;
        if (line == null) {
            return 0;
        }
        int hash = line.indexOf('#');
        if (hash >= 0) {
            line = line.substring(0, hash);
        }
        int n = line.length();
        int i = line.startsWith("\uFEFF") ? 1 : 0;
        while (i < n) {
            while (i < n && isSpace(line.charAt(i))) {
                i++;
            }
            if (i >= n) {
                break;
            }
            int start = i;
            if (line.charAt(i) == '"') {
                i++;
                while (i < n && line.charAt(i) != '"') {
                    i++;
                }
                add(line.substring(start + 1, Math.min(i, n)));
                if (i < n) {
                    i++;
                }
            } else {
                while (i < n && !isSpace(line.charAt(i))) {
                    i++;
                }
                add(line.substring(start, i));
            }
        }
        return this.count;
    }

    /** 便捷版：只关心数量时用这个读第一个 token。 */
    public String first(@Nullable String line) {
        return tokenize(line) == 0 ? "" : this.tokens[0];
    }

    public String get(int index) {
        if (index < 0 || index >= this.count) {
            throw new ObjParseException("token 下标越界: " + index + " (共 " + this.count + " 个)");
        }
        return this.tokens[index];
    }

    public int count() {
        return this.count;
    }

    String tail(int start) {
        return join(start, this.count);
    }

    String join(int start, int end) {
        if (end == start + 1) return get(start);
        StringBuilder result = new StringBuilder(get(start));
        for (int i = start + 1; i < end; i++) result.append(' ').append(get(i));
        return result.toString();
    }

    /** 只读视图，元素数量看 {@link #count()}；数组可能被复用，不要长期持有。 */
    public String[] tokens() {
        return this.tokens;
    }

    private void add(String token) {
        if (token.isEmpty()) {
            return;
        }
        if (this.count == this.tokens.length) {
            String[] bigger = new String[this.tokens.length * 2];
            System.arraycopy(this.tokens, 0, bigger, 0, this.tokens.length);
            this.tokens = bigger;
        }
        this.tokens[this.count++] = token;
    }

    private static boolean isSpace(char c) {
        return c == ' ' || c == '\t' || c == '\r' || c == '\f';
    }

    // ------------------------------------------------------------------
    // 数字解析：容忍 NaN / 空 token，报错时带上原文便于定位
    // ------------------------------------------------------------------

    public static float parseFloat(String raw, String lineText) {
        try {
            return Float.parseFloat(raw);
        } catch (NumberFormatException e) {
            throw new ObjParseException("无法解析数字 \"" + raw + "\"，所在行: " + lineText, e);
        }
    }

    /**
     * OBJ 的顶点索引：1 起始，负数表示「从末尾倒数」。
     * 解析后统一返回 0 起始的正索引。
     */
    public static int parseIndex(String raw, int size, String lineText) {
        int value;
        try {
            value = Integer.parseInt(raw);
        } catch (NumberFormatException e) {
            throw new ObjParseException("无法解析索引 \"" + raw + "\"，所在行: " + lineText, e);
        }
        int zeroBased = value > 0 ? value - 1 : size + value;
        if (zeroBased < 0 || zeroBased >= size) {
            throw new ObjParseException("索引 " + value + " 越界（当前数量 " + size + "），所在行: " + lineText);
        }
        return zeroBased;
    }

    /**
     * 解析 {@code v/vt/vn} 形式的引用。
     *
     * <p>支持 {@code v}、{@code v/vt}、{@code v//vn}、{@code v/vt/vn}。
     * 结果写入 {@code out[0..2]}（pos / uv / normal），保留 OBJ 原始值（1 起始、可为负），
     * 缺失的分量写 {@code 0}，由调用方用 {@link #resolveIndex} 换算成 0 起始下标。
     */
    public static void parseVertexRef(String raw, String lineText, int[] out) {
        out[0] = 0;
        out[1] = 0;
        out[2] = 0;
        int first = raw.indexOf('/');
        if (first < 0) {
            if (raw.isEmpty()) {
                throw new ObjParseException("空的顶点引用，所在行: " + lineText);
            }
            out[0] = Integer.parseInt(raw);
            return;
        }
        String pos = raw.substring(0, first);
        if (pos.isEmpty()) {
            throw new ObjParseException("顶点引用缺少位置分量 \"" + raw + "\"，所在行: " + lineText);
        }
        out[0] = Integer.parseInt(pos);
        int second = raw.indexOf('/', first + 1);
        if (second < 0) {
            String uv = raw.substring(first + 1);
            if (!uv.isEmpty()) {
                out[1] = Integer.parseInt(uv);
            }
            return;
        }
        String uv = raw.substring(first + 1, second);
        if (!uv.isEmpty()) {
            out[1] = Integer.parseInt(uv);
        }
        String normal = raw.substring(second + 1);
        if (!normal.isEmpty()) {
            out[2] = Integer.parseInt(normal);
        }
    }

    /**
     * 把 OBJ 的 1 起始（可为负，表示从末尾倒数）索引换算成 0 起始下标。
     *
     * @param raw  原始值，{@code 0} 表示该分量缺失
     * @param size 对应数组（v / vt / vn）当前长度
     * @return 0 起始下标；{@code raw == 0} 时返回 -1
     */
    public static int resolveIndex(int raw, int size, String lineText) {
        if (raw == 0) {
            return -1;
        }
        int zeroBased = raw > 0 ? raw - 1 : size + raw;
        if (zeroBased < 0 || zeroBased >= size) {
            throw new ObjParseException("索引 " + raw + " 越界（当前数量 " + size + "），所在行: " + lineText);
        }
        return zeroBased;
    }
}
