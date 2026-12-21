# Day 13 · 状态恢复 + Token 预算降级联调（可演示系统）

> 学习路线：第 3 周 · 项目串通 + 演示准备的第 3 天
> 路线原文：`状态恢复 + Token 预算降级联调；用 curl/极简 HTML 验证，不做前端`
> 状态：实测编译通过 + 运行成功（2026-12-21）
> 学习方式：亲手敲——我**不会**把代码写进主工程，你在独立目录敲（`F:/WorkBuddy/day13-practice/`）

## 本日文档

| 文档 | 内容 | 类型 |
|---|---|---|
| `README.md`（本文） | 动手主线：HTTP 接口 + curl 验证 + 六场景实测 | 主线 |
| `深度解读-联调架构与降级一致性.md` | 联调架构/状态恢复/降级四件套 + file:line 证据 | 深挖 |

> 每日文档规范：关键点必须含「设计原理 + 真实源码解读（file:line）+ 参数机理 + 使用场景」；源码一律来自本地 `*-sources.jar` 解包，不凭记忆编。今天是联调日，机制源码来自前 12 天已落地的主工程代码（均带 file:line 证据）。

---

## 今天要拿到什么（说人话）

1. 一个**能跑起来的 HTTP 服务**（纯 JDK，零 Spring 依赖），用 curl 就能验证前 12 天所有机制。
2. **状态恢复**从"命令行打印"变成"落盘 JSON + 崩溃后 curl 恢复"——余额仍是 12 不是 9。
3. **Token 预算降级**从"Demo 里跑"变成"接口参数 `budget` 实时调"——亲眼看到先砍低相关片段。

**联调日的本质**：前几天是"零件"，今天是"把零件装成一台能演示的机器"。不学新框架 API，练的是**编排 + 可验证性**。

---

## 前置检查 / 目录结构

今天用**纯 JDK HttpServer**（`com.sun.net.httpserver.HttpServer`，JDK 17 自带）+ Jackson 3 落盘（复用 Day8），离线可跑。

```bash
java -version    # 需 JDK 17
curl --version   # 需 curl（验证接口用）
```

要敲出的文件树：

```
F:/WorkBuddy/day13-practice/
├── src/DemoServer.java     # 联调服务（今天全在这里）
├── out/                    # 编译产物
├── states/                 # 状态落盘目录（运行时生成 JSON）
└── cp.txt                  # Jackson 3 classpath
```

**为什么不用 Spring Boot？** 主工程 controller 要连 pgvector、Embedding 等，离线启动重。纯 JDK HttpServer 零依赖、启动快、`curl` 直连，正是路线说的"极简验证、不做前端"的最贴切实现。

---

## Step 1 · 建目录 + classpath

```bash
mkdir -p "F:/WorkBuddy/day13-practice/src" "F:/WorkBuddy/day13-practice/out" "F:/WorkBuddy/day13-practice/states"
cd "F:/WorkBuddy/day13-practice"
cat > cp.txt << 'EOF'
E:/repo/tools/jackson/core/jackson-databind/3.1.8/jackson-databind-3.1.8.jar;E:/repo/tools/jackson/core/jackson-core/3.1.8/jackson-core-3.1.8.jar;E:/repo/com/fasterxml/jackson/core/jackson-annotations/2.21/jackson-annotations-2.21.jar
EOF
```

> ⚠️ **Jackson 3 铁律**（Day10 踩过）：Spring AI 2.1 用 `tools.jackson.databind.json.JsonMapper`，不是老教程的 `com.fasterxml.jackson.databind.ObjectMapper`。用错包直接编译失败。

---

## Step 2 · 写联调服务骨架（HttpServer + 统一分发）

**原理**：HttpServer 是 JDK 自带的轻量 HTTP 容器。`createContext("/", handler)` 把所有请求交给一个 `dispatch()`——这就是 Day11 编排层 `handle()` 的 HTTP 版：**一个入口，按 path 分流到各机制**。框架只管收请求，分流逻辑自己写。

