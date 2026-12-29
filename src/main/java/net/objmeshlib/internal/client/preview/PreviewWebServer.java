package net.objmeshlib.internal.client.preview;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import net.minecraft.client.Minecraft;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.api.distmarker.OnlyIn;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.objmeshlib.internal.Bootstrap;
import net.objmeshlib.internal.util.ObjLog;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

/**
 * 本机回环网页控制面板服务（dev / 生产包均可用，但只绑 {@code 127.0.0.1} 且需随机令牌）。
 *
 * <h2>为什么用队列而不是直接在 HTTP 线程调命令</h2>
 * {@code ModelPreview} 的几何、动画播放器、GL 状态和队列都归客户端主线程所有。
 * 因此 {@code GET /api/state} 与 {@code POST /api/cmd} 都把任务压进
 * {@link #pending}，由 {@link #onTick(ClientTickEvent.Post)} 每帧排空并执行，
 * HTTP 线程只等 {@link CompletableFuture}。这样命令分派与游戏内
 * {@code /objpreview} 完全同源，不需要任何额外同步锁，也不会出现并发改 GL 状态。
 *
 * <h2>来源与鉴权限制</h2>
 * 端口由系统自动分配（0），启动后生成 128 bit 随机令牌，把完整打开地址写进
 * {@code <游戏根目录>/config/objmeshlib_preview_web.json} 并打进客户端日志；
 * 只接受本机 Host 与本机 Origin，所有请求必须带令牌（Cookie / {@code X-ObjPreview-Token}
 * 头 / {@code ?t=} 查询参数三选一），只放行
 * {@link PreviewCommands#executeForWeb(String)} 的子命令白名单，
 * 静态文件只放行 {@code objpreview-<数字>.png} 截图。
 * 在上述配置文件里写 {@code "enabled": false} 并重启客户端可彻底关闭本服务。
 *
 * <p>依赖只有 JDK 自带的 {@code jdk.httpserver} 与库内已有的 Gson，零新第三方依赖。
 */
@ApiStatus.Internal
@OnlyIn(Dist.CLIENT)
public final class PreviewWebServer {
    public static final PreviewWebServer INSTANCE = new PreviewWebServer();

    private static final String INFO_FILE = "objmeshlib_preview_web.json";
    private static final String PANEL_RESOURCE = "panel.html";
    private static final String COOKIE_NAME = "objpreview_token";
    private static final String HEADER_NAME = "X-ObjPreview-Token";
    private static final int MAX_BODY = 64 * 1024;
    private static final int MAX_HISTORY = 40;
    private static final int MAX_SHOTS = 24;
    private static final Pattern SHOT_NAME = Pattern.compile("objpreview-\\d+\\.png");
    private static final Gson GSON = new GsonBuilder().create();

    private final ConcurrentLinkedQueue<Job> pending = new ConcurrentLinkedQueue<>();
    private final ConcurrentLinkedDeque<String> history = new ConcurrentLinkedDeque<>();
    @Nullable private HttpServer server;
    private boolean closing;
    private String token = "";
    private String url = "";
    private String openUrl = "";

    private PreviewWebServer() {
    }

    /** 每帧排空请求队列；首次 tick 才启动 HTTP 服务，确保配置目录与客户端已就绪。 */
    public void onTick(ClientTickEvent.Post event) {
        if (this.server == null) {
            start();
        }
        Job job;
        while ((job = this.pending.poll()) != null) {
            try {
                job.future.complete(job.work.get());
            } catch (Throwable t) {
                job.future.completeExceptionally(t);
            }
        }
    }

