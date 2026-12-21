package demo;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.Executors;

/**
 * Day13 · 状态恢复 + Token 预算降级联调（可演示系统）。
 * 纯 JDK HttpServer + Jackson 3 落盘，零 Spring 依赖，curl 可验证。
 * 复用：Day4 权限过滤 / Day5 检索 / Day8 状态落盘恢复 / Day9 Token降级
 *      / Day10 空检索兜底 / Day11 编排 / Day12 审批边界。
 *
 * 运行：
 *   CP=$(cat cp.txt)
 *   javac -encoding UTF-8 -cp "$CP" -d out src/DemoServer.java
 *   java -Dfile.encoding=UTF-8 -cp "out;$CP" demo.DemoServer
 * 另开终端用 curl 验证（见 README 验收清单）。
 */
public class DemoServer {
    static final ObjectMapper MAPPER = JsonMapper.builder().build();
    // 落盘目录指向你的练习目录（改这里即可换位置）
    static final Path STATE_DIR = Path.of("F:/WorkBuddy/day13-practice/states");

    // 模拟余额库（写链路用，进程内；真实项目是 DB）
    static final Map<String, Integer> BALANCE = new HashMap<>(Map.of("E1001", 15));

    // 模拟知识库：tenant + docType + 检索关键词 + 相关性分 + token 成本
    record Chunk(String id, String tenant, String docType, String keyword, double score, int tokens, String answer) {}
    static final List<Chunk> KB = List.of(
            new Chunk("c-hotel", "t1", "PUBLIC", "住宿费", 0.92, 40, "一线城市住宿费上限 800 元/晚，需发票。"),
            new Chunk("c-leave", "t1", "PUBLIC", "年假", 0.85, 35, "入职满一年享 15 天年假。"),
            new Chunk("c-meal", "t1", "PUBLIC", "餐补", 0.41, 30, "餐补每餐 30 元。"),
            new Chunk("c-salary", "t2", "HR_ONLY", "薪资", 0.99, 25, "（敏感）总监月薪 80000。")
    );

    public static void main(String[] args) throws Exception {
        Files.createDirectories(STATE_DIR);
        HttpServer server = HttpServer.create(new InetSocketAddress(18080), 0);
        server.createContext("/", DemoServer::dispatch);          // 一个入口，按 path 分流
        server.setExecutor(Executors.newFixedThreadPool(4));
        server.start();
        System.out.println("========== Day13 联调服务已启动 http://localhost:18080 ==========");
        System.out.println("接口：/health  /ask?q=&budget=&tenant=  /apply?session=&days=");
        System.out.println("      /state?session=  /recover?session=  /  (演示页)");
        System.out.println("按 Ctrl+C 停止");
    }

    // ============ 统一分发（对应 Day11 编排层 handle()）============
    static void dispatch(HttpExchange ex) throws IOException {
        String path = ex.getRequestURI().getPath();
        Map<String, String> q = query(ex.getRequestURI().getRawQuery());
        try {
            String resp;
            String ctype = "text/plain; charset=UTF-8";
            switch (path) {
                case "/health" -> resp = "OK: Day13 demo server alive";
                case "/ask" -> resp = ask(q.get("q"), q.get("tenant"),
                        parseInt(q.get("budget"), 100));                 // 读链路 + Token 降级
                case "/apply" -> resp = apply(q.get("session"),
                        parseInt(q.get("days"), 3));                     // 写链路 + 幂等落盘
                case "/state" -> resp = state(q.get("session"));          // 查看落盘状态
                case "/recover" -> resp = recover(q.get("session"));      // 崩溃恢复续跑
                case "/" -> { resp = HTML_PAGE; ctype = "text/html; charset=UTF-8"; }
                default -> { resp = "404 Not Found: " + path; }
            }
            send(ex, 200, ctype, resp);
        } catch (Exception e) {
            send(ex, 500, "text/plain; charset=UTF-8",
                    "ERROR: " + e.getClass().getSimpleName() + " " + e.getMessage());
        } finally {
            ex.close();
        }
    }