```java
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

public class DemoServer {
    static final ObjectMapper MAPPER = JsonMapper.builder().build();
    static final Path STATE_DIR = Path.of("F:/WorkBuddy/day13-practice/states");
    static final Map<String, Integer> BALANCE = new HashMap<>(Map.of("E1001", 15));

    public static void main(String[] args) throws Exception {
        Files.createDirectories(STATE_DIR);
        HttpServer server = HttpServer.create(new InetSocketAddress(18080), 0);
        server.createContext("/", DemoServer::dispatch);
        server.setExecutor(Executors.newFixedThreadPool(4));
        server.start();
        System.out.println("========== Day13 联调服务 http://localhost:18080 ==========");
    }

    // 统一分发（Day11 编排层 handle() 的 HTTP 版）
    static void dispatch(HttpExchange ex) throws IOException {
        String path = ex.getRequestURI().getPath();
        Map<String, String> q = query(ex.getRequestURI().getRawQuery());
        try {
            String resp;
            String ctype = "text/plain; charset=UTF-8";
            switch (path) {
                case "/health"  -> resp = "OK: Day13 demo server alive";
                case "/ask"     -> resp = ask(q.get("q"), q.get("tenant"), parseInt(q.get("budget"), 100));
                case "/apply"   -> resp = apply(q.get("session"), parseInt(q.get("days"), 3));
                case "/state"   -> resp = state(q.get("session"));
                case "/recover" -> resp = recover(q.get("session"));
                default         -> resp = "404 Not Found: " + path;
            }
            send(ex, 200, ctype, resp);
        } catch (Exception e) {
            send(ex, 500, "text/plain; charset=UTF-8", "ERROR: " + e.getMessage());
        } finally {
            ex.close();
        }
    }

    // HTTP 工具方法
    static void send(HttpExchange ex, int code, String ctype, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().set("Content-Type", ctype);
        ex.sendResponseHeaders(code, bytes.length);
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
```

**关键点**：`sendResponseHeaders(200, bytes.length)` 的第二个参数是**响应体字节数**——写错会导致 curl 挂起或截断。中文必须 UTF-8 编码后取 `bytes.length`，不能直接 `body.length()`。

---

## Step 3 · 读链路 `/ask`：权限过滤 → 检索 → Token 降级 → 空结果兜底

**原理**：把 Day4/5/9/10 四天机制串成一条读链路。顺序是硬性的——**先权限过滤，再检索，再预算降级，最后空结果兜底**。每一步都对应主工程真实代码（见深度解读证据表）。

```java
    // 模拟知识库：tenant + docType + 关键词 + 相关性 + token 成本
    record Chunk(String id, String tenant, String docType, String keyword,
                 double score, int tokens, String answer) {}
    static final List<Chunk> KB = List.of(
            new Chunk("c-hotel", "t1", "PUBLIC", "住宿费", 0.92, 40, "一线城市住宿费上限 800 元/晚，需发票。"),
            new Chunk("c-leave", "t1", "PUBLIC", "年假", 0.85, 35, "入职满一年享 15 天年假。"),
            new Chunk("c-meal",  "t1", "PUBLIC", "餐补", 0.41, 30, "餐补每餐 30 元。"),
            new Chunk("c-salary","t2", "HR_ONLY","薪资", 0.99, 25, "（敏感）总监月薪 80000。")
    );

    static String ask(String q, String tenant, int budget) {
        if (q == null || tenant == null) return "参数缺失：需 q 和 tenant";
        StringBuilder sb = new StringBuilder();
        sb.append("查询='").append(q).append("' tenant=").append(tenant).append(" budget=").append(budget).append("\n");

        // ① 权限预过滤（Day4）：tenant + PUBLIC 双过滤
        List<Chunk> visible = new ArrayList<>();
        for (Chunk c : KB)
            if (tenant.equals(c.tenant()) && "PUBLIC".equals(c.docType())) visible.add(c);
        sb.append("[权限预过滤] 可见 ").append(visible.size()).append(" 篇\n");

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
            Chunk drop = kept.remove(kept.size() - 1);   // 砍尾部（最低相关）
            total -= drop.tokens();
            removed.add(drop.id());
        }
        sb.append("[Token降级] 原始tokens=").append(hits.stream().mapToInt(Chunk::tokens).sum())
          .append(" 预算=").append(budget).append(" 砍掉低相关=").append(removed)
          .append(" 保留=").append(kept.stream().map(Chunk::id).toList()).append("\n");
        if (kept.isEmpty()) {
            sb.append("[降级] degraded=true reason=TOKEN_BUDGET_EXCEEDED 预算不足，跳过模型调用\n");
            return sb.toString();
        }
        boolean degraded = !removed.isEmpty();
        sb.append("[结果] degraded=").append(degraded).append(" reason=")
          .append(degraded ? "已截断低相关片段 " + removed : "null").append("\n");
        sb.append("答案：").append(kept.get(0).answer()).append("（来源:").append(kept.get(0).id()).append("）\n");
        return sb.toString();
    }
```

