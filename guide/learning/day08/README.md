# Day 8 · Agent 状态落盘：断点恢复演示

> 学习路线：第 2 周 · Agent 最小闭环 + 工程化映射 的第 3 天
> 任务原文：`F:/WorkBuddy/转型-Agent方向/AI 应用开发.md`
> - Day 8：`Agent 状态落盘：存 session_id、当前步骤、已完成调用、中间结果；模拟重启恢复`（产出：**断点恢复演示**）**优先级 [必][不可省]**
> 前置：Day7（受控 ReAct 循环 + 三道护栏）。今天是路线明确标注"一天都不能省"的第二天——把 Agent 的进度存到磁盘，崩了能接着跑。
> 状态：**离线实测编译通过 + 三场景运行验证**（2026-12-17，纯 Java + Jackson 3，不依赖 Key/网络）

## 本日文档（每日标准结构：动手 + 原理 + 源码解读）

| 文档 | 内容 | 类型 |
|---|---|---|
| README.md（本文） | 一步步敲出 AgentState + 落盘仓库 + 带 checkpoint 的循环 + 崩溃恢复 | 动手主线 |
| [深度解读-Agent状态落盘与断点恢复.md](深度解读-Agent状态落盘与断点恢复.md) | 状态该存什么、Jackson 3 序列化机理、幂等设计、断点恢复一致性、面试话术 | 原理深挖 |

> **每日文档规范**：关键点必须包含「设计原理 + 真实源码解读（带 file:line 证据）+ 参数机理 + 使用场景」，源码一律来自本地 `*-sources.jar` 解包 + javap 核验，不凭记忆编造。

> **⚠️ 学习方式说明**：这份文档给你**亲手敲**。请在独立目录敲（建议 `F:/WorkBuddy/day08-practice/`），我**不会**把代码写进主工程。每步先讲原理再给代码，敲完、反馈、验收通过再进入下一步。提交也必须你明确说"提交"我才做。

---

## 今天要拿到什么

1. **一个能落盘的状态对象 `AgentState`**：把"会话身份、执行到哪一步、哪些调用已完成、中间结果、对话历史"打包成一个可序列化的对象。这是 Agent 的"存档"。
2. **一套 checkpoint 机制**：每执行一步就把状态写到磁盘（JSON 文件），进程崩溃后从文件读回来，从断点继续——而不是从头再来。
3. **一个幂等保证**：恢复后**绝不重复执行已完成的调用**，尤其是写操作（扣款、提交申请）。这是今天最值钱的一句话——**崩溃恢复如果重复扣款，比不恢复还糟**。

> 今天不调用真实 LLM：用 Day7 的"脚本计划"驱动每一步工具调用，专注把"存状态→崩→恢复→续跑"的机理看透。接真实模型只是把计划来源换成模型输出，机制完全一样。

---

## 立项认知：为什么必须落盘（先看，再动手）

Agent 和一次性的函数调用最大的区别：**它可能跑很久、跑很多步，中间任何一步都可能崩**（网络抖动、进程重启、超时 kill）。如果没有存档：

```
崩溃前：完成了 step0 的写操作（扣了 3 天假）
崩溃后：进程没了
重启：  从头跑 → 又扣一次 3 天 → 余额从 15 变成 9  ❌ 重复扣款
```

落盘 + 断点恢复要解决的就是这件事：

```
崩溃前：完成 step0，把"step0 已完成 + 结果"写进磁盘
重启：  读磁盘 → 发现 step0 已完成 → 跳过它 → 从 step1 继续 → 余额仍是 12  ✓
```

**路线把它标成 `[不可省]` 的原因就在这**：没有它，Day9 的工程化、Day11 的端到端主链路都不可靠——一个会重复扣款的 Agent 是不敢上线的。

---

## 前置检查 / 目录结构

```bash
java -version        # JDK17
```

Day8 需要 **Jackson 3** 做 JSON 序列化。本项目主工程（Spring Boot 4.2）自带，版本 3.1.8。分两种敲法：

**方式 A（推荐，跟主工程一致）**：直接在独立 Maven 工程里加 Jackson 3 依赖：

