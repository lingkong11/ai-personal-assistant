# 深度解读 · Agent 状态落盘与断点恢复

> 基于真实源码与 javap 核验，来源：
> - `E:/repo/tools/jackson/core/jackson-databind/3.1.8/jackson-databind-3.1.8.jar`（Jackson 3）
> - `E:/repo/tools/jackson/core/jackson-core/3.1.8/jackson-core-3.1.8.jar`
> 版本：Jackson 3.1.8（Spring Boot 4.2 自带）· 核验日期：2026-12-17
> 配套：[README.md](README.md)（动手主线）

---

## 一、是什么（建立直觉）

Agent 状态落盘 = 把"Agent 跑到哪、做过什么"打包成一个对象，在关键节点写到磁盘；进程崩溃后用这个文件把状态读回来，从断点继续。

人话版：**给 Agent 存游戏存档**。存档里有"当前关卡（步骤）、拿到的道具（中间结果）、打过的怪（已完成调用）"。断电重启后读档，从存档点继续，而不是从第一关重打（重打会把已经扣过的钱再扣一遍）。

先看序列化的入口——Jackson 3 的 `ObjectMapper`：

```java
// javap 实测：tools.jackson.databind.json.JsonMapper
public static JsonMapper$Builder builder();           // 构造入口
// javap 实测：tools.jackson.databind.ObjectMapper
public String writeValueAsString(Object) ;            // 对象 → JSON 字符串
public <T> T readValue(String, Class<T>);             // JSON 字符串 → 对象
public ObjectWriter writerWithDefaultPrettyPrinter(); // 格式化输出
```

**设计要点**：Jackson 3 把 `com.fasterxml.jackson` 换成了 `tools.jackson`，包名全变。但核心 API（builder / writeValueAsString / readValue）还在，`JacksonException` 还变成了**非受检异常**（`extends RuntimeException`，javap 实测）——所以序列化代码不用再写 try-catch，比 Jackson 2 清爽。

---

## 二、构造器/参数拆解

### 2.1 `AgentState` 的字段设计（今天真正的主角）

| 字段 | 类型 | 作用 | 我们存的值 | 缺失后果 |
|---|---|---|---|---|
| `sessionId` | `String` | 会话身份 → 决定文件名 | `"session-resume"` | 多会话文件互相覆盖 |
| `currentStep` | `int` | 断点位置 | 执行到第 N 步 | 无法从断点续，只能重头跑 |
| `completedCalls` | `Map<String,String>` | 幂等键→结果 | `tool#argsHash → result` | 恢复后重复写（重复扣款）|
| `intermediateResults` | `List<String>` | 每步产物 | `"stepN: result"` | 丢失历史计算结果 |
| `conversation` | `List<Turn>` | 对话历史 | record(role,content) | 模型"失忆"，上下文断裂 |
| `status` | `String` | 状态机 | `RUNNING`/`COMPLETED` | 无法判断是否跑完 |

### 2.2 `StateStore` 依赖的方法（javap 核验）

| 方法 | 来源 | 作用 |
|---|---|---|
| `JsonMapper.builder().build()` | `tools.jackson.databind.json.JsonMapper` | 造 ObjectMapper |
| `writerWithDefaultPrettyPrinter().writeValueAsString(obj)` | `ObjectMapper` | 对象→格式化 JSON |
| `readValue(String, Class<T>)` | `ObjectMapper` | JSON→对象 |
| `Files.writeString/readString(Path, Charset)` | `java.nio.file.Files` | 文件读写 |

---

## 三、核心源码链路

### 3.1 链路一：一次 checkpoint 的完整数据流

```
AgentState（内存对象）
  │
  ├─ mapper.writerWithDefaultPrettyPrinter()    ObjectMapper（Jackson 3）
  │     └─ writeValueAsString(state)             : 对象 → JSON 字符串
  │
  ├─ Files.writeString(file, json, UTF_8)        : 写磁盘（按 sessionId 命名）
  │
  ▼  ……进程崩溃……
  │
  ├─ Files.readString(file, UTF_8)               : 读回 JSON 字符串
  │
  └─ mapper.readValue(json, AgentState.class)    : JSON → 对象（恢复）
        └─ 交给 run() 从 state.currentStep 继续
```