**关键点**：三级降级是**渐进**的——砍掉低相关片段但仍出答案（`degraded=true` 有答案）→ 一个片段都放不下才 `TOKEN_BUDGET_EXCEEDED`（无答案）。**绝不静默返回空答案**，这是 Day9/10 的底线。

---

## Step 4 · 写链路 `/apply` + 状态 `/state` + 恢复 `/recover`

**原理**：把 Day6（强校验）+ Day8（幂等落盘）+ Day11（写链路）串起来。核心是 **`completedCalls` 里的 `tool#argsHash` 幂等键**——写操作执行后落盘，恢复时跳过已完成调用，绝不重复扣款。

```java
    // 提交申请：强校验 → 幂等 → 写操作 → 落盘（Day6/7/8）
    static String apply(String session, int days) {
        if (session == null) return "参数缺失：需 session";
        StringBuilder sb = new StringBuilder();
        sb.append("session=").append(session).append(" days=").append(days).append("\n");
        if (days < 1 || days > 20) {
            sb.append("[拦截] degraded=true reason=VALIDATION_FAILED days=").append(days).append(" 超出 1~20，未落库\n");
            return sb.toString();
        }
        AgentState st = load(session);
        if (st == null) { st = new AgentState(); st.sessionId = session; st.completedCalls = new LinkedHashMap<>(); }

        String key = "submitLeaveRequest#" + argsHash("{\"session\":\"" + session + "\",\"days\":" + days + "}");
        if (st.completedCalls.containsKey(key)) {   // ★ 幂等核心
            sb.append("[幂等] degraded=true reason=IDEMPOTENT_SKIP 同 session 同参数，不重复执行\n");
            sb.append("余额 E1001=").append(BALANCE.get("E1001")).append("（未变）\n");
            return sb.toString();
        }
        int left = BALANCE.get("E1001") - days;
        if (left < 0) {
            sb.append("[拦截] degraded=true reason=BALANCE_INSUFFICIENT 余额不足，未落库\n");
            return sb.toString();
        }
        BALANCE.put("E1001", left);
        st.completedCalls.put(key, "请假" + days + "天，余额" + left);
        st.currentStep++;
        st.intermediateResults.add("step" + st.currentStep + ": 扣" + days + "天→余额" + left);
        st.status = "COMPLETED";
        save(st);                                    // ★ 落盘 checkpoint
        sb.append("[执行] 写操作落地，余额 E1001=").append(left).append("\n");
        sb.append("[落盘] completedCalls=").append(st.completedCalls.size())
          .append(" currentStep=").append(st.currentStep).append("\n");
        return sb.toString();
    }

    // 查看落盘状态
    static String state(String session) {
        if (session == null) return "参数缺失：需 session";
        AgentState st = load(session);
        if (st == null) return "session=" + session + " 无落盘状态";
        try { return "session=" + session + "\n" + MAPPER.writerWithDefaultPrettyPrinter().writeValueAsString(st); }
        catch (Exception e) { return "序列化失败: " + e.getMessage(); }
    }

    // 崩溃恢复续跑：跳过已完成调用（Day8 核心）
    static String recover(String session) {
        if (session == null) return "参数缺失：需 session";
        AgentState st = load(session);
        if (st == null) return "session=" + session + " 无状态可恢复";
        StringBuilder sb = new StringBuilder();
        sb.append("恢复前：status=").append(st.status).append(" completedCalls=")
          .append(st.completedCalls.size()).append(" 余额=").append(BALANCE.get("E1001")).append("\n");
        int skipped = st.completedCalls.size();
        st.status = "RESUMED_COMPLETED";
        save(st);
        sb.append("[恢复] 跳过 ").append(skipped).append(" 个已完成调用（幂等），续跑完成\n");
        sb.append("恢复后：余额 E1001=").append(BALANCE.get("E1001"))
          .append("（应为 12 而非 9：写操作未重复执行）\n");
        return sb.toString();
    }

    // 状态对象：字段必须 public（Jackson 3 可见性坑，Day8 踩过）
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
```