    // ============ 读链路：权限过滤 → 检索 → Token预算降级 → 空结果兜底 ============
    static String ask(String q, String tenant, int budget) {
        if (q == null || tenant == null) return "参数缺失：需 q 和 tenant";
        StringBuilder sb = new StringBuilder();
        sb.append("查询='").append(q).append("' tenant=").append(tenant).append(" budget=").append(budget).append("\n");

        // ① 权限预过滤（Day4）：tenant + PUBLIC 双过滤，敏感/跨租户文档剔除
        List<Chunk> visible = new ArrayList<>();
        for (Chunk c : KB)
            if (tenant.equals(c.tenant()) && "PUBLIC".equals(c.docType())) visible.add(c);
        sb.append("[权限预过滤] 可见 ").append(visible.size()).append(" 篇（含 tenant+PUBLIC 双过滤）\n");

        // ② 检索（Day5）：关键词命中
        List<Chunk> hits = new ArrayList<>();
        for (Chunk c : visible) if (q.contains(c.keyword())) hits.add(c);

        // ③ 空结果兜底（Day10）：拒绝幻觉，跳过 LLM
        if (hits.isEmpty()) {
            sb.append("[降级] degraded=true reason=RETRIEVAL_EMPTY\n");
            sb.append("答案：抱歉，知识库中暂时没有相关内容，建议换个说法或联系管理员。\n");
            return sb.toString();
        }

        // ④ Token 预算降级（Day9）：按相关性降序，超预算从最低相关逐个砍
        hits.sort(Comparator.comparingDouble(Chunk::score).reversed());
        List<Chunk> kept = new ArrayList<>(hits);
        int total = kept.stream().mapToInt(Chunk::tokens).sum();
        List<String> removed = new ArrayList<>();
        while (total > budget && !kept.isEmpty()) {
            Chunk drop = kept.remove(kept.size() - 1);
            total -= drop.tokens();
            removed.add(drop.id());
        }
        sb.append("[Token降级] 原始tokens=").append(hits.stream().mapToInt(Chunk::tokens).sum())
          .append(" 预算=").append(budget).append(" 砍掉低相关=").append(removed)
          .append(" 保留=").append(kept.stream().map(Chunk::id).toList()).append("\n");
        if (kept.isEmpty()) {
            sb.append("[降级] degraded=true reason=TOKEN_BUDGET_EXCEEDED 预算不足以容纳任何片段，跳过模型调用\n");
            return sb.toString();
        }
        boolean degraded = !removed.isEmpty();
        sb.append("[结果] degraded=").append(degraded).append(" reason=")
          .append(degraded ? "已截断低相关片段 " + removed : "null").append("\n");
        sb.append("答案：").append(kept.get(0).answer()).append("（来源:").append(kept.get(0).id()).append("）\n");
        return sb.toString();
    }

    // ============ 写链路：抽参 → 校验 → 幂等落盘（Day6/7/8）============
    static String apply(String session, int days) {
        if (session == null) return "参数缺失：需 session";
        StringBuilder sb = new StringBuilder();
        sb.append("session=").append(session).append(" days=").append(days).append("\n");

        // 强校验（Day6）
        if (days < 1 || days > 20) {
            sb.append("[拦截] degraded=true reason=VALIDATION_FAILED days=").append(days).append(" 超出 1~20，未落库\n");
            return sb.toString();
        }
        AgentState st = load(session);
        if (st == null) { st = new AgentState(); st.sessionId = session; st.completedCalls = new LinkedHashMap<>(); }

        // 幂等（Day8）：session + tool#argsHash
        String key = "submitLeaveRequest#" + argsHash("{\"session\":\"" + session + "\",\"days\":" + days + "}");
        if (st.completedCalls.containsKey(key)) {
            sb.append("[幂等] degraded=true reason=IDEMPOTENT_SKIP 同 session 同参数，不重复执行\n");
            sb.append("余额 E1001=").append(BALANCE.get("E1001")).append("（未变）\n");
            return sb.toString();
        }

        int left = BALANCE.get("E1001") - days;
        if (left < 0) {
            sb.append("[拦截] degraded=true reason=BALANCE_INSUFFICIENT 余额不足，未落库\n");
            return sb.toString();
        }
        // 执行写 + 落盘 checkpoint（Day8）
        BALANCE.put("E1001", left);
        st.completedCalls.put(key, "请假" + days + "天，余额" + left);
        st.currentStep++;
        st.intermediateResults.add("step" + st.currentStep + ": 扣" + days + "天→余额" + left);
        st.status = "COMPLETED";
        save(st);
        sb.append("[执行] 写操作落地，余额 E1001=").append(left).append("\n");
        sb.append("[落盘] 状态已保存，completedCalls=").append(st.completedCalls.size())
          .append(" currentStep=").append(st.currentStep).append("\n");
        return sb.toString();
    }

    // ============ 查看落盘状态（Day8）============
    static String state(String session) {
        if (session == null) return "参数缺失：需 session";
        AgentState st = load(session);
        if (st == null) return "session=" + session + " 无落盘状态（文件不存在）";
        try {
            return "session=" + session + "\n" + MAPPER.writerWithDefaultPrettyPrinter().writeValueAsString(st);
        } catch (Exception e) { return "序列化失败: " + e.getMessage(); }
    }

