# Day 12 · Human-in-the-Loop 审批边界（高风险写操作暂停点）

> 学习路线：第 3 周 · 项目串通 + 演示准备 的第 12 天
> 路线原文：「高风险写操作加 Human-in-the-Loop 暂停点」→ 产出「审批边界」
> 状态：2026-12-21 实测编译通过 + 运行成功（Spring AI 2.1 真实 HITL API，五场景全过）
> 学习方式：亲手敲——我**不会**把代码写进主工程，你在独立目录敲（`F:/WorkBuddy/day12-practice/`）

## 本日文档

| 文档 | 内容 | 类型 |
|---|---|---|
| `README.md`（本篇） | HITL 审批边界 + 分步代码 + 五场景实测输出 + 验收清单 + 排错复盘 | 动手主线 |
| `深度解读-HITL暂停与恢复.md` | 四件套：设计原理 + 真实源码 file:line + 参数机理 + 场景表 + 面试话术 | 原理深挖 |

> **每日文档规范**：关键点必须有「设计原理 + 真实源码解读（带 file:line）+ 作用/参数机理 + 使用场景」。本篇所有框架结论都来自 `spring-ai-model-2.1.0-sources.jar` 解包，已用 javap 核验签名，禁止凭记忆编造。

## 今天要拿到什么（说人话）

1. 一道**人工审批闸门**：高风险写操作（提交申请）执行前**强制暂停**，等人批准/拒绝后才动。
2. 一套 Spring AI 2.1 **真实的 HITL API**：`ToolCallConfirmationPolicy` / `ToolCallConfirmationRequiredException` / `ToolCallDecision` / `ToolCallDecisions`——不是自己造轮子，是框架原生支持。
3. 一个高频面试题：**"高风险写操作你怎么防止 Agent 乱来？"** 用"元数据声明 + 整批暂停 + 人工决策 + 拒绝回填"讲清。

## 立项认知：为什么要 HITL

Day11 的写链路有一个致命假设——**模型说提交就真的提交**。但模型会误判意图、会被提示注入、会参数抽错。对于"提交请假/转账/下单"这类**不可逆写操作**，不能让模型单方面决定。

路线第 3 周专门留一天做"审批边界"，核心认知：

- **读操作**（查余额、查制度）无副作用 → 无需审批，直接执行（Day11 读链路）。
- **写操作**（提交申请）有副作用且不可逆 → **必须暂停等人确认**（今天）。
- 面试和生产的分水岭：**能不能说清哪些操作需要人工兜底、框架怎么支持暂停-恢复**。

框架（Spring AI 2.1）原生支持这件事——`DefaultToolCallingManager` 默认策略 `fromToolMetadata()`（`DefaultToolCallingManager.java:162`），读到 `@Tool(requiresConfirmation=true)` 的工具调用就暂停。今天用真实 API 把这套机理跑通。

## 前置检查 / 目录结构

本机依赖（已核验，2026-12-21）：

```bash
# HITL 四个核心类都在 spring-ai-model 2.1.0
ls E:/repo/org/springframework/ai/spring-ai-model/2.1.0/*sources*.jar
# 注意：FunctionToolCallback 生成 schema 需要 victools（5.0.0），classpath 要带
```

你要敲出的文件树（独立目录，不碰主工程）：

```
F:/WorkBuddy/day12-practice/
├── src/
│   └── HitlDemo.java   # 五场景，一个文件
├── cp_full.txt          # 完整 classpath（从主工程生成）
└── out/                 # 编译产物
```

生成 classpath（**这次不能偷懒用最小 cp**——`FunctionToolCallback` 需要 victools-jsonschema 生成入参 schema）：

```bash
cd E:/workspace/ai-knowledge-base/server
mvn -o dependency:build-classpath -Dmdep.outputFile=cp_full.txt -Dmaven.repo.local=E:/repo -q
cp cp_full.txt F:/WorkBuddy/day12-practice/cp_full.txt
rm -f cp_full.txt
```

> **踩坑预告**：用最小 classpath 会在运行时报 `NoClassDefFoundError: com/github/victools/jsonschema/generator/Module`——因为 `FunctionToolCallback.build()` 要用 victools 生成输入 schema。必须用主工程完整 cp。

---

## Step 1 · 建两个工具：读（免审批）+ 写（需审批）

**原理**：HITL 的声明点在工具的**元数据**上。读工具普通构建即可；写工具通过 `ToolMetadata.builder().requiresConfirmation(true).build()` 声明"调用它之前必须人工确认"——等价于注解式的 `@Tool(requiresConfirmation=true)`（`Tool.java:75`）。

