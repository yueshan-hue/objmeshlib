package net.objmeshlib.internal.util;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.jetbrains.annotations.ApiStatus;

/**
 * 库内统一日志出口。
 *
 * <p>刻意集中在一个类里：内部实现只调用 {@link #debug}/{@link #info}/{@link #warn}/{@link #error}，
 * 将来若要换日志实现（例如接入使用方自己的 Logger）只改这一处。
 *
 * <p>约束：任何解析/渲染失败都<b>不允许</b>抛到原版重载流程外面，一律先记日志再降级，
 * 避免一个坏 OBJ 把整个资源重载拖崩。
 */
@ApiStatus.Internal
public final class ObjLog {
    private static final Logger LOG = LoggerFactory.getLogger("ObjMeshLib");

    private ObjLog() {
    }

    public static Logger logger() {
        return LOG;
    }

    public static void debug(String message, Object... args) {
        if (LOG.isDebugEnabled()) {
            LOG.debug(message, args);
        }
    }

    public static void info(String message, Object... args) {
        LOG.info(message, args);
    }

    public static void warn(String message, Object... args) {
        LOG.warn(message, args);
    }

    public static void error(String message, Object... args) {
        LOG.error(message, args);
    }
}
