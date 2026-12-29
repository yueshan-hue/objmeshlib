package net.objmeshlib.tools;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import java.io.BufferedReader;
import java.io.FileDescriptor;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.jetbrains.annotations.Nullable;

/**
 * MCP stdio 门面：换行分隔的 JSON-RPC 2.0。
 *
 * <h2>为什么手撸而不用官方 SDK</h2>
 * 这套工具的 classpath 是 {@code objtools.ps1} 从 ModDevGradle 产物里拼出来的，任何新依赖都可能把
 * 「Minecraft 的类到底从哪来」这条取证链再弄脏一层。stdio + JSON-RPC 的必需面只有
 * {@code initialize / ping / tools/list / tools/call} 四个方法，读一行写一行的成本比引一个
 * reactor + SDK 组合低得多，也保证离线机器上照样能构建。
 *
 * <h2>协议通道必须独占</h2>
 * 构造时先抓住 {@code FileDescriptor.out} 作为唯一写出目标，随后把 {@code System.out} 改指到
 * stderr。顺序很关键：patched MC 与 log4j 的 console appender 会往 stdout 打
 * {@code [12:34:56] [main/WARN]: ...}（{@code .ref/probe/MatProbe.java} 实测过），而 JSON-RPC 客户端
 * 把每一行都当报文解析。走 {@code FileDescriptor.out} 而不是 {@code System.out}，是为了即使有组件
 * 早于重定向缓存了流，脏数据也只会落到 stderr，协议口永远只有 JSON。
 *
 * <h2>失败分两类</h2>
 * 协议层错误（报文坏了、方法不存在）走 JSON-RPC 的 {@code error}；工具跑通但资源有问题，
 * 仍是普通结果且 {@code isError:false}，判据在正文的 {@code verdict} 里——「模型有 3 个错」正是
 * 调用方要拿到的结论，不是通信故障。{@code isError:true} 只留给 {@link ToolFailure}，即缺参、
 * 路径不存在、未知工具名这类根本给不出结论的情况。
 */
final class McpServer {
    /** 本服务实现的协议版本；客户端报别的已知版本时按它自己的回。 */
    private static final String PROTOCOL = "2024-11-05";
    private static final List<String> KNOWN_PROTOCOLS =
            List.of("2024-11-05", "2025-03-26", "2025-06-18");
    private static final String SERVER_NAME = "objmeshlib-asset-audit";
    private static final String SERVER_TITLE = "ObjMeshLib 离线模型动画校核";
    /** 与 {@code ToolsMain} 的退出码约定同步：改工具行为时记得这里也要动。 */
    private static final String SERVER_VERSION = "1.0";

    private static final int PARSE_ERROR = -32700;
    private static final int INVALID_REQUEST = -32600;
    private static final int METHOD_NOT_FOUND = -32601;
    private static final int INVALID_PARAMS = -32602;
    private static final int INTERNAL_ERROR = -32603;

    private final PrintStream channel;
    private final PrintStream log;
    private final BufferedReader in;
    private final McpTools tools;
    @Nullable
    private String clientInfo;

    private McpServer(PrintStream channel, PrintStream log, BufferedReader in, McpTools tools) {
        this.channel = channel;
        this.log = log;
        this.in = in;
        this.tools = tools;
    }

    /**
     * 诊断输出：stderr 交给 MCP 客户端，同时落到 {@code tools/out/mcp-session.log}。
     *
     * <p>落盘是仓库的老规矩：一次会话里 AI 拿到的结论必须能在事后用同一台机器复查，
     * 而不能只存在于客户端那段会被关掉的控制台里。
     */
    static PrintStream diagnostics(@Nullable Path work) {
        PrintStream err = System.err;
        if (work == null) {
            return err;
        }
        try {
            Files.createDirectories(work);
            FileOutputStream file = new FileOutputStream(work.resolve("mcp-session.log").toFile(), true);
            return new PrintStream(new Mirror(file, err), true, StandardCharsets.UTF_8);
        } catch (IOException cannotOpenLog) {
            err.println("[mcp] session log unavailable: " + cannotOpenLog.getMessage());
            return err;
        }
    }

    /**
     * 起服务并阻塞到 stdin 结束。
     *
     * @param diagnostics 人类可读的输出目标（原本的 stderr）
     * @return 进程退出码：0 正常收束，1 写出通道坏了
     */
    static int serve(PrintStream diagnostics, McpTools tools) {
        PrintStream protocol = new PrintStream(new FileOutputStream(FileDescriptor.out), true,
                StandardCharsets.UTF_8);
        // 必须在任何 MC 类初始化之前抢走 stdout：log4j 的 console appender 是按创建时的
        // System.out 绑定的，晚一步那些 WARN 就会混进报文。
        System.setOut(diagnostics);
        McpServer server = new McpServer(protocol, diagnostics,
                new BufferedReader(new InputStreamReader(new FileInputStream(FileDescriptor.in),
                        StandardCharsets.UTF_8)), tools);
        return server.loop();
    }