```xml
<properties>
  <maven.compiler.source>17</maven.compiler.source>
  <maven.compiler.target>17</maven.compiler.target>
  <project.build.sourceEncoding>UTF-8</project.build.sourceEncoding>
</properties>
<dependencies>
  <!-- Jackson 3：注意 groupId 是 tools.jackson，不是 com.fasterxml.jackson -->
  <dependency>
    <groupId>tools.jackson.core</groupId>
    <artifactId>jackson-databind</artifactId>
    <version>3.1.8</version>
  </dependency>
</dependencies>
```

**方式 B**：复用主工程 classpath（我实测用的方式，免下载）：

```bash
cd E:/workspace/ai-knowledge-base/server
mvn -o -Dmaven.repo.local=E:/repo dependency:build-classpath -Dmdep.outputFile=cp.txt
# 编译：javac -encoding UTF-8 -cp "$(cat cp.txt)" -d out <你的.java>
# 运行：java -Dfile.encoding=UTF-8 -cp "out;$(cat cp.txt)" demo.StatePersistenceDemo
```

> **Jackson 3 的两个坑（实测踩过，务必记住）**：
> ① `groupId` 是 `tools.jackson.core`，包是 `tools.jackson.databind`——网上搜到的 `com.fasterxml.jackson` 是 Jackson 2，别混用。
> ② `JacksonException extends RuntimeException`（**非受检**），序列化不用 try-catch 受检异常；而 Jackson 2 的 `JsonProcessingException` 是受检的。

要敲出的文件树：

```
day08-practice/
└── src/main/java/demo/
    └── StatePersistenceDemo.java   # 状态对象 + 仓库 + 循环 + 恢复 + 三场景
```

---

## Step 1 · 定义 `AgentState`：把"要存档的东西"列清楚

**原理**：落盘的第一步是想清楚"哪些状态必须存"。路线点名了四样——session_id、当前步骤、已完成调用、中间结果；再加对话历史（恢复后模型得知道之前发生过什么）和 status（标记是否跑完）。

```java
// 对话里的一条：用 record，简单不可变
record Turn(String role, String content) {}

static class AgentState {
    // ★ 这 6 个字段都必须 public —— 原因见文末排错复盘（Jackson 可见性坑）
    public String sessionId;                                   // ① 会话身份→决定存哪个文件
    public int currentStep;                                    // ② 断点：执行到第几步
    public Map<String, String> completedCalls = new LinkedHashMap<>(); // ③ 已完成调用：tool#argsHash → 结果
    public List<String> intermediateResults = new ArrayList<>();       // ④ 中间结果
    public List<Turn> conversation = new ArrayList<>();                // ⑤ 对话历史
    public String status = "RUNNING";                          // 状态机：RUNNING / COMPLETED

    public AgentState() {}   // Jackson 反序列化需要无参构造器

    void snapshot(String label) {
        System.out.println("    [" + label + "] session=" + sessionId
                + " step=" + currentStep
                + " 已完成调用=" + completedCalls.size()
                + " 中间结果=" + intermediateResults.size()
                + " 对话=" + conversation.size()
                + " status=" + status);
    }
}
```

**五个字段的用途对照**（面试会问"为什么存这些"）：

| 字段 | 存它干嘛 | 不存的后果 |
|---|---|---|
| `sessionId` | 区分会话，一个会话一个文件 | 多个会话的文件互相覆盖 |
| `currentStep` | 断点位置，恢复后从这里续 | 只能从头跑 |
| `completedCalls` | 幂等键：哪些调用已完成+结果 | 恢复后重复执行写操作（重复扣款）|
| `intermediateResults` | 每步产物，供最终汇总/审查 | 恢复后丢失之前的计算结果 |
| `conversation` | 对话历史，恢复后模型能接着想 | 模型"失忆"，上下文断裂 |

> **关键点**：`completedCalls` 的 key 是 `工具名#argsHash`——复用 Day7 的 argsHash。它既是"判重"也是"幂等键"：同一个 key 出现过，就说明这步已经做过，恢复时跳过。

---

## Step 2 · 写 `StateStore`：落盘与加载

**原理**：把"存文件 / 读文件"收敛到一个类。核心就两个方法——`save()` 写 JSON、`load()` 读回来。`JsonMapper.builder().build()` 是 Jackson 3 的标准入口。