    // ============ 崩溃恢复续跑（Day8 + Day11 编排）============
    static String recover(String session) {
        if (session == null) return "参数缺失：需 session";
        AgentState st = load(session);
        if (st == null) return "session=" + session + " 无状态可恢复";
        StringBuilder sb = new StringBuilder();
        sb.append("恢复前：status=").append(st.status).append(" currentStep=").append(st.currentStep)
          .append(" completedCalls=").append(st.completedCalls.size()).append(" 余额=").append(BALANCE.get("E1001")).append("\n");

        // 模拟"续跑"：已完成调用直接跳过（幂等核心），绝不重复扣款
        int skipped = st.completedCalls.size();
        st.status = "RESUMED_COMPLETED";
        save(st);
        sb.append("[恢复] 跳过 ").append(skipped).append(" 个已完成调用（幂等），续跑完成\n");
        sb.append("恢复后：status=").append(st.status).append(" 余额 E1001=").append(BALANCE.get("E1001"))
          .append("（应为 12 而非 9：写操作未重复执行）\n");
        return sb.toString();
    }

    // ============ 状态对象（Jackson 3 落盘，字段必须 public，Day8 坑）============
    public static class AgentState {
        public String sessionId;
        public int currentStep;
        public Map<String, String> completedCalls = new LinkedHashMap<>();
        public List<String> intermediateResults = new ArrayList<>();
        public String status = "RUNNING";
        public AgentState() {}
    }

    static void save(AgentState st) {
        try { Files.writeString(file(st.sessionId), MAPPER.writeValueAsString(st), StandardCharsets.UTF_8); }
        catch (IOException e) { throw new RuntimeException(e); }
    }
    static AgentState load(String session) {
        try {
            Path f = file(session);
            if (!Files.exists(f)) return null;
            return MAPPER.readValue(Files.readString(f, StandardCharsets.UTF_8), AgentState.class);
        } catch (IOException e) { throw new RuntimeException(e); }
    }
    static Path file(String session) { return STATE_DIR.resolve(session + ".json"); }

    static String argsHash(String json) {
        String canonical = json.replaceAll("\\s+", "");
        try {
            byte[] d = MessageDigest.getInstance("SHA-256").digest(canonical.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (byte b : d) sb.append(String.format("%02x", b));
            return sb.toString().substring(0, 16);
        } catch (Exception e) { throw new RuntimeException(e); }
    }

    // ============ 极简 HTML 演示页（不做前端框架，纯静态）============
    static final String HTML_PAGE = """
<!DOCTYPE html><html lang="zh"><head><meta charset="utf-8"><title>Day13 联调演示</title>
<style>body{font-family:sans-serif;max-width:760px;margin:32px auto}code{background:#eee;padding:2px 6px}a{margin-right:14px}</style></head>
<body><h1>Day13 状态恢复 + Token 降级联调</h1>
<p>点链接用 curl 同源接口验证（本页仅静态，无前端逻辑）：</p>
<ul>
<li><a href="/ask?q=%E4%BD%8F%E5%AE%BF%E8%B4%B9%E6%8A%A5%E5%A4%9A%E5%B0%91&budget=100&tenant=t1">RAG 问答（预算充足）</a></li>
<li><a href="/ask?q=%E4%BD%8F%E5%AE%BF%E8%B4%B9&budget=20&tenant=t1">Token 预算降级（budget=20）</a></li>
<li><a href="/ask?q=%E8%96%AA%E8%B5%84&tenant=t1">空检索拒绝幻觉（越权）</a></li>
<li><a href="/apply?session=s1&days=3">提交申请（写+落盘）</a></li>
<li><a href="/state?session=s1">查看落盘状态</a></li>
<li><a href="/recover?session=s1">崩溃恢复续跑</a></li>
</ul>
<p>接口一览：<code>/health</code> <code>/ask</code> <code>/apply</code> <code>/state</code> <code>/recover</code></p>
</body></html>
""";

    // ============ HTTP 工具方法 ============
    static void send(HttpExchange ex, int code, String ctype, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().set("Content-Type", ctype);
        ex.sendResponseHeaders(code, bytes.length);   // ★ 字节数，不是字符数
        ex.getResponseBody().write(bytes);
    }
    static Map<String, String> query(String raw) {
        Map<String, String> m = new HashMap<>();
        if (raw == null) return m;
        for (String pair : raw.split("&")) {
            String[] kv = pair.split("=", 2);
            if (kv.length == 2) m.put(URLDecoder.decode(kv[0], StandardCharsets.UTF_8),
                    URLDecoder.decode(kv[1], StandardCharsets.UTF_8));
        }
        return m;
    }
    static int parseInt(String s, int def) {
        try { return s == null ? def : Integer.parseInt(s); } catch (NumberFormatException e) { return def; }
    }
}