    private int loop() {
        this.log.println("[mcp] serving " + SERVER_NAME + " " + SERVER_VERSION + " protocol=" + PROTOCOL);
        this.log.println("[mcp] tools=" + this.tools.names());
        try {
            String line;
            while ((line = this.in.readLine()) != null) {
                if (line.isBlank()) {
                    continue;
                }
                if (!handle(line)) {
                    break;
                }
            }
        } catch (IOException stdinClosed) {
            this.log.println("[mcp] stdin closed: " + stdinClosed.getMessage());
        } finally {
            this.tools.shutdown();
            this.log.println("[mcp] stopped");
        }
        return this.channel.checkError() ? 1 : 0;
    }

    /** @return {@code false} 表示写出通道已坏，该收工 */
    private boolean handle(String line) {
        JsonElement parsed;
        try {
            parsed = Json.parseObject(line);
        } catch (RuntimeException badJson) {
            this.log.println("[mcp] parse failed: " + truncate(line));
            return write(error(null, PARSE_ERROR, "报文不是合法 JSON 对象: " + badJson.getMessage()));
        }
        JsonObject request = parsed.getAsJsonObject();
        Object id = idOf(request);
        String method = optString(request, "method");
        if (method == null) {
            return write(error(id, INVALID_REQUEST, "缺少 method 字段"));
        }
        JsonObject params = child(request, "params");
        try {
            switch (method) {
                case "initialize" -> {
                    this.clientInfo = describeClient(params);
                    return write(result(id, onInitialize(params)));
                }
                case "ping" -> {
                    return write(result(id, Json.object()));
                }
                case "tools/list" -> {
                    return write(result(id, this.tools.catalog()));
                }
                case "tools/call" -> {
                    return write(result(id, this.onCall(id, params)));
                }
                default -> {
                    if (method.startsWith("notifications/")) {
                        // initialized / cancelled / roots/list_changed 之类：无需回执
                        return true;
                    }
                    this.log.println("[mcp] unknown method " + method);
                    return id == null || write(error(id, METHOD_NOT_FOUND, "不支持的方法 " + method));
                }
            }
        } catch (ProtocolException protocol) {
            return id == null || write(error(id, protocol.code, protocol.getMessage()));
        } catch (RuntimeException | IOException failure) {
            this.log.println("[mcp] " + method + " threw " + failure.getClass().getName() + ": "
                    + failure.getMessage());
            return id == null || write(error(id, INTERNAL_ERROR,
                    failure.getClass().getSimpleName() + ": " + failure.getMessage()));
        }
    }

    /** {@code tools/call}：参数缺失算协议错（-32602），执行失败算工具结果（isError）。 */
    private JsonObject onCall(@Nullable Object id, @Nullable JsonObject params) throws IOException {
        if (params == null || !params.has("name")) {
            throw new ProtocolException(INVALID_PARAMS, "tools/call 缺少 name");
        }
        String name = params.get("name").getAsString();
        JsonObject args = child(params, "arguments");
        long began = System.nanoTime();
        this.log.println("[mcp] call " + name + " " + (args == null ? "{}" : truncate(Json.write(args))));
        JsonElement payload;
        boolean failed = false;
        try {
            payload = this.tools.call(name, args == null ? Json.object() : args);
        } catch (ToolFailure conclusion) {
            // 工具跑起来了、但结论本身就是「这条路走不通」：按 MCP 约定回 isError，而不是 JSON-RPC error
            payload = conclusion.payload();
            failed = true;
        } catch (IOException | RuntimeException problem) {
            payload = failurePayload(name, problem);
            failed = true;
        }
        this.log.println("[mcp] done " + name + " ms=" + (System.nanoTime() - began) / 1_000_000L
                + (failed ? " FAILED" : ""));
        return toolResult(payload, failed);
    }

    private static JsonObject failurePayload(String name, Throwable problem) {
        JsonObject payload = Json.object();
        payload.addProperty("tool", name);
        payload.addProperty("ok", false);
        payload.addProperty("exception", problem.getClass().getName());
        payload.addProperty("message", problem.getMessage() == null ? "(no message)" : problem.getMessage());
        List<String> trace = new ArrayList<>();
        for (StackTraceElement frame : problem.getStackTrace()) {
            if (trace.size() >= 6 || !frame.getClassName().startsWith("net.objmeshlib")) {
                continue;
            }
            trace.add(frame.toString());
        }
        if (!trace.isEmpty()) {
            payload.add("frames", Json.strings(trace));
        }
        return payload;
    }

    /** MCP 的 {@code tools/call} 结果外形：正文用一条 text 承载，便于任何客户端原样转述。 */
    private static JsonObject toolResult(JsonElement payload, boolean isError) {
        JsonObject content = Json.object();
        content.addProperty("type", "text");
        content.addProperty("text", payload instanceof JsonObject ? Json.write(payload) : String.valueOf(payload));
        JsonArray items = new JsonArray();
        items.add(content);
        JsonObject result = Json.object();
        result.add("content", items);
        result.addProperty("isError", isError);
        return result;
    }