    private synchronized void start() {
        if (this.closing || this.server != null || !webEnabled()) {
            return;
        }
        String freshToken = randomToken();
        try {
            HttpServer srv = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            srv.createContext("/", this::handle);
            srv.setExecutor(Executors.newSingleThreadExecutor(r -> {
                Thread thread = new Thread(r, "ObjMeshLib-PreviewWeb");
                thread.setDaemon(true);
                return thread;
            }));
            int port = srv.getAddress().getPort();
            this.token = freshToken;
            srv.start();
            this.server = srv;
            this.url = "http://127.0.0.1:" + port + "/";
            this.openUrl = this.url + "?t=" + freshToken;
            Path config = Bootstrap.configDir();
            if (config != null) {
                Path info = config.resolve(INFO_FILE);
                Files.createDirectories(info.getParent());
                JsonObject o = new JsonObject();
                o.addProperty("enabled", true);
                o.addProperty("port", port);
                o.addProperty("url", this.url);
                o.addProperty("token", freshToken);
                o.addProperty("openUrl", this.openUrl);
                Files.writeString(info, GSON.toJson(o), StandardCharsets.UTF_8);
            }
            Runtime.getRuntime().addShutdownHook(new Thread(this::stop, "ObjMeshLib-PreviewWebStop"));
            ObjLog.info("模型预览网页控制面板 " + this.openUrl + "（仅本机回环，令牌见 " + INFO_FILE + "）");
        } catch (Exception e) {
            ObjLog.warn("模型预览网页控制面板启动失败：{}", e.toString());
        }
    }

    /** 配置文件可显式关闭面板：写 {@code "enabled": false} 后重启客户端生效。 */
    private static boolean webEnabled() {
        Path config = Bootstrap.configDir();
        if (config == null) {
            return true;
        }
        Path info = config.resolve(INFO_FILE);
        if (!Files.isRegularFile(info)) {
            return true;
        }
        try {
            JsonObject o = JsonParser.parseString(Files.readString(info, StandardCharsets.UTF_8)).getAsJsonObject();
            return !o.has("enabled") || o.get("enabled").getAsBoolean();
        } catch (Exception e) {
            return true;
        }
    }

