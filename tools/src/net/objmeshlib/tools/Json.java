package net.objmeshlib.tools;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import java.util.Locale;
import org.jetbrains.annotations.Nullable;

/**
 * MCP 门面唯一的 JSON 出入口。
 *
 * <h2>为什么要单独立一个文件</h2>
 * Gson 默认会把 {@code <} {@code >} {@code &} 转成 {@code \u003c} 之类的 HTML 实体，而本仓库所有
 * 报告行都写成 {@code warn> xxx} / {@code err> xxx}；不关掉转义，外部 AI 拿到的就是
 * {@code warn\u003e}，与人类日志再也对不上。第二件事是 {@code NaN}/{@code Infinity}：Gson 会把
 * 它们直接写成裸词，那不是合法 JSON，严格解析的客户端会整轮报错——而不是告诉我们「姿态坏了」。
 * 所以非有限值一律转成字符串，把「坏」保留成可读证据而不是协议故障。
 *
 * <h2>数值精度</h2>
 * 浮点统一按 {@link Report#f} 的四位小数落进 JSON，与文本日志同一个数长得一样，
 * 逐轮 diff 才不会因为 {@code 3.3809000492095947} 这种尾数被判定成「结果变了」。
 */
final class Json {
    private static final Gson WRITER = new GsonBuilder().disableHtmlEscaping().create();

    private Json() {
    }

    static JsonObject parseObject(String text) {
        JsonElement element = JsonParser.parseString(text);
        if (!element.isJsonObject()) {
            throw new IllegalArgumentException("JSON-RPC 报文顶层不是对象");
        }
        return element.getAsJsonObject();
    }

    static String write(JsonElement element) {
        return WRITER.toJson(element);
    }

    static JsonObject object() {
        return new JsonObject();
    }

    static JsonArray array() {
        return new JsonArray();
    }

    /** 往对象里塞一个成员并返回该对象，便于一条语句写完一层结构。 */
    static JsonObject put(JsonObject target, String key, @Nullable JsonElement value) {
        if (value != null) {
            target.add(key, value);
        }
        return target;
    }

    static JsonObject put(JsonObject target, String key, @Nullable String value) {
        if (value != null) {
            target.addProperty(key, value);
        }
        return target;
    }

    static JsonObject put(JsonObject target, String key, long value) {
        target.addProperty(key, value);
        return target;
    }

    static JsonObject put(JsonObject target, String key, boolean value) {
        target.addProperty(key, value);
        return target;
    }

    /** 一个浮点：有限值走四位小数，非有限值留成字符串标记。 */
    static JsonPrimitive num(float value) {
        if (Float.isNaN(value)) {
            return new JsonPrimitive("NaN");
        }
        if (!Float.isFinite(value)) {
            return new JsonPrimitive(value > 0.0F ? "Infinity" : "-Infinity");
        }
        return new JsonPrimitive(Float.parseFloat(String.format(Locale.ROOT, "%.4f", value)));
    }

    static JsonArray vec(float[] values) {
        JsonArray array = new JsonArray();
        for (float value : values) {
            array.add(num(value));
        }
        return array;
    }

    static JsonArray strings(Iterable<String> values) {
        JsonArray array = new JsonArray();
        for (String value : values) {
            array.add(value);
        }
        return array;
    }

    /** 读一个字符串参数；缺失或类型不对返回 {@code null}，由调用方决定是报错还是走默认值。 */
    @Nullable
    static String string(JsonObject args, String key) {
        JsonElement element = args == null ? null : args.get(key);
        return element == null || element.isJsonNull() ? null : element.getAsString();
    }

    static boolean bool(JsonObject args, String key, boolean fallback) {
        JsonElement element = args == null ? null : args.get(key);
        return element == null || element.isJsonNull() ? fallback : element.getAsBoolean();
    }

    static int integer(JsonObject args, String key, int fallback) {
        JsonElement element = args == null ? null : args.get(key);
        return element == null || element.isJsonNull() ? fallback : element.getAsInt();
    }

    /**
     * {@code times} 允许写成数字数组，也允许写成 CLI 那种逗号串。
     *
     * @return 规整后的逗号串，直接喂给 {@code --at} 的那条路径；没有参数返回 {@code null}
     */
    @Nullable
    static String times(JsonObject args, String key) {
        JsonElement element = args == null ? null : args.get(key);
        if (element == null || element.isJsonNull()) {
            return null;
        }
        if (element.isJsonArray()) {
            StringBuilder sb = new StringBuilder();
            for (JsonElement item : element.getAsJsonArray()) {
                if (sb.length() > 0) {
                    sb.append(',');
                }
                sb.append(item.getAsFloat());
            }
            return sb.toString();
        }
        return element.getAsString();
    }
}