```java
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;
import java.nio.file.*;

static class StateStore {
    private final Path dir;
    private final ObjectMapper mapper = JsonMapper.builder().build();

    StateStore(Path dir) throws Exception {
        this.dir = dir;
        Files.createDirectories(dir);
    }

    Path file(String sessionId) { return dir.resolve(sessionId + ".json"); }

    // 落盘：每一步后调用，形成 checkpoint
    void save(AgentState state) {
        String json = mapper.writerWithDefaultPrettyPrinter().writeValueAsString(state);
        Files.writeString(file(state.sessionId), json, StandardCharsets.UTF_8);
    }

    // 加载：重启后从文件恢复；文件不存在返回 null
    AgentState load(String sessionId) {
        Path f = file(sessionId);
        if (!Files.exists(f)) return null;
        return mapper.readValue(Files.readString(f, StandardCharsets.UTF_8), AgentState.class);
    }

    void clear(String sessionId) throws Exception { Files.deleteIfExists(file(sessionId)); }
}
```

**Jackson 3 API 三件套**（javap 核验过）：
- `JsonMapper.builder().build()` → `ObjectMapper`
- `mapper.writerWithDefaultPrettyPrinter().writeValueAsString(obj)` → 格式化 JSON 字符串
- `mapper.readValue(jsonString, AgentState.class)` → 反序列化回对象
- 异常 `JacksonException` 是非受检的，**不用 try-catch**。

> **为什么每步都存而不是最后存一次？** 因为崩溃随时可能发生。只有"每步 checkpoint"才能保证最多丢一步的进度。最后一次性落盘，中途崩了就全丢——等于没存。

---

## Step 3 · 定义工具与计划：为演示幂等准备一个写操作

**原理**：要证明"恢复后不重复扣款"，就得有一个真实的写操作。用一个内存余额表模拟，step0 是写（请假扣 3 天），后面三步是读。

```java
static String argsHash(String argsJson) {   // 与 Day7 同款
    String canonical = argsJson.replaceAll("\\s+", "");
    var md = java.security.MessageDigest.getInstance("SHA-256"); // 简化：略去 try-catch
    byte[] d = md.digest(canonical.getBytes(StandardCharsets.UTF_8));
    StringBuilder sb = new StringBuilder();
    for (byte b : d) sb.append(String.format("%02x", b));
    return sb.toString().substring(0, 16);
}

static final Map<String, Integer> BALANCE = new HashMap<>(Map.of("E1001", 15));

static String executeTool(String toolName, String args) {
    if ("submitLeaveRequest".equals(toolName)) {          // 写操作：扣余额
        int days = extractDays(args);
        int left = BALANCE.get("E1001") - days;
        BALANCE.put("E1001", left);
        return "写操作执行：E1001 请假 " + days + " 天，余额 " + left;
    }
    return "读操作执行：" + toolName + "(" + args + ") → 余额 " + BALANCE.get("E1001");
}

// 从 {"employeeId":"E1001","days":3} 里把 days 数字抠出来
static int extractDays(String args) {
    // 正则：找到 "days" 键，跳过冒号和空白，捕获后面的数字（第 1 组）
    var m = java.util.regex.Pattern.compile("\"days\"\\s*:\\s*(\\d+)").matcher(args);
    return m.find() ? Integer.parseInt(m.group(1)) : 0;   // 找不到兜底 0
}

// 固定的 4 步计划（真实场景由模型一步步产出，这里脚本化）
record PlanStep(String tool, String args) {}
static final List<PlanStep> PLAN = List.of(
    new PlanStep("submitLeaveRequest", "{\"employeeId\":\"E1001\",\"days\":3}"),  // 写
    new PlanStep("queryLeaveBalance",   "{\"employeeId\":\"E1001\"}"),
    new PlanStep("queryLeaveBalance",   "{\"employeeId\":\"E1002\"}"),
    new PlanStep("queryLeaveBalance",   "{\"employeeId\":\"E1003\"}")
);
```

> `extractDays` 是个极简正则解析（从 JSON 里抠 `days` 数字），只为演示；真实项目用 Jackson 反序列化成 DTO 更稳。
>
> **⚠️ 别偷懒写死成 `return 15`**：天数必须从入参 `args` 里解析。写死会让写操作永远扣 15 天，余额从 15 直接变 0——场景2 会打印"最终余额 0（应为 12）"、场景3 幂等校验变成 ✗，看起来像幂等失败，其实是天数解析错了。这是本轮真实踩到的坑（见文末排错复盘）。

---

## Step 4 · 核心：带 checkpoint 的执行循环（含崩溃注入）

