package com.ai.kb.agent.real;

import org.springframework.ai.tool.definition.DefaultToolDefinition;
import org.springframework.ai.tool.definition.ToolDefinition;
import org.springframework.ai.tool.execution.DefaultToolExecutionExceptionProcessor;
import org.springframework.ai.tool.execution.ToolExecutionException;
import org.springframework.ai.tool.execution.ToolExecutionExceptionProcessor;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Day10 · 失败演练：三大失败场景的兜底与降级，纯 Java mock 可离线跑。
 * 场景1 工具异常：ToolExecutionExceptionProcessor 回填 vs 抛出
 * 场景2 JSON 截断：JsonMapper.readValue 抛异常 → 检测 → 补全 → 降级
 * 场景3 检索为空：空结果分层兜底 + 明确 reason，拒绝幻觉
 *
 * 依赖：Spring AI 2.1.0（ToolExecutionException 等）、Jackson 3（tools.jackson）。
 * 核心哲学：失败不可怕，静默失败才可怕——所有兜底返回 Decision(answer, degraded, reason)。
 */
public class FailureDrillDemo {

    // ============ 通用降级结果对象 ============
    record Decision(String answer, boolean degraded, String reason) {}

    public static void main(String[] args) {
        System.out.println("========== Day10 失败演练 实测 ==========");
        demo1ToolException();
        demo2JsonTruncation();
        demo3EmptyRetrieval();
        System.out.println("\n========== 三场景全部跑完 ==========");
    }

    // ============================================================
    // 场景1 · 工具异常：框架的异常回填机制
    // ============================================================
    static void demo1ToolException() {
        System.out.println("\n----- 场景1 工具异常（回填 vs 抛出）-----");

        ToolDefinition def = DefaultToolDefinition.builder()
                .name("queryLeaveBalance")
                .description("查询假期余额")
                .inputSchema("{}")
                .build();

        // 工具内部抛 RuntimeException，被 FunctionToolCallback 包装成 ToolExecutionException
        ToolExecutionException tex = new ToolExecutionException(def,
                new RuntimeException("余额服务连接超时（模拟依赖故障）"));

        // ① 默认 processor：alwaysThrow=false → 返回异常 message 文本回填给模型
        ToolExecutionExceptionProcessor lenient = new DefaultToolExecutionExceptionProcessor(false);
        String backfill = lenient.process(tex);
        System.out.println("  [默认 alwaysThrow=false] process() 返回回填文本: " + backfill);
        System.out.println("    → 模型看到错误文本可自我纠正/道歉，Agent 循环不崩溃");

        // ② 严格 processor：alwaysThrow=true → 直接抛出，应用自己兜底
        ToolExecutionExceptionProcessor strict = new DefaultToolExecutionExceptionProcessor(true);
        try {
            strict.process(tex);
        } catch (Exception e) {
            System.out.println("  [严格 alwaysThrow=true] process() 抛出: " + e.getClass().getSimpleName()
                    + " → 高风险写操作要用这个，不能让错误静默进上下文");
        }

        // ③ 白名单 rethrowExceptions：指定异常类型强制抛出
        ToolExecutionExceptionProcessor whitelist = DefaultToolExecutionExceptionProcessor.builder()
                .alwaysThrow(false)
                .rethrowExceptions(List.of(IllegalStateException.class))
                .build();
        ToolExecutionException critical = new ToolExecutionException(def,
                new IllegalStateException("鉴权失败（必须中断）"));
        try {
            whitelist.process(critical);
        } catch (Exception e) {
            System.out.println("  [白名单 rethrow] IllegalStateException 被强制抛出: " + e.getClass().getSimpleName()
                    + " → 源码 :62-64 按异常类型 isAssignableFrom 判定");
        }

        // ④ 非 RuntimeException 的 cause 永远直接抛出（源码 :66-70）
        ToolExecutionException checked = new ToolExecutionException(def, new Exception("checked 异常"));
        try {
            lenient.process(checked);
        } catch (Exception e) {
            System.out.println("  [checked cause] 即使 lenient 也强制抛出: " + e.getClass().getSimpleName()
                    + " → 源码 :66-70 非 RuntimeException 直接 rethrow");
        }

        // ⑤ 空 message 兜底：框架自动拼 "Exception occurred in tool: xxx (type)"
        ToolExecutionException blank = new ToolExecutionException(def, new RuntimeException());
        System.out.println("  [空 message] 兜底文本: " + lenient.process(blank));
    }