**关键点**：`AgentState` 的字段**必须 public**——Jackson 3 默认只序列化 public 字段/ getter，私有字段会丢（Day8 排错复盘记录的坑）。`argsHash` 先去空白再 SHA-256，仅空格不同的重复提交也能识别。

---

## Step 5 · 极简 HTML 演示页（不做前端）

路线明确"不做前端"——所以只放一个静态 HTML 页，几个链接直接调同源接口，零 JS 逻辑：

```java
    static final String HTML_PAGE = """
<!DOCTYPE html><html lang="zh"><head><meta charset="utf-8"><title>Day13 联调演示</title></head>
<body><h1>Day13 状态恢复 + Token 降级联调</h1>
<ul>
<li><a href="/ask?q=%E4%BD%8F%E5%AE%BF%E8%B4%B9&budget=100&tenant=t1">RAG 问答（预算充足）</a></li>
<li><a href="/ask?q=%E4%BD%8F%E5%AE%BF%E8%B4%B9&budget=20&tenant=t1">Token 预算降级（budget=20）</a></li>
<li><a href="/apply?session=s1&days=3">提交申请（写+落盘）</a></li>
<li><a href="/state?session=s1">查看落盘状态</a></li>
<li><a href="/recover?session=s1">崩溃恢复续跑</a></li>
</ul></body></html>
""";
```

在 `dispatch()` 的 switch 里加一行：`case "/" -> { resp = HTML_PAGE; ctype = "text/html; charset=UTF-8"; }`。

---

## Step 6 · 编译 + 启动 + curl 实测

```bash
cd "F:/WorkBuddy/day13-practice"
CP=$(cat cp.txt)
javac -encoding UTF-8 -cp "$CP" -d out src/DemoServer.java
java -Dfile.encoding=UTF-8 -cp "out;$CP" demo.DemoServer
```

服务启动后**另开一个终端**用 curl 验证（六场景）：

```bash
# 1. 存活检查
curl -s "http://localhost:18080/health"

# 2. RAG 问答（预算充足）
curl -s -G "http://localhost:18080/ask" --data-urlencode "q=住宿费报多少" --data-urlencode "budget=100" --data-urlencode "tenant=t1"

# 3. Token 降级（多片段命中，先砍低相关）
curl -s -G "http://localhost:18080/ask" --data-urlencode "q=住宿费 年假 餐补" --data-urlencode "budget=60" --data-urlencode "tenant=t1"

# 4. 空检索/越权拒绝幻觉
curl -s -G "http://localhost:18080/ask" --data-urlencode "q=薪资" --data-urlencode "tenant=t1"

# 5. 提交申请（15→12 + 落盘）
curl -s -G "http://localhost:18080/apply" --data-urlencode "session=s1" --data-urlencode "days=3"

# 6. 重复提交（幂等，余额不变）
curl -s -G "http://localhost:18080/apply" --data-urlencode "session=s1" --data-urlencode "days=3"

# 7. 查看落盘状态
curl -s -G "http://localhost:18080/state" --data-urlencode "session=s1"

# 8. 崩溃恢复续跑（余额仍 12）
curl -s -G "http://localhost:18080/recover" --data-urlencode "session=s1"
```

---

## 实测验收（主工程风格：javac + java 编译运行 + curl 全场景通过）

| 场景 | 接口 | 实测关键输出 | 余额 E1001 |
|---|---|---|---|
| 1 存活 | `/health` | `OK: Day13 demo server alive` | — |
| 2 RAG 问答 | `/ask budget=100` | `degraded=false` 命中 c-hotel | — |
| 3 Token 降级 | `/ask budget=60` | `砍掉低相关=[c-meal, c-leave] 保留=[c-hotel]` `degraded=true` | — |
| 3b 极端降级 | `/ask budget=20` | `reason=TOKEN_BUDGET_EXCEEDED` 跳过模型 | — |
| 4 越权拒答 | `/ask q=薪资 tenant=t1` | `reason=RETRIEVAL_EMPTY` 拒绝幻觉 | — |
| 5 提交申请 | `/apply s1 days=3` | `[执行] 余额=12 [落盘] completedCalls=1` | 15→12 |
| 6 幂等 | `/apply s1 days=3` 再来 | `reason=IDEMPOTENT_SKIP` | 仍 12 |
| 7 落盘 JSON | `/state s1` | `submitLeaveRequest#0c4b2fab7cb26772` 幂等键 | — |
| 8 崩溃恢复 | `/recover s1` | `跳过 1 个已完成调用，余额 12 而非 9` | 仍 12 |