    private static String randomToken() {
        byte[] bytes = new byte[16];
        new SecureRandom().nextBytes(bytes);
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) {
            sb.append(Character.forDigit((b >> 4) & 15, 16));
            sb.append(Character.forDigit(b & 15, 16));
        }
        return sb.toString();
    }

    /** 停止 HTTP 服务（进程退出钩子调用）；置关闭标志，避免退出过程中被最后一帧 tick 重新拉起。 */
    public synchronized void stop() {
        this.closing = true;
        if (this.server != null) {
            this.server.stop(0);
            this.server = null;
        }
    }

    private JsonObject submit(Work work) throws Exception {
        Job job = new Job(work);
        this.pending.add(job);
        return job.future.get(5, TimeUnit.SECONDS);
    }

    private void handle(HttpExchange ex) throws IOException {
        try {
            String host = ex.getRequestHeaders().getFirst("Host");
            if (!isLocalHost(host) || !originAllowed(ex)) {
                sendText(ex, 403, "仅允许本机访问");
                return;
            }
            String query = ex.getRequestURI().getRawQuery();
            boolean viaQuery = extractParam(query, "t", '&') != null;
            if (!authorized(ex, query)) {
                sendJson(ex, 401, error("访问令牌无效，请用客户端日志里的完整地址打开"));
                return;
            }
            String path = ex.getRequestURI().getPath();
            String method = ex.getRequestMethod().toUpperCase(Locale.ROOT);
            switch (path) {
                case "/" -> {
                    if (!GET(method)) {
                        sendText(ex, 405, "只支持 GET");
                        return;
                    }
                    if (viaQuery) {
                        ex.getResponseHeaders().set("Set-Cookie", COOKIE_NAME + "=" + this.token
                                + "; Path=/; SameSite=Strict; HttpOnly");
                    }
                    ex.getResponseHeaders().set("Content-Security-Policy",
                            "default-src 'self'; img-src 'self' data:; style-src 'self' 'unsafe-inline';"
                                    + " script-src 'self' 'unsafe-inline'; connect-src 'self'");
                    ex.getResponseHeaders().set("X-Content-Type-Options", "nosniff");
                    sendBytes(ex, 200, "text/html; charset=utf-8", panelHtml());
                }
                case "/api/state" -> {
                    if (!GET(method)) {
                        sendText(ex, 405, "只支持 GET");
                        return;
                    }
                    try {
                        JsonObject state = submit(() -> ModelPreview.INSTANCE.stateJson());
                        state.add("commands", GSON.toJsonTree(PreviewCommands.subcommands()));
                        state.add("history", historySnapshot());
                        state.addProperty("url", this.url);
                        sendBytes(ex, 200, JSON_TYPE, GSON.toJson(state).getBytes(StandardCharsets.UTF_8));
                    } catch (Exception e) {
                        sendError(ex, e);
                    }
                }
                case "/api/cmd" -> {
                    if (!POST(method)) {
                        sendText(ex, 405, "只支持 POST");
                        return;
                    }
                    try {
                        String cmd = parseCommand(readBody(ex, MAX_BODY));
                        JsonObject res = submit(() -> {
                            String text = PreviewCommands.executeForWeb(cmd);
                            record(cmd, text);
                            JsonObject o = new JsonObject();
                            o.addProperty("ok", !text.startsWith("!"));
                            o.addProperty("text", text);
                            return o;
                        });
                        sendBytes(ex, 200, JSON_TYPE, GSON.toJson(res).getBytes(StandardCharsets.UTF_8));
                    } catch (IllegalArgumentException e) {
                        sendJson(ex, 400, error("请求格式错误：" + e.getMessage()));
                    } catch (Exception e) {
                        sendError(ex, e);
                    }
                }
                case "/api/shots" -> {
                    if (!GET(method)) {
                        sendText(ex, 405, "只支持 GET");
                        return;
                    }
                    try {
                        sendBytes(ex, 200, JSON_TYPE, GSON.toJson(listShots()).getBytes(StandardCharsets.UTF_8));
                    } catch (Exception e) {
                        sendError(ex, e);
                    }
                }
                default -> {
                    if (path.startsWith("/shot/")) {
                        serveShot(ex, path.substring("/shot/".length()), method);
                    } else {
                        sendJson(ex, 404, error("未知路径 " + path));
                    }
                }
            }
        } catch (Exception e) {
            sendError(ex, e);
        } finally {
            ex.close();
        }
    }

    private boolean authorized(HttpExchange ex, @Nullable String query) {
        String header = ex.getRequestHeaders().getFirst(HEADER_NAME);
        if (header != null && matches(header.trim())) {
            return true;
        }
        String qToken = extractParam(query, "t", '&');
        if (qToken != null && matches(qToken)) {
            return true;
        }
        String cookie = ex.getRequestHeaders().getFirst("Cookie");
        String cToken = extractParam(cookie, COOKIE_NAME, ';');
        return cToken != null && matches(cToken);
    }

    private boolean matches(String candidate) {
        if (this.token.isEmpty() || candidate.length() != this.token.length()) {
            return false;
        }
        int diff = 0;
        for (int i = 0; i < candidate.length(); i++) {
            diff |= candidate.charAt(i) ^ this.token.charAt(i);
        }
        return diff == 0;
    }

    @Nullable
    private static String extractParam(@Nullable String raw, String name, char sep) {
        if (raw == null || raw.isEmpty()) {
            return null;
        }
        String prefix = name + "=";
        int start = 0;
        while (start <= raw.length()) {
            int end = raw.indexOf(sep, start);
            if (end < 0) {
                end = raw.length();
            }
            String part = raw.substring(start, end).trim();
            if (part.startsWith(prefix)) {
                return part.substring(prefix.length()).trim();
            }
            start = end + 1;
        }
        return null;
    }

    private boolean originAllowed(HttpExchange ex) {
        String origin = ex.getRequestHeaders().getFirst("Origin");
        if (origin == null || origin.isBlank()) {
            return true;
        }
        String o = origin.trim().toLowerCase(Locale.ROOT);
        String port = String.valueOf(this.server == null ? -1 : this.server.getAddress().getPort());
        return o.equals("http://127.0.0.1:" + port)
                || o.equals("http://localhost:" + port)
                || o.equals("http://[::1]:" + port);
    }

    private void serveShot(HttpExchange ex, String name, String method) throws IOException {
        if (!GET(method) || !SHOT_NAME.matcher(name).matches()) {
            sendJson(ex, 404, error("截图不存在"));
            return;
        }
        Path dir = ModelPreview.screenshotDir(Minecraft.getInstance());
        Path file = dir.resolve(name);
        if (!Files.isRegularFile(file)) {
            sendJson(ex, 404, error("截图不存在"));
            return;
        }
        sendBytes(ex, 200, "image/png", Files.readAllBytes(file));
    }

    private JsonArray listShots() throws Exception {
        Path dir = ModelPreview.screenshotDir(Minecraft.getInstance());
        JsonArray arr = new JsonArray();
        if (!Files.isDirectory(dir)) {
            return arr;
        }
        List<Path> files;
        try (var stream = Files.list(dir)) {
            files = new ArrayList<>(stream.filter(p -> SHOT_NAME.matcher(p.getFileName().toString()).matches()).toList());
        }
        files.sort(Comparator.comparing((Path p) -> p.getFileName().toString()).reversed());
        for (int i = 0; i < Math.min(MAX_SHOTS, files.size()); i++) {
            Path p = files.get(i);
            JsonObject o = new JsonObject();
            o.addProperty("name", p.getFileName().toString());
            o.addProperty("size", Files.size(p));
            o.addProperty("url", "/shot/" + p.getFileName().toString());
            arr.add(o);
        }
        return arr;
    }

    private void record(String cmd, String result) {
        String line = "> " + cmd + "\n" + result;
        this.history.addFirst(line);
        while (this.history.size() > MAX_HISTORY) {
            this.history.removeLast();
        }
    }

    private JsonArray historySnapshot() {
        JsonArray arr = new JsonArray();
        for (String line : this.history) {
            arr.add(line);
        }
        return arr;
    }

    private static String parseCommand(String body) {
        String raw = body.trim();
        if (raw.isEmpty()) {
            return "help";
        }
        if (raw.startsWith("{")) {
            JsonObject o = JsonParser.parseString(raw).getAsJsonObject();
            if (!o.has("cmd") || !o.get("cmd").isJsonPrimitive()) {
                throw new IllegalArgumentException("需要 cmd 字段");
            }
            return o.get("cmd").getAsString();
        }
        return raw;
    }

    private static String readBody(HttpExchange ex, int limit) throws IOException {
        try (InputStream in = ex.getRequestBody()) {
            byte[] buf = in.readNBytes(limit + 1);
            if (buf.length > limit) {
                throw new IllegalArgumentException("请求体超过 " + limit + " 字节");
            }
            return new String(buf, StandardCharsets.UTF_8);
        }
    }

    private static byte[] panelHtml() throws IOException {
        try (InputStream in = PreviewWebServer.class.getResourceAsStream(PANEL_RESOURCE)) {
            if (in == null) {
                throw new IOException("找不到面板资源 " + PANEL_RESOURCE);
            }
            return in.readAllBytes();
        }
    }

    private static boolean GET(String method) {
        return "GET".equals(method);
    }

    private static boolean POST(String method) {
        return "POST".equals(method);
    }

    private static boolean isLocalHost(@Nullable String host) {
        if (host == null || host.isBlank()) {
            return false;
        }
        String h = host.trim().toLowerCase(Locale.ROOT);
        int colon = h.lastIndexOf(':');
        if (colon > 0 && h.charAt(0) != '[') {
            h = h.substring(0, colon);
        }
        return h.equals("127.0.0.1") || h.equals("localhost") || h.equals("[::1]") || h.equals("::1");
    }

    private static final String JSON_TYPE = "application/json; charset=utf-8";

    private static JsonObject error(String message) {
        JsonObject o = new JsonObject();
        o.addProperty("ok", false);
        o.addProperty("error", message);
        return o;
    }

    private static void sendError(HttpExchange ex, Exception e) throws IOException {
        ObjLog.debug("网页面板请求失败：{}", e.toString());
        sendJson(ex, 500, error(e.toString()));
    }

    private static void sendJson(HttpExchange ex, int code, JsonObject o) throws IOException {
        sendBytes(ex, code, JSON_TYPE, GSON.toJson(o).getBytes(StandardCharsets.UTF_8));
    }

    private static void sendText(HttpExchange ex, int code, String text) throws IOException {
        sendBytes(ex, code, "text/plain; charset=utf-8", text.getBytes(StandardCharsets.UTF_8));
    }

    private static void sendBytes(HttpExchange ex, int code, String contentType, byte[] bytes) throws IOException {
        ex.getResponseHeaders().set("Content-Type", contentType);
        ex.getResponseHeaders().set("Cache-Control", "no-store");
        ex.sendResponseHeaders(code, bytes.length);
        try (OutputStream out = ex.getResponseBody()) {
            out.write(bytes);
        }
    }

    @FunctionalInterface
    private interface Work {
        JsonObject get() throws Exception;
    }

    private static final class Job {
        final Work work;
        final CompletableFuture<JsonObject> future = new CompletableFuture<>();

        Job(Work work) {
            this.work = work;
        }
    }
}
