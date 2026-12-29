package net.objmeshlib.tools;

import java.io.PrintStream;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 取证输出器：所有行都是 {@code [tag] key=value} 形态，同时按类别留一份结构化副本。
 *
 * <p>键名一律 ASCII，是因为这些输出既要被 {@code Select-String} 与逐轮 diff 比对（仓库既有取证惯例），
 * 也要原样进 MCP 的 JSON 返回值；中文注释与值只出现在自由文本里。
 *
 * <p>{@code out} 为 {@code null} 时只记录不打印——批量扫描与 MCP 调用走这条路，
 * 否则几十份报告的文本噪声会把调用方真正要的结论淹没。
 */
final class Report {
    /** 一条判定的严重度：{@code info} 只是取证数字，不是问题。 */
    static final String INFO = "info";

    /** 结构化副本里的一行。 */
    record Entry(String level, String text) {
    }

    private final String tag;
    private final PrintStream out;
    private final Map<String, String> facts = new LinkedHashMap<>();
    private final List<Entry> findings = new ArrayList<>();
    private final List<Entry> rows = new ArrayList<>();
    /** 可选的规则计数器（批量审计用它汇总）；为 {@code null} 时不记账。 */
    private Map<String, Integer> tally;
    private int errors;
    private int warnings;

    Report(String tag, PrintStream out) {
        this.tag = tag;
        this.out = out;
    }

    void attachTally(Map<String, Integer> tally) {
        this.tally = tally;
    }

    void line(String key, Object value) {
        this.facts.put(key, String.valueOf(value));
        print(key + "=" + value);
    }

    void raw(String text) {
        this.rows.add(new Entry(INFO, text));
        print(text);
    }

    /** 可疑但不致命：不影响本条 result，只累计到 warn 计数。 */
    void warn(String text) {
        this.warnings++;
        this.findings.add(new Entry("warn", text));
        record(text);
        print("warn> " + text);
    }

    /** 会让该条判为失败的结论。 */
    void error(String text) {
        this.errors++;
        this.findings.add(new Entry("error", text));
        record(text);
        print("err> " + text);
    }

    /**
     * 每条 {@code warn>}/{@code err>} 的首个 ASCII 词就是规则名（仓库内所有报告都遵守这个写法），
     * 于是汇总时不必再维护一张「规则 → 埋点位置」的对照表，加规则也不会漏记账。
     */
    private void record(String text) {
        if (this.tally == null) {
            return;
        }
        int end = 0;
        while (end < text.length() && isRuleChar(text.charAt(end))) {
            end++;
        }
        if (end > 0) {
            this.tally.merge(text.substring(0, end), 1, Integer::sum);
        }
    }

    private static boolean isRuleChar(char c) {
        return c == '_' || c == '-' || (c < 128 && Character.isLetterOrDigit(c));
    }

    private void print(String text) {
        if (this.out != null) {
            this.out.println("[" + this.tag + "] " + text);
        }
    }

    int errors() {
        return this.errors;
    }

    int warnings() {
        return this.warnings;
    }

    String tag() {
        return this.tag;
    }

    /** {@link #line} 写过的键值；同名键后写覆盖前写。 */
    Map<String, String> facts() {
        return this.facts;
    }

    /** 只含 {@link #warn} 与 {@link #error}，给调用方当结论清单用。 */
    List<Entry> findings() {
        return this.findings;
    }

    /** {@link #raw} 的明细行（分组、轨道、库日志等），条数可能远多于 findings。 */
    List<Entry> rows() {
        return this.rows;
    }

    /** 本条是否合格（{@code errors == 0}）。 */
    boolean ok() {
        return this.errors == 0;
    }

    /** 收尾行：{@code result=ok|failed} 是脚本与人的主判据。 */
    void finish() {
        print("warn=" + this.warnings + " error=" + this.errors);
        print("result=" + (ok() ? "ok" : "failed"));
    }

    /** 汇总用的收尾：单条计数在逐项报告里，本报告只拿总数。 */
    void finish(int totalErrors, int totalWarnings) {
        print("warn=" + totalWarnings + " error=" + totalErrors);
        print("result=" + (totalErrors == 0 ? "ok" : "failed"));
    }

    static String f(float value) {
        return String.format(Locale.ROOT, "%.4f", value);
    }
}