```java
// 读工具：无需审批
static ToolCallback readTool() {
    return FunctionToolCallback.builder("queryLeaveBalance",
            (Map<String, Object> args, ToolContext ctx) ->
                    "E1001 余额 " + BALANCE.get("E1001") + " 天")
            .description("查余额").inputType(Map.class).build();
}

// 写工具：元数据声明需审批（对应 @Tool(requiresConfirmation=true)）
static ToolCallback writeToolRequiresConfirm() {
    ToolMetadata meta = ToolMetadata.builder().requiresConfirmation(true).build();
    return FunctionToolCallback.builder("submitLeaveRequest",
            (Map<String, Object> args, ToolContext ctx) -> {
                int days = Integer.parseInt(String.valueOf(args.get("days")));
                String emp = String.valueOf(args.get("employeeId"));
                int left = BALANCE.get(emp) - days;
                BALANCE.put(emp, left);
                return "已提交：" + emp + " 请假 " + days + " 天，余额 " + left;
            })
            .description("提交请假（高风险写操作）").inputType(Map.class)
            .toolMetadata(meta).build();   // ★ 关键：声明需审批
}
```

**一句话**：`requiresConfirmation=true` 是"这个工具要人批准"的声明，框架执行前会检查它——不声明就不会触发 HITL。

## Step 2 · 构造"模型想调用写工具"的意图

**原理**：HITL 的判断发生在**工具执行前**。我们模拟模型返回一条 `ToolCall`（真实项目由模型输出），构造 `ChatResponse` 交给 Manager。

```java
static AssistantMessage.ToolCall call(String id, String name, String args) {
    return new AssistantMessage.ToolCall(id, "function", name, args);   // record(id,type,name,arguments)
}
static ChatResponse response(AssistantMessage.ToolCall call) {
    AssistantMessage am = AssistantMessage.builder().content("").toolCalls(List.of(call)).build();
    return new ChatResponse(List.of(new Generation(am)));
}
static Prompt prompt(ToolCallback... tools) {
    var options = DefaultToolCallingChatOptions.builder().toolCallbacks(tools).build();
    return new Prompt(List.of(new UserMessage("测试")), options);
}
```

## Step 3 · 场景1：无决策 → 整批暂停（核心）

**原理**：`executeToolCalls(prompt, response)`（两参版本，无决策）执行前，`DefaultToolCallingManager.java:285-289` 先算出需要审批的调用 key，非空就抛 `ToolCallConfirmationRequiredException`——**整批一个都不执行**（源码注释明确 "None of the batch's tool calls ran"）。

```java
ToolCallingManager mgr = DefaultToolCallingManager.builder()
        .toolCallConfirmationPolicy(ToolCallConfirmationPolicy.fromToolMetadata())
        .build();
try {
    mgr.executeToolCalls(prompt(queryTool, submitTool), response(writeCall));
} catch (ToolCallConfirmationRequiredException e) {
    System.out.println("待决策 key=" + e.getToolCallIds());   // [c1]
    System.out.println("余额=" + BALANCE.get("E1001"));        // 15，未动
}
```

**一句话**：这就是审批边界——**写操作在人工决策前零副作用**，异常是"暂停信号"不是"错误"。

## Step 4 · 场景2/3：allow 执行、deny 回填

**原理**：人工决策用 `ToolCallDecisions`（一条调用一个决策），带决策调三参版本 `executeToolCalls(prompt, response, decisions)`。allow 的调用执行；deny 的调用**不执行**，把拒绝消息作为 `ToolResponse` 回填给模型（`DefaultToolCallingManager.java:311-314`）。

```java
// allow → 执行
ToolCallDecisions allow = ToolCallDecisions.of(ToolCallDecision.allow("c1"));
mgr.executeToolCalls(prompt, response, allow);          // 余额 15→12

// deny → 不执行，回填拒绝消息给模型
ToolCallDecisions deny = ToolCallDecisions.of(
        ToolCallDecision.deny("c1", "用户拒绝：需主管审批后再提交"));
mgr.executeToolCalls(prompt, response, deny);           // 余额仍 15
```

**一句话**：deny 不是抛异常，而是**把拒绝理由作为工具结果回填给模型**——模型能据此向用户解释"为什么没办成"，这是 HITL 最精妙的设计。

## Step 5 · 场景4/5：读工具免审批 + forTools 策略

