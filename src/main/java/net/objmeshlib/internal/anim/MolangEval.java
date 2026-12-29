package net.objmeshlib.internal.anim;

import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.Nullable;

import java.util.Locale;

/**
 * 动画通道用的轻量 Molang 子集求值器（内部）。
 *
 * <p>覆盖 GeckoLib / Bedrock 导出件里常见的写法：数字、{@code + - * /}、括号、
 * {@code math.sin/cos/abs/...}、{@code query.anim_time}（秒）。角度制函数与 Bedrock
 * 一致（{@code math.sin} 吃度数）。不支持变量赋值、三元、实体查询——未知标识符抛
 * {@link IllegalArgumentException}，由调用方降级。
 */
@ApiStatus.Internal
public final class MolangEval {
    private MolangEval() {}

    @Nullable
    public static Float tryPlainNumber(String raw) {
        if (raw == null) {
            return null;
        }
        String s = raw.trim();
        if (s.isEmpty()) {
            return null;
        }
        try {
            return Float.parseFloat(s);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    public static boolean looksLikeExpression(String raw) {
        if (raw == null) {
            return false;
        }
        String s = raw.trim();
        if (s.isEmpty() || tryPlainNumber(s) != null) {
            return false;
        }
        String lower = s.toLowerCase(Locale.ROOT);
        return lower.contains("math.")
                || lower.contains("query.")
                || lower.indexOf('+') >= 0
                || lower.indexOf('*') >= 0
                || lower.indexOf('/') >= 0
                || lower.indexOf('(') >= 0
                || lower.indexOf('-') > 0;
    }

    public static float eval(String expression, float animTimeSeconds) {
        if (expression == null) {
            throw new IllegalArgumentException("null molang");
        }
        Parser p = new Parser(expression, animTimeSeconds);
        float v = p.parseExpression();
        p.skipWs();
        if (!p.eof()) {
            throw new IllegalArgumentException("molang trailing junk at " + p.pos + ": " + expression);
        }
        return v;
    }

    @Nullable
    public static Float tryEval(String expression, float animTimeSeconds) {
        try {
            return eval(expression, animTimeSeconds);
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static final class Parser {
        private final String src;
        private final float animTime;
        private int pos;

        Parser(String src, float animTime) {
            this.src = src;
            this.animTime = animTime;
        }

        boolean eof() {
            return pos >= src.length();
        }

        void skipWs() {
            while (pos < src.length() && Character.isWhitespace(src.charAt(pos))) {
                pos++;
            }
        }

        float parseExpression() {
            float v = parseTerm();
            while (true) {
                skipWs();
                if (pos >= src.length()) {
                    return v;
                }
                char c = src.charAt(pos);
                if (c == '+') {
                    pos++;
                    v += parseTerm();
                } else if (c == '-') {
                    pos++;
                    v -= parseTerm();
                } else {
                    return v;
                }
            }
        }

        float parseTerm() {
            float v = parseUnary();
            while (true) {
                skipWs();
                if (pos >= src.length()) {
                    return v;
                }
                char c = src.charAt(pos);
                if (c == '*') {
                    pos++;
                    v *= parseUnary();
                } else if (c == '/') {
                    pos++;
                    float d = parseUnary();
                    v = d == 0.0F ? 0.0F : v / d;
                } else {
                    return v;
                }
            }
        }

        float parseUnary() {
            skipWs();
            if (pos < src.length() && src.charAt(pos) == '+') {
                pos++;
                return parseUnary();
            }
            if (pos < src.length() && src.charAt(pos) == '-') {
                pos++;
                return -parseUnary();
            }
            return parsePrimary();
        }

        float parsePrimary() {
            skipWs();
            if (pos >= src.length()) {
                throw new IllegalArgumentException("molang unexpected end");
            }
            char c = src.charAt(pos);
            if (c == '(') {
                pos++;
                float v = parseExpression();
                skipWs();
                if (pos >= src.length() || src.charAt(pos) != ')') {
                    throw new IllegalArgumentException("molang missing ')'");
                }
                pos++;
                return v;
            }
            if (Character.isDigit(c) || c == '.') {
                return parseNumber();
            }
            if (Character.isLetter(c) || c == '_') {
                return parseIdentCall();
            }
            throw new IllegalArgumentException("molang unexpected '" + c + "' at " + pos);
        }

        float parseNumber() {
            int start = pos;
            while (pos < src.length()) {
                char ch = src.charAt(pos);
                if (Character.isDigit(ch) || ch == '.' || ch == 'e' || ch == 'E') {
                    pos++;
                } else if ((ch == '+' || ch == '-') && pos > start
                        && (src.charAt(pos - 1) == 'e' || src.charAt(pos - 1) == 'E')) {
                    pos++;
                } else {
                    break;
                }
            }
            return Float.parseFloat(src.substring(start, pos));
        }

        float parseIdentCall() {
            int start = pos;
            while (pos < src.length()) {
                char ch = src.charAt(pos);
                if (Character.isLetterOrDigit(ch) || ch == '_' || ch == '.') {
                    pos++;
                } else {
                    break;
                }
            }
            String name = src.substring(start, pos).toLowerCase(Locale.ROOT);
            skipWs();
            if (pos < src.length() && src.charAt(pos) == '(') {
                pos++;
                float[] args = parseArgList();
                return call(name, args);
            }
            return resolveVariable(name);
        }

        float[] parseArgList() {
            skipWs();
            if (pos < src.length() && src.charAt(pos) == ')') {
                pos++;
                return new float[0];
            }
            float a0 = parseExpression();
            skipWs();
            if (match(',')) {
                float a1 = parseExpression();
                skipWs();
                if (match(',')) {
                    float a2 = parseExpression();
                    skipWs();
                    if (match(',')) {
                        float a3 = parseExpression();
                        expectClose();
                        return new float[]{a0, a1, a2, a3};
                    }
                    expectClose();
                    return new float[]{a0, a1, a2};
                }
                expectClose();
                return new float[]{a0, a1};
            }
            expectClose();
            return new float[]{a0};
        }

        boolean match(char c) {
            skipWs();
            if (pos < src.length() && src.charAt(pos) == c) {
                pos++;
                return true;
            }
            return false;
        }

        void expectClose() {
            skipWs();
            if (pos >= src.length() || src.charAt(pos) != ')') {
                throw new IllegalArgumentException("molang missing ')' in call");
            }
            pos++;
        }

        float resolveVariable(String name) {
            return switch (name) {
                case "query.anim_time", "anim_time" -> animTime;
                case "math.pi", "pi" -> (float) Math.PI;
                default -> throw new IllegalArgumentException("unknown molang ident: " + name);
            };
        }

        float call(String name, float[] a) {
            return switch (name) {
                case "math.sin", "sin" -> (float) Math.sin(Math.toRadians(arg(a, 1, name)));
                case "math.cos", "cos" -> (float) Math.cos(Math.toRadians(arg(a, 1, name)));
                case "math.tan", "tan" -> (float) Math.tan(Math.toRadians(arg(a, 1, name)));
                case "math.asin", "asin" -> (float) Math.toDegrees(Math.asin(arg(a, 1, name)));
                case "math.acos", "acos" -> (float) Math.toDegrees(Math.acos(arg(a, 1, name)));
                case "math.atan", "atan" -> (float) Math.toDegrees(Math.atan(arg(a, 1, name)));
                case "math.atan2", "atan2" -> (float) Math.toDegrees(Math.atan2(arg(a, 2, name), a[1]));
                case "math.abs", "abs" -> Math.abs(arg(a, 1, name));
                case "math.floor", "floor" -> (float) Math.floor(arg(a, 1, name));
                case "math.ceil", "ceil" -> (float) Math.ceil(arg(a, 1, name));
                case "math.round", "round" -> Math.round(arg(a, 1, name));
                case "math.trunc", "trunc" -> (float) ((int) arg(a, 1, name));
                case "math.sqrt", "sqrt" -> (float) Math.sqrt(Math.max(0.0F, arg(a, 1, name)));
                case "math.pow", "pow" -> (float) Math.pow(arg(a, 2, name), a[1]);
                case "math.min", "min" -> Math.min(arg(a, 2, name), a[1]);
                case "math.max", "max" -> Math.max(arg(a, 2, name), a[1]);
                case "math.clamp", "clamp" -> {
                    float x = arg(a, 3, name);
                    yield Math.max(a[1], Math.min(a[2], x));
                }
                case "math.lerp", "lerp" -> {
                    float x = arg(a, 3, name);
                    yield x + (a[1] - x) * a[2];
                }
                case "math.mod", "mod" -> {
                    float x = arg(a, 2, name);
                    float m = a[1];
                    yield m == 0.0F ? 0.0F : x % m;
                }
                case "math.todegrees", "math.radianstodegrees" -> (float) Math.toDegrees(arg(a, 1, name));
                case "math.toradians", "math.degreestoradians" -> (float) Math.toRadians(arg(a, 1, name));
                default -> throw new IllegalArgumentException("unknown molang function: " + name);
            };
        }

        float arg(float[] a, int n, String name) {
            if (a.length < n) {
                throw new IllegalArgumentException(name + " needs " + n + " args");
            }
            return a[0];
        }
    }
}