### 3.2 链路二：为什么字段必须 public ——源码级依据

这是今天最坑的 bug（实测踩到）。现象：落盘得到 `{ }`，恢复后全 null，写操作重复执行导致余额 15→12→9。

根因在 Jackson 的**属性可见性规则**。Jackson 3 默认的自动检测（auto-detect）只识别：
- **public 字段**，或
- **public getter（getXxx/isXxx）**

包级可见（package-private）字段 `String sessionId;` 既不是 public、又没有 getter，Jackson 视为"不可见属性"，序列化时被跳过 → 所有字段都不输出 → `{ }`。

javap 佐证 `ObjectMapper` 的序列化入口接受任意 `Object`，具体哪些属性被写进 JSON，由 `ObjectMapper` 的可见性配置决定（默认 `_visibility` 只认 public）。我们不看源码实现细节也能从实证得出结论——**把字段改成 public，立刻输出完整 JSON**。这是"用实测反证源码行为"的可靠方法。

```java
// ✗ 错误：包级可见，Jackson 看不见 → 落盘 { }
String sessionId;

// ✓ 正确：public 字段 → Jackson 正常序列化
public String sessionId;

// ✓ 也正确：private 字段 + public getter/setter
private String sessionId;
public String getSessionId() { return sessionId; }
public void setSessionId(String s) { this.sessionId = s; }
```

**设计要点**：状态对象就是数据的容器，用 public 字段最直观（本 demo 采用）；生产若需要封装，用 private + getter/setter。二选一，不能都不给。

### 3.3 链路三：幂等为什么靠 `completedCalls`

恢复的真正难点不是"读回状态"，而是"读回后不重复做事"。看 `completedCalls` 如何工作：

```
执行一步前：
  key = toolName + "#" + argsHash(arguments)
  if (completedCalls.containsKey(key)) → 这步做过 → 跳过，不再执行工具
  else → 执行工具 → completedCalls.put(key, result) → 落盘
```

这里复用了 Day7 的 `argsHash`（去空白 + SHA-256）。它 today 身兼两职：

| 场景 | argsHash 的作用 | 出处 |
|---|---|---|
| Day7 ReAct | **判重**：检测同参数重复调用，防死循环 | 上一天 |
| Day8 恢复 | **幂等键**：标记某调用已完成，恢复后跳过 | 今天 |

**为什么不用简单的 `currentStep` 判断就够了？** 因为真实场景里步骤可能重排、插入、并发：一个稳定的"内容指纹"（tool+argsHash）比"序号"更可靠地回答"这件事做过没有"。序号会因流程微调而错位，内容指纹不会。

---

## 四、参数机理：checkpoint 频率与一致性

### 4.1 作用 What

checkpoint（检查点）= 落盘一次状态的动作。频率决定了"崩溃最多丢多少进度"。

### 4.2 原理 How —— 频率 vs 成本的权衡

```
每步都存：  最多丢 0~1 步进度，但写磁盘 N 次（I/O 成本）
每 3 步存： 最多丢 2 步进度，写磁盘 N/3 次
最后存一次：崩溃=全丢（等于没存）
```

公式化理解：**最坏丢失步数 ≈ checkpoint 间隔**。今天选"每步都存"是因为步骤少、写的是本地小文件，成本可忽略；真实 Agent 一步可能很贵（模型调用），就更倾向每步存。

### 4.3 源码传递证据链（状态写入到恢复）

| 环节 | 代码 | 说明 |
|---|---|---|
| 状态更新 | `state.completedCalls.put(...)` / `state.currentStep++` | 先改内存 |
| 落盘 | `store.save(state)` → `writeValueAsString` → `Files.writeString` | 再写磁盘 |
| 崩溃注入 | `throw new IllegalStateException(...)`（在 save 之后） | 模拟存档刚写完就断电 |
| 恢复 | `store.load(sessionId)` → `Files.readString` → `readValue` | 从磁盘读回 |
| 续跑 | `run(resumed, ...)` 从 `resumed.currentStep` 继续 | 断点续跑 |

**顺序铁律**：先更新状态、再落盘。反过来会存进旧状态——崩溃恢复后 `currentStep` 对不上，可能漏做或重做。

### 4.4 默认值/范围表