**原理**：循环每步做四件事——① 检查是否崩溃点 ② 检查幂等（已完成就跳过）③ 执行工具 ④ 更新状态并落盘。`crashAtStep` 参数用来在第 N 步前"模拟进程被杀"，这是今天能演示断点恢复的关键机关。

```java
static void run(AgentState state, StateStore store, int crashAtStep) {
    System.out.println("\n  ===== 开始执行，当前 step=" + state.currentStep + " =====");
    while (state.currentStep < PLAN.size()) {
        int step = state.currentStep;

        // ★ 崩溃注入：执行前模拟进程被杀（把当前进度先落盘，再抛异常）
        if (step == crashAtStep) {
            store.save(state);
            System.out.println("  ⚠ 模拟进程崩溃！在 step=" + step + " 前中断，状态已落盘。");
            throw new IllegalStateException("SIMULATED_CRASH_AT_STEP_" + step);
        }

        PlanStep ps = PLAN.get(step);
        String key = ps.tool() + "#" + argsHash(ps.args());

        // ★ 幂等核心：已完成调用直接跳过，绝不重复执行（尤其写操作）
        if (state.completedCalls.containsKey(key)) {
            System.out.println("  step " + step + "：已完成调用，跳过（幂等）→ " + key);
            state.currentStep++;
            store.save(state);
            continue;
        }

        System.out.println("  step " + step + "：执行 " + ps.tool() + "(" + ps.args() + ")");
        state.conversation.add(new Turn("assistant", "决定调用 " + ps.tool()));

        String result = executeTool(ps.tool(), ps.args());
        System.out.println("        → " + result);

        // ★ 每完成一步：更新状态四件套 + checkpoint 落盘
        state.completedCalls.put(key, result);                          // 已完成调用
        state.intermediateResults.add("step" + step + ": " + result);  // 中间结果
        state.conversation.add(new Turn("tool", result));               // 对话历史
        state.currentStep++;                                            // 推进断点
        store.save(state);                                              // 落盘
        state.snapshot("checkpoint after step " + step);
    }
    state.status = "COMPLETED";
    store.save(state);
    System.out.println("  ===== 任务完成，状态=COMPLETED，已落盘 =====");
}
```

**三个设计要点**：

| 要点 | 代码位置 | 为什么 |
|---|---|---|
| 崩溃前也落盘 | `if (step==crashAtStep)` 分支 | 模拟"进度刚存完就断电"，最真实的断点 |
| 幂等检查在执行前 | `containsKey(key)` 分支 | 保证写操作绝不因恢复而重复 |
| 落盘在状态更新后 | 循环末尾 `save()` | 存的是"已完成"的最新状态，恢复才准确 |

> **顺序铁律**：先更新状态 → 再落盘。反过来（先落盘再更新）会存进旧状态，恢复时对不上。

---

## Step 5 · 三场景 main：正常 / 崩溃恢复 / 完整性校验

**原理**：把 `run()` 用三组驱动验证。场景2 是核心——先崩一次，再从文件恢复续跑，看余额是否保持 12。

```java
public static void main(String[] args) throws Exception {
    System.out.println("================ Day8 Agent 状态落盘与断点恢复 实测 ================");
    StateStore store = new StateStore(Path.of("F:/WorkBuddy/day08-practice/states"));

    // 场景1：正常跑完，全程 checkpoint
    System.out.println("\n========== 场景1 正常执行 + 全程落盘 ==========");
    store.clear("session-normal");
    AgentState a1 = new AgentState();
    a1.sessionId = "session-normal";
    run(a1, store, -1);
    System.out.println(Files.readString(store.file("session-normal"), StandardCharsets.UTF_8));

    // 场景2：崩溃 → 重启恢复 → 跳过已完成步骤（核心）
    System.out.println("\n========== 场景2 崩溃后重启恢复 ==========");
    store.clear("session-resume");
    BALANCE.put("E1001", 15);
    AgentState before = new AgentState();
    before.sessionId = "session-resume";
    try {
        run(before, store, 1); // 完成 step0 写操作后，step1 前崩溃
    } catch (IllegalStateException e) {
        System.out.println("  捕获崩溃: " + e.getMessage());
    }
    System.out.println("  崩溃时余额: " + BALANCE.get("E1001"));

    AgentState resumed = store.load("session-resume");   // ★ 从磁盘恢复
    resumed.snapshot("RESTORED");
    run(resumed, store, -1);                              // ★ 续跑
    System.out.println("  恢复后最终余额: " + BALANCE.get("E1001")
            + "（应为 12；若为 9 说明写操作被重复执行了！）");

    // 场景3：完整性校验
    System.out.println("\n========== 场景3 状态完整性校验 ==========");
    AgentState check = store.load("session-resume");
    boolean ok = check.status.equals("COMPLETED")
            && check.currentStep == PLAN.size()
            && check.completedCalls.size() == PLAN.size()
            && check.intermediateResults.size() == PLAN.size()
            && check.conversation.size() == PLAN.size() * 2;
    System.out.println("  完整性: " + (ok ? "✓" : "✗")
            + " | 写操作幂等: " + (BALANCE.get("E1001") == 12 ? "✓ 只扣一次" : "✗ 重复扣款"));
}
```

