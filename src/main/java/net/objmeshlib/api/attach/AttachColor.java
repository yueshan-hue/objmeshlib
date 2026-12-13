package net.objmeshlib.api.attach;

import net.minecraft.util.FastColor;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.api.distmarker.OnlyIn;
import org.jetbrains.annotations.Nullable;

import java.util.Locale;

/**
 * 参考文件里的颜色写法（只处理字符串 ↔ ARGB，不做任何渲染）。
 *
 * <p>为什么不直接写十进制整数：手改配置时 {@code 3435973836} 完全看不出是什么颜色，
 * 而护甲着色恰恰是最常改的一项。这里接受 {@code #RGB}、{@code #RRGGBB}、
 * {@code #AARRGGBB}、{@code 0xRRGGBB} 与十进制，输出统一用 {@code #AARRGGBB}
 * （alpha 非满时带上，避免「看着是白的其实是半透明」）。
 */
@OnlyIn(Dist.CLIENT)
public final class AttachColor {
    /** 一个都不覆盖的哨兵值：{@code layerTint} 数组里出现它表示「这一层交给原版/默认」。 */
    public static final int UNSET = Integer.MIN_VALUE;

    private AttachColor() {
    }

    /**
     * 解析颜色字符串。
     *
     * @param raw      待解析文本；{@code null} / 空 / {@code "unset"} / {@code "default"} 都返回 {@link #UNSET}
     * @param fallback 写法无法识别时返回的值（传 {@link #UNSET} 即「忽略这一项」）
     */
    public static int parse(@Nullable String raw, int fallback) {
        if (raw == null) {
            return fallback;
        }
        String s = raw.trim().toLowerCase(Locale.ROOT);
        if (s.isEmpty() || s.equals("unset") || s.equals("default") || s.equals("keep") || s.equals("跳过")) {
            return UNSET;
        }
        if (s.equals("skip") || s.equals("off") || s.equals("none") || s.equals("hide")) {
            // 护甲层要「整层不画」时必须返回 0，原版 HumanoidArmorLayer 见 0 就跳过
            return 0;
        }
        if (s.startsWith("#")) {
            s = s.substring(1);
        } else if (s.startsWith("0x")) {
            s = s.substring(2);
        }
        try {
            return switch (s.length()) {
                case 3 -> FastColor.ARGB32.color(255,
                        Integer.parseInt(s.substring(0, 1).repeat(2), 16),
                        Integer.parseInt(s.substring(1, 2).repeat(2), 16),
                        Integer.parseInt(s.substring(2, 3).repeat(2), 16));
                case 6 -> FastColor.ARGB32.opaque((int) (Long.parseLong(s, 16) & 0xFFFFFFL));
                case 8 -> (int) Long.parseLong(s, 16);
                default -> fallback;
            };
        } catch (NumberFormatException e) {
            try {
                return (int) Long.parseLong(s, 10);
            } catch (NumberFormatException again) {
                return fallback;
            }
        }
    }

    /** 写成参考文件里的字符串；{@link #UNSET} 写成 {@code "unset"}。 */
    public static String toText(int argb) {
        if (argb == UNSET) {
            return "unset";
        }
        if (argb == 0xFFFFFFFF) {
            return "#FFFFFF";
        }
        int a = FastColor.ARGB32.alpha(argb);
        return a == 255
                ? String.format(Locale.ROOT, "#%02X%02X%02X", FastColor.ARGB32.red(argb),
                FastColor.ARGB32.green(argb), FastColor.ARGB32.blue(argb))
                : String.format(Locale.ROOT, "#%02X%02X%02X%02X", a, FastColor.ARGB32.red(argb),
                FastColor.ARGB32.green(argb), FastColor.ARGB32.blue(argb));
    }

    /** 给编辑器显示用的短标签（不带 #）。 */
    public static String pretty(int argb) {
        return argb == UNSET ? "—" : toText(argb);
    }
}