| 参数 | 本 demo | 生产建议 | 依据 |
|---|---|---|---|
| checkpoint 频率 | 每步 | 每步或按耗时/成本自适应 | 最坏丢失 ≈ 间隔 |
| 文件命名 | `sessionId.json` | sessionId + 版本号/时间戳 | 便于回滚多版本 |
| 序列化格式 | JSON（Pretty） | JSON / MessagePack / DB | JSON 可读、跨语言 |
| 落盘方式 | `Files.writeString` | 临时文件 + ATOMIC_MOVE | 防写一半损坏 |

### 4.5 使用场景表

| 场景 | checkpoint 频率 | 存储 | 原因 |
|---|---|---|---|
| 短任务（几步） | 每步 | 文件 | 简单、丢得起 I/O 成本 |
| 长任务（几十步，成本高） | 每步或每关键步 | DB + 事务 | 一步很贵，宁可多存 |
| 多实例协作 | 每步 | 共享 DB/Redis | 文件无法跨实例共享 |
| 需审计回放 | 每步 + 版本号 | 追加式事件日志 | 保留每次状态变更历史 |

### 4.6 面试 30 秒话术

> "Agent 状态落盘我用一个 AgentState 对象存 sessionId、当前步骤、已完成调用、中间结果和对话历史，每执行一步就 checkpoint 到 JSON 文件。恢复的关键是幂等：completedCalls 用 tool+argsHash 做键，重启后跳过已完成的调用，尤其避免写操作重复执行——崩溃后余额保持 12 而不是 9 就是正确性硬指标。用 Jackson 3 序列化时踩过一个坑：它默认只序列化 public 字段或 getter，包级字段会落盘成空对象，所以状态字段必须 public。"

---

## 五、对应到工程能力的取值点

1. **状态建模**：能列出"必须存什么"并解释每一项缺失的后果——这是 Agent 工程化的基本功。
2. **幂等设计**：`tool+argsHash` 既是判重键也是幂等键。理解"内容指纹比序号更抗流程变化"。
3. **一致性纪律**：先更新状态再落盘；checkpoint 频率 = 可容忍的丢失窗口。
4. **序列化细节**：Jackson 3 的包名、非受检异常、字段可见性——这些是"能跑通"与"踩坑半天"的分界线。
5. **恢复正确性**：用"写操作是否重复执行"作为验收硬指标，而不是只看"能不能读回文件"。

---

## 六、面试 30 秒完整版

> "Agent 会跑很多步、随时可能崩，所以必须能存档。我把状态抽成 AgentState，存会话 ID、断点步骤、已完成调用、中间结果和对话历史，每步用 Jackson 3 checkpoint 到 JSON。恢复的难点不是读文件，是不重复做事——我用 tool+argsHash 作幂等键，重启后跳过已完成调用，崩溃恢复后余额保持 12 而不是 9，证明写操作没重复。Jackson 3 有个坑：默认只序列化 public 字段或 getter，包级字段会落盘成空对象，这个我实测踩过。生产上还会把写文件换成临时文件加原子移动、把存储换成数据库实现多实例共享。"

---

## 七、证据索引（可复查）

| 结论 | 依据 |
|---|---|
| Jackson 3 groupId `tools.jackson.core`、包 `tools.jackson.databind` | 主工程 classpath + 本地仓库路径 `E:/repo/tools/jackson/core/` |
| `JsonMapper.builder()` 构造入口 | javap `tools.jackson.databind.json.JsonMapper` |
| `writeValueAsString(Object)` / `readValue(String,Class)` 可用 | javap `tools.jackson.databind.ObjectMapper` |
| `writerWithDefaultPrettyPrinter()` 可用 | javap `tools.jackson.databind.ObjectMapper` |
| `JacksonException extends RuntimeException`（非受检） | javap `tools.jackson.core.JacksonException` |
| 字段必须 public 否则落盘 `{ }` | 实测：包级字段→`{}`；改 public→完整 JSON（余额从重复扣到 9 恢复为 12）|
| argsHash 规范化 + SHA-256 | 复用 Day7，实测 `{ "employeeId" : "E1002" }` 与紧凑版 hash 相同 |
| 幂等恢复后余额保持 12 | 实测场景2/3：崩溃时 12 → 恢复续跑后仍 12，完整性校验 ✓ |
