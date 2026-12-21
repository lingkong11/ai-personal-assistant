# Day12 深度解读 · HITL 暂停与恢复

> 配套 `README.md`。本篇按四件套给每个关键点：「设计原理 + 真实源码 file:line + 参数机理 + 使用场景」。
> **源码来源声明**：全部来自 `spring-ai-model-2.1.0-sources.jar` 解包，已用 javap 核验签名，带 file:line 证据，禁止凭记忆编造。

---

## 目录

1. [HITL 的本质：为什么写操作必须暂停](#1)
2. [四种核心 API 与它们的分工](#2)
3. [暂停机理：整批阻断的源码铁证](#3)
4. [决策机理：allow / deny 的天壤之别](#4)
5. [策略可插拔：fromToolMetadata / forTools / or](#5)
6. [调用 key 的坑：id 与位置键](#6)
7. [场景对照表](#7)
8. [面试话术](#8)
9. [源码证据索引表](#9)

---

<a name="1"></a>
## 1. HITL 的本质：为什么写操作必须暂停

### 设计原理

Agent 的写操作（提交申请、转账、下单）有副作用且**不可逆**。模型输出 ToolCall 只是"意图"，不等于"授权"。三者都可能出错：

- 意图路由误判（Day11 已知坑："帮我查住宿费"含"帮我"）；
- 提示注入诱导模型调用写工具；
- 参数抽取错误（抽错 days）。

对读操作，这些错误顶多答错；对写操作，错误会**真的落库**。HITL（Human-in-the-Loop）在设计上插入一个人为决策点：**执行前暂停 → 人确认 → 才执行**。

### 源码佐证：框架原生支持

Spring AI 2.1 专门引入了 HITL 四件套（都是 `@since 2.1.0`）：

- `ToolCallConfirmationPolicy` — 决定哪些调用需确认
- `ToolCallConfirmationRequiredException` — 无决策时暂停信号
- `ToolCallDecision` / `ToolCallDecisions` — 人工决策
- `ToolMetadata.requiresConfirmation()` / `@Tool(requiresConfirmation=true)` — 声明点

`Tool.java:75`：`boolean requiresConfirmation() default false;`——2.1 新增的注解属性。

**结论**：不用自己造轮子，框架把"暂停-决策-恢复"做成了标准流程。

### 使用场景

- 任何不可逆写操作：提交申请、转账、下单、删除、发消息。
- 合规要求"关键操作人工复核"的企业系统。
- 演示里体现"工程能力"——面试官很吃这套。

---

<a name="2"></a>
## 2. 四种核心 API 与它们的分工

### 设计原理

HITL 流程分四步，每步一个 API，职责清晰：

| 阶段 | API | 职责 |
|---|---|---|
| 声明 | `ToolMetadata.requiresConfirmation(true)` / `@Tool(requiresConfirmation=true)` | 标记"这个工具要审批" |
| 判定 | `ToolCallConfirmationPolicy` | 决定某次调用是否需审批 |
| 暂停 | `ToolCallConfirmationRequiredException` | 无决策时抛出的暂停信号 |
| 决策 | `ToolCallDecision.allow/deny` + `ToolCallDecisions` | 人给出决策，带决策恢复执行 |

### 参数机理

**`ToolCallConfirmationPolicy`（函数式接口）**，`ToolCallConfirmationPolicy.java:45`：
```java
boolean requiresConfirmation(AssistantMessage.ToolCall toolCall, @Nullable ToolMetadata toolMetadata);
```
两个入参：工具调用本身 + 工具元数据（找不到工具时为 null）。四个静态/默认方法：
- `none()`（`:55`）— 都不需要确认
- `fromToolMetadata()`（`:65`）— 读元数据 `requiresConfirmation()`（**默认策略**）
- `forTools(String...)`（`:70`）— 按工具名清单判定
- `or(other)`（`:48`）— 两个策略取并集

**`ToolCallConfirmationRequiredException`**，构造器 `ToolCallConfirmationRequiredException.java:54`：
```java
public ToolCallConfirmationRequiredException(List<String> toolCallIds)
```
携带 `toolCallIds`（待决策调用的 key），`getToolCallIds()` 取出。断言：非空、无 null。

**`ToolCallDecision`（record）**，`ToolCallDecision.java:25`：
```java
record ToolCallDecision(String toolCallId, boolean allowed, @Nullable String message)
```
- `allow(id)`（`:48`）— allowed=true
- `deny(id)`（`:56`）— allowed=false，用默认拒绝消息
- `deny(id, message)`（`:61`）— allowed=false，自定义拒绝理由
- `DEFAULT_DENY_MESSAGE`（`:39`）— `"The user did not allow this tool call."`

**`ToolCallDecisions`（record）**，`ToolCallDecisions.java:53`：`record ToolCallDecisions(List<ToolCallDecision> decisions)`，要求每个决策 key 唯一（构造器 Assert）。

### 使用场景

- 声明用元数据（注解式工具最自然），判定用默认策略即可。
- 需要集中管控（如"所有写工具都要审批"不管注解）→ `forTools()` 或自定义策略。

---

<a name="3"></a>
## 3. 暂停机理：整批阻断的源码铁证

### 设计原理

HITL 最关键的安全保证：**一个调用需要审批，整批都不执行**——而不是"执行不需要审批的，暂停需要审批的"。为什么？因为批次里的调用可能有依赖（先查余额再提交），部分执行会留下不一致状态。

### 真实源码解读（file:line）

`DefaultToolCallingManager.java:285-293`（批次执行前）：
```java
List<String> toolCallKeys = ToolCallDecisions.toolCallKeys(assistantMessage);  // :285
if (decisions == null) {                                                       // :286
    List<String> awaiting = this.getAwaitingConfirmationIds(assistantMessage, toolCallKeys, toolCallbacks); // :287
    if (!awaiting.isEmpty()) {
        throw new ToolCallConfirmationRequiredException(awaiting);              // :289 整批暂停
    }
    checkDecisions(decisions, assistantMessage, toolCallKeys, toolCallbacks);   // :293
}
```

`getAwaitingConfirmationIds():426-438`：逐个调用检查 `toolCallConfirmationPolicy.requiresConfirmation(toolCall, toolMetadata)`（`:434`），命中就加进 awaiting。

**关键证据链**：
- `:286` 只有 `decisions == null`（即调用方没给决策）才检查策略 → 带决策执行时策略不再判定。
- `:287-289` awaiting 非空 → 抛异常 → **此时还没有任何工具执行**（执行循环在 :310 之后）。
- 异常类注释（`ToolCallConfirmationRequiredException.java:31-33`）："None of the batch's tool calls ran."

### 参数机理

- 默认策略在 `DefaultToolCallingManager.java:162` 和 `:526` 都是 `ToolCallConfirmationPolicy.fromToolMetadata()`——即不显式设置时，读 `@Tool(requiresConfirmation=true)`。
- 暂停是**抛异常**而非返回特殊结果——调用方必须 try-catch `ToolCallConfirmationRequiredException`。

### 使用场景

- 批处理工具调用（模型一次返回多个 ToolCall）——整批阻断保证原子性。
- 暂停后把 `getToolCallIds()` 展示给用户，收集决策后恢复。

---

<a name="4"></a>
## 4. 决策机理：allow / deny 的天壤之别

### 设计原理

人工决策有两条路，行为完全不同：

- **allow**：工具真正执行，结果回填给模型。
- **deny**：工具**不执行**，把拒绝消息作为工具结果回填给模型。

deny 的设计极精妙——它不是"报错中断"，而是"告诉模型用户拒绝了"，让模型能生成得体的解释，而不是留下一个悬空的失败。

### 真实源码解读（file:line）

`DefaultToolCallingManager.java:310-314`：
```java
ToolCallDecision decision = (decisions != null) ? decisions.decisionOn(toolCallKeys.get(i)) : null;  // :310
if (decision != null && !decision.allowed()) {                                                        // :311
    // A denied call does not run; the model receives the decision's message
    ... .add(new ToolResponseMessage.ToolResponse(toolCall.id(), toolName, decision.denyMessage()));  // :314
}
```

`ToolCallDecision.java:66-68`：
```java
public String denyMessage() {
    return (this.message != null) ? this.message : DEFAULT_DENY_MESSAGE;
}
```

### 参数机理

- `deny(id)` 用默认消息 `"The user did not allow this tool call."`（`:39`）；`deny(id, message)` 用自定义理由——生产环境建议自定义，告诉用户"为什么"（如"需主管审批"）。
- `message` 不能为 blank（构造器 Assert，`ToolCallDecision.java:41-43`）——空消息要传 null 走默认。
- 带 decisions 执行时，`checkDecisions()`（`:446-455`）要求**每条调用都有决策**，漏一条断言失败——防止"假装给了决策但实际漏判"。

### 使用场景

- allow：审批通过 → 执行写操作。
- deny：审批拒绝 → 不执行 + 回填理由，模型向用户解释。
- 面试重点：deny 不抛异常、不静默，而是**回填拒绝理由**——这是"优雅降级"在 HITL 的体现。

---

<a name="5"></a>
## 5. 策略可插拔：fromToolMetadata / forTools / or

### 设计原理

"哪些调用需要审批"是策略问题，框架做成可插拔接口，三种内置 + 可自定义：

| 策略 | 源码 | 判定依据 | 适用 |
|---|---|---|---|
| `fromToolMetadata()` | `:65` | 工具元数据 `requiresConfirmation()` | 注解式声明，逐工具控制 |
| `forTools(names...)` | `:70` | 工具名在清单里 | 集中管控，不管注解 |
| `none()` | `:55` | 恒 false | 测试/关闭 HITL |
| `a.or(b)` | `:48` | 两者任一为 true | 组合策略 |

### 参数机理

- `fromToolMetadata()`：`toolMetadata != null && toolMetadata.requiresConfirmation()`——工具找不到（metadata=null）时不要求确认（`:66`）。
- `forTools()` 用 `Set.of(toolNames)` 做 O(1) 判定（`:71`）。
- `or()` 返回 lambda 组合两个策略（`:50-51`）——函数式接口的典型用法。

### 使用场景

- 注解式工具 `@Tool(requiresConfirmation=true)` → 默认策略自动识别。
- 安全规范"所有名字含 delete/submit 的工具都要审批" → 自定义策略或 `forTools`。

---

<a name="6"></a>
## 6. 调用 key 的坑：id 与位置键

### 设计原理

决策要精确指向"哪一条调用"——用 key 标识。但模型给的 ToolCall 可能没有 id（有些模型不返回），或多个调用 id 重复。框架用**位置键**兜底。

### 真实源码解读（file:line）

`ToolCallDecisions.java:105-122` `toolCallKeys()`：
```java
for (int i = 0; i < toolCalls.size(); i++) {
    String id = toolCalls.get(i).id();
    keys.add(isOwnId(id, toolCalls) ? id : POSITION_KEY_PREFIX + i);   // :111
}
```
`isOwnId():121-122`：id 非空、不以 `#` 开头、且不与其他调用重复，才算"自己的 id"；否则用 `#位置`（`POSITION_KEY_PREFIX = "#"`，`:63`）。

**关键概念**：
- `AWAITING_DECISION_METADATA_KEY = "spring.ai.tool-calls-awaiting-decision"`（`:70`）——暂停的循环把待决策 key 放在这个响应元数据里。
- `awaitingDecision(chatResponse)`（`:136`）/ `isAwaitingDecision()`（`:145`）——从响应读待决策 key。流式时只最后一个 chunk 有（`:36-38` 注释）。

### 参数机理

- 为什么 `#` 开头的 id 不算自己的？防止模型返回的 id 恰好是 `#0` 时被误当成位置键（`:119-121` 注释）。
- 决策按 key 而非按对象——因为响应消息要原样保存、不可被终端用户篡改（`:49-51` 注释：能改响应的人就能用任意参数跑任意工具）。

### 使用场景

- 收集决策时用 `toolCallKeys(assistantMessage)` 拿 key 展示给用户。
- 流式场景要读最后一个 chunk 的元数据拿待决策 key。

---

<a name="7"></a>
## 7. 场景对照表

| 场景 | 策略 | 决策 | 工具执行 | 回填 | 余额 |
|---|---|---|---|---|---|
| 1 无决策 | fromToolMetadata | 无 | 否（整批暂停） | 抛异常 | 15 |
| 2 allow | fromToolMetadata | allow(c1) | 是 | 执行结果 | 12 |
| 3 deny | fromToolMetadata | deny(c1, 自定义) | 否 | 拒绝理由 | 15 |
| 4 读工具 | fromToolMetadata | 无 | 是（无需审批） | 余额 | 15 |
| 5 forTools | forTools | 无 | 否（按名拦截） | 抛异常 | 15 |

**读免审批、写要审批**——这是 HITL 的边界划分原则。

---

<a name="8"></a>
## 8. 面试话术

**问：高风险写操作你怎么防止 Agent 乱来？**

> "用 Human-in-the-Loop。Spring AI 2.1 原生支持：在工具元数据上声明 `requiresConfirmation=true`，`DefaultToolCallingManager` 默认策略 `fromToolMetadata()` 检测到这种调用，在工具执行前先算待审批调用，非空就抛 `ToolCallConfirmationRequiredException`——注意是整批暂停，一个都不执行，保证原子性。调用方捕获异常，把待决策 key 展示给用户，收集决策后用 `ToolCallDecisions` 带决策调 `executeToolCalls(prompt, response, decisions)` 恢复。allow 的执行，deny 的不执行但把拒绝理由作为工具结果回填给模型，让它能向用户解释。"

**追问：deny 和抛异常有什么区别？**

> "deny 是正常决策，不是异常。工具不执行，但拒绝消息作为 ToolResponse 回填给模型——模型能生成得体的解释，而不是留下悬空失败。这比直接抛异常优雅。而且框架要求每条调用都必须给决策，防止漏判。"

**追问：为什么不执行需要审批的那条，只暂停它？**

> "因为批次里的调用可能有依赖，部分执行会留下不一致状态。框架选择整批阻断——源码注释明确写了 'None of the batch's tool calls ran'。这是原子性保证。"

---

<a name="9"></a>
## 9. 源码证据索引表

| 结论 | 文件:行号 | 说明 |
|---|---|---|
| @Tool 2.1 新增审批属性 | `Tool.java:75` | `requiresConfirmation() default false` |
| 策略函数式接口 | `ToolCallConfirmationPolicy.java:45` | requiresConfirmation(toolCall, metadata) |
| 默认策略读元数据 | `ToolCallConfirmationPolicy.java:65-66` | fromToolMetadata() |
| forTools 按名判定 | `ToolCallConfirmationPolicy.java:70-71` | Set.of(toolNames) |
| or 组合策略 | `ToolCallConfirmationPolicy.java:48-51` | 两个策略取并集 |
| 暂停异常携带待决策 key | `ToolCallConfirmationRequiredException.java:54,66` | getToolCallIds() |
| 整批未执行 | `ToolCallConfirmationRequiredException.java:31-33` | 类注释铁证 |
| 默认策略配置点 | `DefaultToolCallingManager.java:162,526` | fromToolMetadata() |
| 整批暂停判定 | `DefaultToolCallingManager.java:285-289` | decisions==null 时检查 |
| 逐个调用检查策略 | `DefaultToolCallingManager.java:426-438` | :434 requiresConfirmation |
| deny 不执行+回填 | `DefaultToolCallingManager.java:311-314` | denyMessage() 回填 |
| 决策完整性断言 | `DefaultToolCallingManager.java:446-455` | 每条调用都要决策 |
| 决策 record | `ToolCallDecision.java:25` | (id, allowed, message) |
| 默认拒绝消息 | `ToolCallDecision.java:39` | "The user did not allow this tool call." |
| deny 消息选择 | `ToolCallDecision.java:66-68` | 有自定义用自定义 |
| 决策集合 | `ToolCallDecisions.java:53` | 每条 key 唯一 |
| 位置键前缀 | `ToolCallDecisions.java:63` | `#` |
| 待决策元数据 key | `ToolCallDecisions.java:70` | spring.ai.tool-calls-awaiting-decision |
| 调用 key 生成 | `ToolCallDecisions.java:105-122` | id 或 #position |
| 流式只末 chunk 有 key | `ToolCallDecisions.java:36-38` | 注释说明 |