---

## 我的实测输出（你敲完应对得上，关键片段）

```
========== 场景2 崩溃后重启恢复（核心演示） ==========
  step 0：执行 submitLeaveRequest({"employeeId":"E1001","days":3})
        → 写操作执行：E1001 请假 3 天，余额 12
    [checkpoint after step 0] session=session-resume step=1 已完成调用=1 ... status=RUNNING
  ⚠ 模拟进程崩溃！在 step=1 之前中断，状态已落盘。
  崩溃时余额: 12（step0 写操作已扣 3 天）

  --- 恢复出的状态 ---
    [RESTORED] session=session-resume step=1 已完成调用=1 中间结果=1 对话=2 status=RUNNING

  ===== 用恢复状态续跑，当前 step=1 =====
  step 1：执行 queryLeaveBalance(...) → ...
  ...
  恢复后最终余额: 12（应为 12；若为 9 说明写操作被重复执行了！）

========== 场景3 ==========
  完整性: ✓ | 写操作幂等: ✓ 只扣一次
```

**验收关键点（亲眼确认这两件事）**：
1. **恢复出的状态 `step=1 / 已完成调用=1`**——不是从 0 开始。证明断点位置被正确保存和恢复。
2. **恢复后最终余额是 12 而不是 9**——这是今天最值得盯的数字。它证明：崩溃后重启，已完成的写操作（扣 3 天）**没有被执行第二次**。如果这里是 9，说明幂等设计失败——那才是真事故。

---

## 进阶任务（有余力再做）

### A. 每步落盘的原子性

真实项目里 `Files.writeString` 可能因进程崩溃写到一半，留下损坏 JSON。生产做法是**临时文件 + 原子移动**：写到 `session.json.tmp` → `Files.move(tmp, target, ATOMIC_MOVE, REPLACE_EXISTING)`。`load()` 时若发现主文件损坏，回退读 tmp 或上一个版本。

### B. 从"内存计划"换成真实模型

把 `PLAN` 换成 Day7 的脚本化 `ScriptedChatModel` 或真实 `DashScopeChatModel`：`currentStep` 对应"第几轮 ReAct"，`conversation` 恢复后整段喂回模型。落盘机制完全不变。

### C. 状态版本与兼容

给 `AgentState` 加 `version` 字段。模型/流程升级后，旧 checkpoint 可能字段缺失——`load()` 时按 version 做迁移，避免反序列化出的对象缺字段导致 NPE。

### D. 存数据库而不是文件

把 `StateStore` 换成 JDBC：一张 `agent_session(id, state_json, updated_at)` 表。好处是可查询、多实例共享、带事务。接口不变，只换实现。

---

## 核心结论（面试能讲的）

1. **Agent 必须能存档**：长时间、多步骤、可能崩溃的执行，必须把状态落盘，否则崩溃后从头跑会重复副作用。路线把它列为不可省。
2. **状态存五类**：session_id / 当前步骤 / 已完成调用 / 中间结果 / 对话历史。`completedCalls` 用 `tool#argsHash` 作幂等键（复用 Day7）。
3. **每步 checkpoint**：落盘频率决定最多丢多少进度；先更新状态再落盘，顺序不能反。
4. **恢复的试金石是幂等**：崩溃恢复后余额保持 12 而非 9，证明写操作没被重复执行——这是断点恢复正确性的硬指标。
5. **Jackson 3 两处不同**：包是 `tools.jackson.databind`、`JacksonException` 非受检；且默认只序列化 public 字段/getter（坑见排错）。

---

## 验收清单