    // ============================================================
    // 场景2 · JSON 截断：检测 → 补全 → 降级
    // ============================================================
    /** 模拟模型结构化输出的目标对象（public 字段，Jackson 3 才能序列化/反序列化） */
    public static class Answer {
        public String answer;
        public int confidence;
        public List<String> sources;

        public Answer() {}
        public Answer(String answer, int confidence, List<String> sources) {
            this.answer = answer; this.confidence = confidence; this.sources = sources;
        }
        public String toString() {
            return "Answer{answer=" + answer + ", confidence=" + confidence + ", sources=" + sources + "}";
        }
    }

    static void demo2JsonTruncation() {
        System.out.println("\n----- 场景2 JSON 截断（检测→补全→降级）-----");
        JsonMapper mapper = JsonMapper.builder().build();

        String complete = "{\"answer\":\"住宿费每月800\",\"confidence\":90,\"sources\":[\"s1\",\"s2\"]}";
        // max_tokens 用尽导致的三种典型截断
        String cutMidString = "{\"answer\":\"住宿费每月800\",\"confidence\":90,\"sources\":[\"s1\",\"s2\"";
        String cutMidValue = "{\"answer\":\"住宿费每月800\",\"confidence\":9";
        String cutAfterComma = "{\"answer\":\"住宿费每月800\",\"confidence\":90,";

        // ① 完整 JSON：直接解析成功
        Answer ok = mapper.readValue(complete, Answer.class);
        System.out.println("  [完整] 解析成功: " + ok);

        // ② 截断 JSON：框架 readValue 直接抛 JacksonException（非受检，源码 BeanOutputConverter.java:194）
        for (String bad : List.of(cutMidString, cutMidValue, cutAfterComma)) {
            try {
                mapper.readValue(bad, Answer.class);
                System.out.println("  [截断] 意外成功（不该发生）");
            } catch (JacksonException e) {
                System.out.println("  [截断] readValue 抛 " + e.getClass().getSimpleName()
                        + "（非受检）: " + firstLine(e.getMessage()));
            }
        }

        // ③ 兜底：检测截断 → 补全 → 再解析
        for (String bad : List.of(cutMidString, cutMidValue, cutAfterComma)) {
            Decision d = parseWithRepair(mapper, bad, Answer.class);
            System.out.println("  [兜底] 原文=" + bad);
            System.out.println("         → degraded=" + d.degraded() + " reason=" + d.reason());
            System.out.println("         → answer=" + d.answer());
        }

        // ④ 隐蔽陷阱：断在数字中间，补全能解析但值已失真（90 → 9）
        String cutNumber = "{\"answer\":\"住宿费每月800\",\"confidence\":9";
        Decision dn = parseWithRepair(mapper, cutNumber, Answer.class);
        System.out.println("  [静默失真] 原文=" + cutNumber + " → answer=" + dn.answer()
                + "（注意 confidence 由 90 被截断成 9，补全不会纠正值！）");

        // ⑤ 真正无法修复：断在非法 token 中间 → 补全后仍解析失败 → L3 降级
        String hopeless = "{\"answer\": tru";
        Decision d = parseWithRepair(mapper, hopeless, Answer.class);
        System.out.println("  [降级] 原文=" + hopeless + " → degraded=" + d.degraded()
                + " reason=" + d.reason() + " answer=" + d.answer());
    }

    /** 三级兜底：原样解析 → 补全括号后解析 → 降级返回空结果 + 明确 reason */
    static <T> Decision parseWithRepair(JsonMapper mapper, String text, Class<T> type) {
        // L1 原样解析
        try {
            return new Decision(mapper.readValue(text, type).toString(), false, null);
        } catch (JacksonException e) {
            // 落到 L2
        }
        // L2 补全括号/引号/数组后再解析
        String repaired = repairJson(text);
        try {
            T obj = mapper.readValue(repaired, type);
            return new Decision(obj.toString(), true,
                    "JSON_TRUNCATED_REPAIRED: 检测到截断，补全结构后解析成功（DEGRADED）");
        } catch (JacksonException e) {
            // 落到 L3
        }
        // L3 降级：不静默返回 null，明确标注 reason 让上游提示用户重试
        return new Decision("", true,
                "JSON_UNREPAIRABLE: 截断严重无法补全，跳过结构化解析，请以纯文本重试或提高 max_tokens");
    }

