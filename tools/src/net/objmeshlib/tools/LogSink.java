package net.objmeshlib.tools;

import java.util.ArrayList;
import java.util.List;
import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.core.LogEvent;
import org.apache.logging.log4j.core.LoggerContext;
import org.apache.logging.log4j.core.appender.AbstractAppender;
import org.apache.logging.log4j.core.config.Configuration;
import org.apache.logging.log4j.core.layout.PatternLayout;

/**
 * 把库内部日志抓进内存，而不是只让它打在控制台上。
 *
 * <p>必要性：本库的容错策略是「解析失败只记日志再降级」，大量真实缺陷（骨骼名失配、MTL 贴图找不到、
 * 动画通道被忽略）在几何数值上完全看不出来。离线校验台若不同步抓日志，就等于把最有价值的一半
 * 证据丢掉了，只能重新回到 runClient 取证。
 *
 * <p>挂不上时（log4j-core 缺席或被使用方配置接管）只记一句说明并继续跑，命令绝不因此失败。
 */
final class LogSink {
    /** 库的统一 logger 名，见 {@code internal.util.ObjLog}。 */
    private static final String LIB_LOGGER = "ObjMeshLib";

    private final List<String> captured = new ArrayList<>();
    private String note;

    void attach() {
        try {
            LoggerContext context = (LoggerContext) LogManager.getContext(false);
            Configuration config = context.getConfiguration();
            AbstractAppender appender = new AbstractAppender("objtools-capture", null,
                    PatternLayout.createDefaultLayout(), true, null) {
                @Override
                public void append(LogEvent event) {
                    String message = event.getMessage() == null ? "" : event.getMessage().getFormattedMessage();
                    add(event.getLoggerName() + " " + event.getLevel().name() + " " + message);
                }
            };
            appender.start();
            config.addAppender(appender);
            config.getRootLogger().addAppender(appender, Level.WARN, null);
            context.updateLoggers();
        } catch (Throwable unavailable) {
            this.note = "log capture unavailable (" + unavailable.getClass().getSimpleName() + ": "
                    + unavailable.getMessage() + ")";
        }
    }

    private synchronized void add(String line) {
        this.captured.add(line);
    }

    /**
     * 取走并清空当前缓冲。
     *
     * @param rep 非空时把库自身的告警直接打到报告里；其它 logger 只计数，避免噪声淹没结论
     * @return 捕获到的库日志条数
     */
    int drainLibraryLines(Report rep) {
        List<String> snapshot;
        synchronized (this.captured) {
            snapshot = new ArrayList<>(this.captured);
            this.captured.clear();
        }
        int lib = 0;
        int other = 0;
        for (String line : snapshot) {
            if (line.startsWith(LIB_LOGGER)) {
                lib++;
                if (rep != null) {
                    rep.raw("log| " + line.substring(LIB_LOGGER.length()).trim());
                }
            } else {
                other++;
            }
        }
        if (other > 0 && rep != null) {
            rep.line("other_log_lines", other);
        }
        return lib;
    }

    String note() {
        return this.note;
    }
}
