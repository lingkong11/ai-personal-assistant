package com.ai.kb.agent.tool;

import com.ai.kb.agent.AgentTrace;
import com.ai.kb.agent.Calculator;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;

import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Locale;

/**
 * 通用工具：时间、计算。
 *
 * 工具方法由 Spring AI 根据 @Tool 注解反射调用，参数/返回值都是字符串，
 * 每次调用都会记录到 AgentTrace，供接口返回「工具调用轨迹」。
 */
public class UtilityTools {

    private static final DateTimeFormatter FORMATTER =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss EEEE", Locale.CHINA);

    private final AgentTrace trace;

    public UtilityTools(AgentTrace trace) {
        this.trace = trace;
    }

    @Tool(name = "current_time", description = "获取当前日期与时间。可指定 IANA 时区（如 Asia/Shanghai、UTC），默认 Asia/Shanghai。")
    public String currentTime(@ToolParam(description = "IANA 时区，可留空", required = false) String zoneId) {
        long start = System.currentTimeMillis();
        String zone = (zoneId == null || zoneId.isBlank()) ? "Asia/Shanghai" : zoneId.trim();
        String output;
        try {
            ZonedDateTime now = ZonedDateTime.now(ZoneId.of(zone));
            output = now.format(FORMATTER) + "（" + zone + "）";
        } catch (Exception e) {
            output = "无法识别的时区: " + zone + "，请使用 IANA 时区名，如 Asia/Shanghai";
        }
        trace.addStep("current_time", "zone=" + zone, output, System.currentTimeMillis() - start);
        return output;
    }

    @Tool(name = "calculate", description = "计算四则运算表达式，支持加减乘除、括号与小数，例如 (120+30)*0.8。")
    public String calculate(@ToolParam(description = "数学表达式，仅包含数字、+ - * / ( ) 与小数点") String expression) {
        long start = System.currentTimeMillis();
        String output;
        try {
            output = expression + " = " + Calculator.evaluate(expression).toPlainString();
        } catch (Exception e) {
            output = "计算失败: " + e.getMessage();
        }
        trace.addStep("calculate", "expression=" + expression, output, System.currentTimeMillis() - start);
        return output;
    }
}