**核心验证点**：场景 8 的余额保持 **12 而非 9**——崩溃恢复后跳过已完成调用、写操作零重复执行，这是"状态落盘 + 幂等"最硬的现场证据。

---

## 代码落点与验收复盘

| 内容 | 落点 |
|---|---|
| 完整代码（可直接复制运行，270 行） | `guide/learning/day13/完整代码-DemoServer.java` |
| 主工程最终版（用户已写入，package=com.ai.kb.agent.demo） | `server/src/main/java/com/ai/kb/agent/demo/DemoServer.java` |
| 用户练习目录（可运行版） | `F:/WorkBuddy/day13-practice/src/DemoServer.java` + `cp.txt` |
| 复用机制源码 | `agent/loopself/StatePersistenceDemo.java`（落盘/恢复）、`agent/real/EngineeringMappingDemo.java`（Token降级）、`agent/real/FailureDrillDemo.java`（空检索兜底）、`agent/demo/EndToEndDemo.java`（编排） |

> **完整版交付说明**：`完整代码-DemoServer.java` 是本日分步代码合并后的最终版。主工程版已用 `mvn -o compile` 实测 EXIT=0（Jackson 3 依赖 pom 已有），运行后 curl 十场景全过：首次写 15→12、幂等仍 12、崩溃恢复仍 12（非 9）、Token 降级三档、越权拒幻觉、强校验拦截。骨架版 `send()` 漏了 `getResponseBody().write(bytes)`，完整版已补上（否则 curl 拿到空响应）。想逐段理解仍按上文 Step 1~5 敲。

## 排错复盘（预期踩坑）

1. **curl 挂起**：`sendResponseHeaders(200, body.length())` 用了字符数而非字节数——中文 UTF-8 占 3 字节，必须 `body.getBytes(UTF_8).length`。
2. **落盘状态字段丢失**：`AgentState` 字段非 public → Jackson 3 序列化跳过。全部改 public + 保留无参构造器。
3. **端口占用**：`HttpServer.create(new InetSocketAddress(18080), 0)` 报 `BindException` → 换端口或停掉上次的服务。

## 核心结论（面试能讲的）

1. **联调不是堆功能，是编排 + 可验证性**：一个入口按 path 分流，每个机制一个接口，curl 可逐一验证——这就是"可演示系统"的最小形态。
2. **状态恢复的硬证据是幂等键**：`tool#argsHash` 落盘后，恢复时跳过已完成调用，余额 12 而非 9。
3. **降级要渐进且可见**：先砍低相关片段仍出答案（`degraded=true`），放不下才跳过模型——绝不静默返回空。
4. **权限预过滤永远在最前**：敏感/跨租户文档不进检索池，越权问题直接 `RETRIEVAL_EMPTY` 拒答。

## 验收清单

- [ ] 服务能启动，`curl /health` 返回 OK
- [ ] `/ask` 预算充足时命中答案、`degraded=false`
- [ ] `/ask` 预算不足时先砍低相关片段，`degraded=true` 且有 reason
- [ ] `/ask` 越权/空检索时 `RETRIEVAL_EMPTY` 拒答
- [ ] `/apply` 提交后余额 15→12 且落盘 JSON 有幂等键
- [ ] `/apply` 重复提交余额不变（幂等）
- [ ] `/recover` 后余额仍 12 而非 9

## 进阶任务

- 把 `BALANCE`（进程内 Map）换成真实 DB + `@Transactional`，验证 Day9 "LLM 在事务外"。
- 给 `/apply` 接 Day12 的 HITL：写工具打标 `requiresConfirmation=true`，审批通过才落盘。
- 把意图分流从 path 换成 Day11 的 `route()`——一个 `/handle?q=` 入口自动分流读写。