- [ ] Jackson 3 依赖 groupId 是 `tools.jackson.core`，包 `tools.jackson.databind`（不是 Jackson 2）
- [ ] `AgentState` 六个字段全 `public`（或提供 getter/setter），能说出为什么
- [ ] `completedCalls` 的 key 用 `tool#argsHash`，恢复后能据此跳过已完成调用
- [ ] `run()` 里幂等检查在工具执行**之前**，崩溃前先 `save()`
- [ ] 每步"更新状态 → 落盘"顺序正确
- [ ] 场景1 落盘 JSON 完整（能看到 completedCalls / conversation 等字段，不是 `{ }`）
- [ ] 场景2 恢复出 `step=1 / 已完成=1`，**最终余额 12 不是 9**
- [ ] 场景3 完整性校验全对、写幂等 ✓
- [ ] 能说清"为什么 completedCalls 既判重又做幂等键"

---

## 排错复盘（我实测踩过的坑，写给你参考）

| 现象 | 根因 | 修复 |
|---|---|---|
| **落盘文件是 `{ }`，恢复后全 null、余额被重复扣到 9** | Jackson 3 默认只序列化 **public 字段或 public getter**，我用包级可见字段（`String sessionId;`）→ 序列化成空对象 | 状态字段改 `public`（或加 getter/setter）。这是今天最坑的 bug，直接导致幂等失效 |
| **写操作扣 15 天、余额变 0，场景2 打印"最终余额 0（应为 12）"、场景3 幂等 ✗** | `extractDays()` 被写死成 `return 15`，与入参脱钩——伪装成"幂等失败"，实则是天数解析错误 | 用正则 `"days"\s*:\s*(\d+)` 从 `args` 里抠出真实天数（见 Step 3 完整代码）。教训：**断言失败先看清是哪个数字错，别急着怀疑核心逻辑** |
| 找不到 `ObjectMapper` / `JsonMapper` 包 | 用了 Jackson 2 的 `com.fasterxml.jackson.databind` | Jackson 3 正确包是 `tools.jackson.databind`，groupId `tools.jackson.core` |
| 以为序列化要 try-catch 受检异常 | 套用 Jackson 2 经验 | Jackson 3 的 `JacksonException extends RuntimeException`，非受检，无需 catch |
| `exec:java` 插件找不到 | 本地仓库无该插件且离线 | 用 `dependency:build-classpath` 生成 cp + `javac`/`java` 手动跑 |
| 中文乱码 | 终端 GBK 解码 | `-Dfile.encoding=UTF-8`，或重定向到文件用 UTF-8 看，不影响逻辑 |

---

## 代码落点与验收复盘（本轮亲手敲后补记）

### 代码落点对照

| 你的文件 | 对应 Step | 说明 |
|---|---|---|
| `server/src/main/java/com/ai/kb/agent/loopself/StatePersistenceDemo.java`（186 行） | Step 1~5 全部 | 一个文件装下 `AgentState` / `StateStore` / `run()` / 三场景 main |
| `server/pom.xml`（+6 行） | 前置依赖 | 显式加了 Jackson 3 `tools.jackson.core:jackson-databind:3.1.8` 依赖 |
| `guide/learning/day08/README.md` + 深度解读 | 全程 | 动手主线 + 四件套原理 |

> 注：Day8 代码落在 `com.ai.kb.agent.loopself` 包（Day7 在 `com.ai.kb.agent.react`），符合"每 Demo 独立包"的约定。

### 实测验收结论（主工程环境，`mvn compile` + 直接 java 运行）

| 场景 | 关键输出 | 结论 |
|---|---|---|
| 1 正常执行 | `写操作执行：E1001 请假 3 天，余额 12`、JSON 完整、`status=COMPLETED` | ✓ |
| 2 崩溃恢复 | 崩溃时余额 12 → 恢复出 `step=1 / 已完成=1` → 最终余额 **12 不是 9** | ✓ 幂等 |
| 3 完整性校验 | `完整性: ✓ | 写操作幂等: ✓ 只扣一次` | ✓ |

**bug 复盘**：首轮实测 `extractDays()` 被写成 `return 15`，写操作扣 15 天导致余额变 0，场景2/3 断言失败。按正则从 JSON 抠 `days`（=3）修正后三场景全过。已把完整实现补进 Step 3。**关键教训：断言失败时先定位是哪个变量错了，别急着怀疑幂等/落盘逻辑本身**——这次落盘和恢复其实一直是对的，错的只是入参解析。