    /** 结构性补全：按栈追踪未闭合的 { [ " ，逐个补回。演示兜底思路，非通用 JSON 修复器。 */
    static String repairJson(String s) {
        StringBuilder b = new StringBuilder(s.trim());
        // 若断在字符串中间（引号未闭合），先补引号
        boolean inString = false;
        boolean escaped = false;
        for (int i = 0; i < b.length(); i++) {
            char c = b.charAt(i);
            if (escaped) { escaped = false; continue; }
            if (c == '\\') { escaped = true; continue; }
            if (c == '"') { inString = !inString; }
        }
        if (inString) b.append('"');
        // 若断在数字/布尔中间（以分隔符结尾），去掉尾部分隔符
        while (b.length() > 0) {
            char last = b.charAt(b.length() - 1);
            if (last == ',' || last == ':') b.deleteCharAt(b.length() - 1);
            else break;
        }
        // 按未闭合的括号栈补齐
        int brace = 0, bracket = 0;
        inString = false; escaped = false;
        for (int i = 0; i < b.length(); i++) {
            char c = b.charAt(i);
            if (escaped) { escaped = false; continue; }
            if (c == '\\') { escaped = true; continue; }
            if (c == '"') { inString = !inString; continue; }
            if (inString) continue;
            if (c == '{') brace++;
            else if (c == '}') brace--;
            else if (c == '[') bracket++;
            else if (c == ']') bracket--;
        }
        while (bracket-- > 0) b.append(']');
        while (brace-- > 0) b.append('}');
        return b.toString();
    }

    // ============================================================
    // 场景3 · 检索为空：分层兜底，拒绝幻觉
    // ============================================================
    record Chunk(String id, double score) {}

    static void demo3EmptyRetrieval() {
        System.out.println("\n----- 场景3 检索为空（分层兜底，拒绝幻觉）-----");

        List<Chunk> empty = List.of();                       // 权限过滤后无文档
        List<Chunk> lowScore = List.of(                      // 有结果但分数都低于阈值
                new Chunk("c1", 0.28), new Chunk("c2", 0.31));
        List<Chunk> good = List.of(                          // 正常命中
                new Chunk("c1", 0.86), new Chunk("c2", 0.79));

        Decision d0 = retrieveWithFallback(empty, 0.5);
        System.out.println("  [空结果] degraded=" + d0.degraded() + " reason=" + d0.reason());
        System.out.println("           answer=" + d0.answer());

        Decision d1 = retrieveWithFallback(lowScore, 0.5);
        System.out.println("  [低分] degraded=" + d1.degraded() + " reason=" + d1.reason());
        System.out.println("           answer=" + d1.answer());

        Decision d2 = retrieveWithFallback(good, 0.5);
        System.out.println("  [正常] degraded=" + d2.degraded() + " answer=" + d2.answer());
    }

    /** 检索兜底：空结果 → 明确"未找到"，绝不编造；低分 → 标注低置信；正常 → 直接生成 */
    static Decision retrieveWithFallback(List<Chunk> hits, double threshold) {
        if (hits == null || hits.isEmpty()) {
            // 关键：空结果时跳过模型调用（省 token + 防幻觉），返回明确兜底话术
            return new Decision(
                    "抱歉，知识库中暂时没有相关内容，建议换个说法或联系管理员补充资料。",
                    true,
                    "RETRIEVAL_EMPTY: 无命中，跳过 LLM 调用，返回兜底话术（拒绝幻觉）");
        }
        List<Chunk> above = new ArrayList<>();
        for (Chunk c : hits) if (c.score() >= threshold) above.add(c);
        if (above.isEmpty()) {
            double best = hits.stream().max(Comparator.comparingDouble(Chunk::score)).get().score();
            return new Decision(
                    "知识库中相关度较低（最高 " + String.format("%.2f", best) + "），以下答案仅供参考。",
                    true,
                    "RETRIEVAL_LOW_SCORE: 全部低于阈值 " + threshold + "，标注低置信后降级生成");
        }
        return new Decision(
                "基于 " + above.size() + " 个高相关片段生成答案（top score="
                        + String.format("%.2f", above.get(0).score()) + "）",
                false, null);
    }

    static String firstLine(String s) {
        if (s == null) return "(no message)";
        int i = s.indexOf('\n');
        return i < 0 ? s : s.substring(0, i);
    }
}