**原理**：① 读工具元数据没声明需审批 → 无决策也能直接执行；② 策略可插拔——`forTools("submitLeaveRequest")` 按工具名判定，即使元数据没声明也拦截（`ToolCallConfirmationPolicy.java:70`）。

```java
// 读工具无决策直接执行
mgr.executeToolCalls(prompt, response(readCall));       // 执行成功

// forTools 策略：按工具名拦截
ToolCallingManager mgr2 = DefaultToolCallingManager.builder()
        .toolCallConfirmationPolicy(ToolCallConfirmationPolicy.forTools("submitLeaveRequest"))
        .build();
// 即使工具元数据没声明，forTools 仍拦截
```

**一句话**：`fromToolMetadata()`（注解声明）和 `forTools()`（名字清单）是两种策略，还能用 `.or()` 组合（`ToolCallConfirmationPolicy.java:48`）——**审批规则可插拔**。

## Step 6 · 编译运行

```bash
cd "F:/WorkBuddy/day12-practice"
javac -encoding UTF-8 -cp "$(cat cp_full.txt)" -d out src/HitlDemo.java
java -Dfile.encoding=UTF-8 -cp "out;$(cat cp_full.txt)" demo.HitlDemo
```

---

## 实测验收（主工程 mvn -o compile EXIT=0 + java 运行，五场景全过）

五场景实测输出（关键行）：

| 场景 | 决策 | 结果 | 余额 E1001 |
|---|---|---|---|
| 1 无决策 | 无 | 抛 `ToolCallConfirmationRequiredException`，待决策=[c1]，整批未执行 | 15 |
| 2 allow | allow(c1) | 写操作执行，回填"已提交" | 15→12 |
| 3 deny | deny(c1, 自定义消息) | 不执行，回填"用户拒绝：需主管审批后再提交" | 15 |
| 4 读工具 | 无 | 无需审批，直接执行，回填余额 | 15 |
| 5 forTools 策略 | 无 | 元数据没声明也拦截，待决策=[c3] | 15 |

**核心验证点**：场景1 和场景3 的余额都保持 **15**——写操作在"无决策"和"被拒绝"两种情况下都零副作用，这就是审批边界的硬证据。

## 代码落点与验收复盘

| 内容 | 落点 |
|---|---|
| 完整五场景 Demo（已提交） | `server/src/main/java/com/ai/kb/agent/demo/HitlDemo.java` |
| 用户亲手敲的目录 | `F:/WorkBuddy/day12-practice/`（已完成，163 行，主工程实测通过） |
| 框架源码 | `spring-ai-model-2.1.0-sources.jar` → `model/tool/ToolCall*.java` |

**主工程实测**：`mvn -o compile -q -Dmaven.repo.local=E:/repo` EXIT=0；`java -cp "target/classes;$(cat cp.txt)" com.ai.kb.agent.demo.HitlDemo` 五场景全过——余额 **15 / 12 / 15**，场景3 回填"用户拒绝：需主管审批后再提交"，场景5 `forTools` 策略对未打标工具仍拦截。与临时实测版结论完全一致。

## 排错复盘（预期踩坑）

1. **`NoClassDefFoundError: com/github/victools/jsonschema/generator/Module`**：`FunctionToolCallback.build()` 用 victools 生成入参 schema，最小 classpath 缺这个 jar → 必须用主工程完整 cp（`cp_full.txt`）。
2. **deny 后以为会抛异常**：不会。deny 是正常决策，工具不执行，拒绝消息回填给模型（源码 `:311-314`）。别在 deny 分支写 catch 逻辑。
3. **决策 key 写错**：`ToolCallDecisions.of(ToolCallDecision.allow("c1"))` 的 `"c1"` 必须是 `ToolCall.id()`；无 id 时用位置键 `#0`（`ToolCallDecisions.java:63`）。key 不匹配会 `Assert` 失败。
4. **带 decisions 执行时漏给某条调用**：`checkDecisions`（`DefaultToolCallingManager.java:446-455`）要求每条工具调用都有决策，漏一条直接断言失败。

## 验收清单

- [ ] 五场景全部跑通，余额 15/12/15/15/15 与实测表一致
- [ ] 亲眼确认场景1 无决策时抛异常且余额未动（整批暂停）
- [ ] 亲眼确认场景3 deny 时拒绝消息回填给模型
- [ ] 能说清 allow/deny 的区别：执行 vs 回填拒绝理由
- [ ] 能说清 `fromToolMetadata()` 与 `forTools()` 两种策略的区别