    private JsonObject onInitialize(@Nullable JsonObject params) {
        String requested = params == null ? null : optString(params, "protocolVersion");
        String agreed = requested != null && KNOWN_PROTOCOLS.contains(requested) ? requested : PROTOCOL;
        JsonObject info = Json.object();
        info.addProperty("name", SERVER_NAME);
        info.addProperty("title", SERVER_TITLE);
        info.addProperty("version", SERVER_VERSION);
        JsonObject capabilities = Json.object();
        capabilities.add("tools", Json.object());
        JsonObject result = Json.object();
        result.addProperty("protocolVersion", agreed);
        result.add("capabilities", capabilities);
        result.add("serverInfo", info);
        result.addProperty("instructions",
                "所有工具都走本仓库 tools/ 的同一套解析链（NeoForge 1.21.1 + ObjMeshLib 真实 parser），"
                        + "结论与 tools/out/last-*.log 同源。文件参数用绝对路径；资源包布局能自动识别，"
                        + "散装文件会自动镜像进暂存 pack。每条结论带 rule 名，先读 capabilities 了解阈值口径。");
        this.log.println("[mcp] initialize client=" + this.clientInfo + " protocol=" + agreed);
        return result;
    }

    @Nullable
    private static String describeClient(@Nullable JsonObject params) {
        JsonObject info = params == null ? null : child(params, "clientInfo");
        if (info == null) {
            return null;
        }
        return optString(info, "name") + "/" + optString(info, "version");
    }

    // ------------------------------------------------------------------
    // 报文外壳
    // ------------------------------------------------------------------

    private boolean write(JsonObject message) {
        String text = Json.write(message);
        synchronized (this.channel) {
            this.channel.println(text);
            this.channel.flush();
        }
        return !this.channel.checkError();
    }

    private static JsonObject result(@Nullable Object id, JsonObject payload) {
        JsonObject message = envelope();
        message.add("result", payload);
        if (id != null) {
            message.add("id", idPrimitive(id));
        }
        return message;
    }

    private static JsonObject error(@Nullable Object id, int code, String message) {
        JsonObject body = Json.object();
        body.addProperty("code", code);
        body.addProperty("message", message);
        JsonObject envelope = envelope();
        envelope.add("error", body);
        if (id != null) {
            envelope.add("id", idPrimitive(id));
        }
        return envelope;
    }

    private static JsonPrimitive idPrimitive(Object id) {
        return id instanceof Number number ? new JsonPrimitive(number) : new JsonPrimitive(String.valueOf(id));
    }

    private static JsonObject envelope() {
        JsonObject message = Json.object();
        message.addProperty("jsonrpc", "2.0");
        return message;
    }

    /** id 可能是数字也可能是字符串，原样回填；缺 id 说明是通知。 */
    @Nullable
    private static Object idOf(JsonObject request) {
        JsonElement id = request.get("id");
        if (id == null || id.isJsonNull()) {
            return null;
        }
        return id.getAsJsonPrimitive().isNumber() ? id.getAsNumber() : id.getAsString();
    }

    @Nullable
    private static String optString(JsonObject object, String key) {
        JsonElement element = object == null ? null : object.get(key);
        return element == null || element.isJsonNull() ? null : element.getAsString();
    }

    @Nullable
    private static JsonObject child(JsonObject object, String key) {
        JsonElement element = object == null ? null : object.get(key);
        return element == null || !element.isJsonObject() ? null : element.getAsJsonObject();
    }

    private static String truncate(String text) {
        String flat = text.length() > 400 ? text.substring(0, 400) + "..." : text;
        return flat.replace('\r', ' ').replace('\n', ' ');
    }

    /** 一行不落两个地方：stderr 给客户端，文件给取证。不关 stderr。 */
    private static final class Mirror extends OutputStream {
        private final FileOutputStream file;
        private final PrintStream err;

        Mirror(FileOutputStream file, PrintStream err) {
            this.file = file;
            this.err = err;
        }

        @Override
        public void write(int single) throws IOException {
            this.file.write(single);
            this.err.write(single);
        }

        @Override
        public void write(byte[] buffer, int offset, int length) throws IOException {
            this.file.write(buffer, offset, length);
            this.err.write(buffer, offset, length);
        }

        @Override
        public void flush() throws IOException {
            this.file.flush();
            this.err.flush();
        }

        @Override
        public void close() throws IOException {
            this.file.flush();
            this.file.close();
        }
    }

    /** 只有协议层才用它（工具失败走 isError），所以单独留一个类型免得和 {@link ToolFailure} 混。 */
    private static final class ProtocolException extends RuntimeException {
        final int code;

        ProtocolException(int code, String message) {
            super(message);
            this.code = code;
        }
    }

    /** 工具给出了「这就是结论」的坏消息，附带可直接转述的 JSON。 */
    static final class ToolFailure extends RuntimeException {
        private final JsonObject payload;

        ToolFailure(JsonObject payload) {
            super(payload.toString());
            this.payload = payload;
        }

        JsonObject payload() {
            return this.payload;
        }
    }

    static String protocolVersion() {
        return PROTOCOL;
    }

    static String serverName() {
        return SERVER_NAME.toLowerCase(Locale.ROOT);
    }

    static String serverVersion() {
        return SERVER_VERSION;
    }
}
