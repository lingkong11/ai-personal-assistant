# Day 11 · 端到端主链路串通（RAG 问答 + Agent 写操作）

> 学习路线：第 3 周 · 项目串通 + 演示准备 的第 11 天（第 3 周开局）
> 路线原文：「串主流程：RAG 答制度问题 + Agent 处理"提交申请"写操作」→ 产出「端到端主链路」
> 状态：2026-12-21 实测编译通过 + 运行成功（纯 Java，零依赖，六场景全过）
> 学习方式：亲手敲——我**不会**把代码写进主工程，你在独立目录敲（`F:/WorkBuddy/day11-practice/`）

## 本日文档

| 文档 | 内容 | 类型 |
|---|---|---|
| `README.md`（本篇） | 端到端串联 + 分步代码 + 六场景实测输出 + 验收清单 + 排错复盘 | 动手主线 |
| `深度解读-编排层与统一契约.md` | 四件套：设计原理 + 真实源码 file:line + 参数机理 + 场景表 + 面试话术 | 原理深挖 |

> **每日文档规范**：关键点必须有「设计原理 + 真实源码解读（带 file:line）+ 作用/参数机理 + 使用场景」。本篇所有框架结论都来自真实 sources.jar 与主工程已落地代码，已用 javap / 源码核对，禁止凭记忆编造。

---

## 今天要拿到什么（说人话）

1. 一条**端到端主链路**：一个入口 `handle(question)` 进来，自动分流到「读链路（制度问答）」或「写链路（提交申请）」，最后统一返回一个 `Decision`。
2. 一次**编排能力的升级**：前 10 天你敲的都是单点能力（工具、ReAct、落盘、兜底），今天第一次把它们**串起来**——这才是"项目"和"Demo 集合"的分水岭。
3. 一个高频面试题：**"你的 RAG 问答和 Agent 写操作是怎么串起来的？"** 用"意图路由 + 双链路 + 统一契约"三句话讲清。

## 立项认知：为什么第 11 天专门练"串"

路线前 10 天是**搭积木**：Day4 权限过滤、Day5 混合检索、Day6 工具调用、Day7 ReAct 护栏、Day8 状态落盘、Day9 工程化、Day10 失败兜底。每一块都能单独跑，但**用户不会分别调用它们**——用户只会提一个问题："住宿费能报多少？"或"帮我请 3 天假"。

端到端主链路要解决三件事：

- **入口统一**：不能让用户在问答框和申请框之间自己选，得系统判断意图（意图路由）。
- **链路分流**：读问题走 RAG（安全、只读），写问题走 Agent（有副作用、要护栏）。两条链路的护栏完全不同——**读链路怕幻觉，写链路怕重复执行**。
- **出口统一**：无论哪条链路，都返回同一种 `Decision(answer, degraded, reason, route)`，让上游能统一处理"降级但可见"。

路线第 3 周验收说"每个技术点能对应到具体模块"——今天就是把前 10 天的技术点各就各位，串成一条能演示的主链路。

## 前置检查 / 目录结构

本机依赖：Day11 是**纯 Java 零依赖**（编排层只用到 JDK 自带的 `regex`/`Map`/`record`），不需要 Spring AI jar——因为你串的是**设计逻辑**，每个环节背后的真实框架能力在深度解读里给 file:line 映射。

你要敲出的文件树（独立目录，不碰主工程）：

```
F:/WorkBuddy/day11-practice/
├── src/
│   └── EndToEndDemo.java   # 一个文件，编排层 + 两条链路
└── out/                     # 编译产物
```

建目录：

```bash
mkdir -p "F:/WorkBuddy/day11-practice/src" "F:/WorkBuddy/day11-practice/out"
```

> 今天**不需要 cp.txt**：Demo 零依赖，`javac`/`java` 直接跑。这也是刻意设计——让你聚焦"编排"本身，不被依赖细节干扰。

---

## Step 1 · 先立统一契约 `Decision`

**原理**：所有链路都收敛到同一个返回类型，这是"端到端"能成立的的前提。相比 Day9/10 的 `Decision(answer, degraded, reason)`，今天多一个 `route` 字段，标明"这个结果从哪条链路来的"——方便观测和排障。

```java
record Decision(String answer, boolean degraded, String reason, String route) {
    @Override public String toString() {
        return "Decision{route=" + route + ", degraded=" + degraded
                + ", reason=" + reason + ", answer='" + answer + "'}";
    }
}
```

**一句话**：`degraded` 回答"这结果是不是降级来的"，`reason` 回答"为什么降级"，`route` 回答"走的哪条链路"——三者齐全，才叫"降级但可见"。

## Step 2 · 编排层：一个入口，两条链路

**原理**：`Orchestrator.handle()` 是全局唯一入口。它先做意图路由，再分流到读/写链路，最后统一收敛到 `Decision`。这是 Day11 的灵魂——**串的本质是编排，不是堆砌**。

```java
static class Orchestrator {
    Decision handle(String question, String tenant, String sessionId) {
        System.out.println("  [入口] question='" + question + "' tenant=" + tenant + " session=" + sessionId);
        Intent intent = route(question);                    // ① 意图路由
        System.out.println("  [路由] → " + intent);

        Decision d = (intent == Intent.RAG_QUERY)
                ? ragBranch(question, tenant)               // ② 读链路
                : writeBranch(question, sessionId);         // ③ 写链路

        System.out.println("  [出口] route=" + d.route() + " degraded=" + d.degraded());
        return d;                                            // ④ 统一出口
    }
}
```

**意图路由怎么写**（demo 用关键词规则，可解释、可离线）：

```java
Intent route(String q) {
    // 写意图优先：出现动作词
    if (Pattern.compile("提交|申请|请假|帮我|办理|预订").matcher(q).find()) return Intent.WRITE_ACTION;
    // 读意图：问句/制度类
    if (Pattern.compile("多少|怎么|吗|\\?|？|制度|规定|政策|标准|上限").matcher(q).find()) return Intent.RAG_QUERY;
    return Intent.RAG_QUERY;   // 兜底走读链路（读比写安全）
}
```

> **设计要点**：① 写意图优先判定——因为写操作有副作用，误判成读会漏掉护栏；② 兜底走读链路——**读比写安全**，宁可答不出来也不能误触发写操作。真实项目这层应换 LLM 分类（见深度解读）。

## Step 3 · 读链路：RAG 制度问答（Day4/5/10 复用）

**原理**：读链路的三大护栏——权限预过滤 → 检索 → 空结果拒绝幻觉。对应主工程 `rag/hybrid/` 与 `FailureDrillDemo`。

```java
Decision ragBranch(String question, String tenant) {
    // ① 权限预过滤（Day4）：先按 tenant + PUBLIC 缩小范围
    List<Policy> visible = new ArrayList<>();
    for (Policy p : KB)
        if (tenant.equals(p.tenant()) && "PUBLIC".equals(p.docType())) visible.add(p);

    // ② 检索（Day5）：关键词命中近似（真实项目是 BM25+向量+RRF）
    List<Policy> hits = new ArrayList<>();
    for (Policy p : visible)
        if (question.contains(p.question())) hits.add(p);

    // ③ 空检索兜底（Day10）：拒绝幻觉，跳过 LLM
    if (hits.isEmpty()) {
        return new Decision("抱歉，知识库中暂时没有相关内容……",
                true, "RETRIEVAL_EMPTY: 权限内无命中，跳过 LLM 调用，拒绝幻觉", "RAG_QUERY");
    }
    Policy top = hits.get(0);
    return new Decision(top.answer() + "（来源:" + top.id() + "）", false, null, "RAG_QUERY");
}
```

**一句话**：权限过滤在检索**之前**（Day4 源码铁证：过滤 predicate 在算 cosine 之前），被过滤的敏感文档根本不参与命中——这是"预过滤"而非"事后过滤"。

## Step 4 · 写链路：提交申请（Day6/7/8/9 复用）

**原理**：写链路的四大护栏——强校验 → 幂等 → 余额校验 → 事务边界。对应主工程 `agent/tool/`、`react/`、`loopself/`、`real/`。

```java
Decision writeBranch(String question, String sessionId) {
    int days = extractDays(question);            // 抽参（真实项目由 Tool Calling 输出）
    String emp = "E1001";
    String argsJson = "{\"employeeId\":\"" + emp + "\",\"days\":" + days + "}";

    // ① 强校验（Day6 Bean Validation）：days 1~20
    if (days < 1 || days > 20)
        return new Decision("", true,
                "VALIDATION_FAILED: days=" + days + " 超出 1~20 范围，未落库", "WRITE_ACTION");

    // ② 状态落盘幂等（Day8）：sessionId + tool#argsHash
    Set<String> calls = SESSION_CALLS.computeIfAbsent(sessionId, k -> new HashSet<>());
    String key = "submitLeaveRequest#" + argsHash(argsJson);
    if (calls.contains(key))
        return new Decision("该申请已提交过（幂等跳过）……",
                true, "IDEMPOTENT_SKIP: 同 session 同参数，不重复执行", "WRITE_ACTION");

    // ③ 余额校验（业务规则）
    int left = BALANCE.get(emp);
    if (days > left)
        return new Decision("", true, "BALANCE_INSUFFICIENT: 余额不足", "WRITE_ACTION");

    // ④ 受控执行 + 事务边界（Day7 护栏 / Day9 LLM 在事务外）
    BALANCE.put(emp, left - days);
    calls.add(key);                              // 登记幂等键
    return new Decision("请假申请已提交：" + emp + " 请假 " + days + " 天……",
            false, null, "WRITE_ACTION");
}
```

**一句话**：写操作三道闸——**校验挡非法参数、幂等挡重复执行、余额挡业务超限**，三道都过了才落库；LLM 生成话术在事务外，不占 DB 连接。

## Step 5 · main 串六场景

按 README 顶部实测输出的六个场景，把 `handle()` 依次调用起来。重点观察：

- 场景1（制度问答）与场景2（提交申请）走**不同链路**但返回**同类型** Decision；
- 场景5（重复提交）第二次调用 `degraded=true`，但余额只扣一次——**幂等生效**；
- 场景4（超额）、场景6（敏感）都是"安全的拒绝"。

## Step 6 · 编译运行

```bash
cd "F:/WorkBuddy/day11-practice"
javac -encoding UTF-8 -d out src/EndToEndDemo.java
java -Dfile.encoding=UTF-8 -cp out demo.EndToEndDemo
```

---

## 实测验收（主工程 mvn 编译 + 运行全过）

六个场景实测输出（节选关键行）：

| 场景 | 输入 | 路由 | degraded | reason | 余额 |
|---|---|---|---|---|---|
| 1 制度问答 | 住宿费能报多少 | RAG_QUERY | false | — | — |
| 2 提交申请 | 帮我提交3天年假 | WRITE_ACTION | false | — | 15→12 |
| 3 空知识库 | 食堂几点开饭 | RAG_QUERY | true | RETRIEVAL_EMPTY | — |
| 4 超额申请 | 提交100天年假 | WRITE_ACTION | true | VALIDATION_FAILED | 仍 12 |
| 5 重复提交 | 同一 session 两次 | WRITE_ACTION | true(第2次) | IDEMPOTENT_SKIP | 12→10(只扣一次) |
| 6 跨租户敏感 | 总监薪资多少 | RAG_QUERY | true | RETRIEVAL_EMPTY | — |

**核心验证点**：场景5 重复提交余额是 **10 不是 8**——证明幂等护栏挡住了重复扣款，这是"写链路可演示"最硬的证据。

## 代码落点与验收复盘

| 内容 | 落点 |
|---|---|
| 完整六场景 Demo（实测参考） | `F:/WorkBuddy/.tmp-orca/day11-demo/src/EndToEndDemo.java` |
| 用户亲手敲的代码（已提交） | `server/src/main/java/com/ai/kb/agent/demo/EndToEndDemo.java`（135 行，包 `com.ai.kb.agent.demo`） |
| 主工程对应真实组件 | `agent/tool/`、`agent/react/`、`agent/loopself/`、`agent/real/`、`rag/hybrid/` |

**主工程实测**（2026-12-21）：
- `mvn -o compile -q -Dmaven.repo.local=E:/repo` → EXIT=0
- `java -cp "target/classes;$(cat cp.txt)" com.ai.kb.agent.demo.EndToEndDemo` → 六场景全过，余额 12 / 12 / 10（幂等生效）
- 用户敲的版本与实测参考的差异：① 多一个未使用的 import（`DecisionDocumentFilter`，pom 有该 jar，不影响编译）；② `argsHash` 用 `sb.substring(0,16)` 替代 `sb.toString().substring(0,16)`（StringBuilder 自带 substring，功能一致）；③ 未重写 `Decision.toString()`，显示为 record 默认方括号格式（不影响功能）。三处均不影响正确性，保留用户原样。

## 排错复盘（预期踩坑）

1. **中文乱码**：`javac` 必须带 `-encoding UTF-8`，`java` 带 `-Dfile.encoding=UTF-8`。若控制台仍乱码是终端 GBK 解码问题，不影响逻辑。
2. **意图路由误判**：如果"帮我查一下住宿费"被判成写链路——因为"帮我"是写关键词。这是 demo 规则路由的局限，真实项目用 LLM 分类 + 置信度；demo 里可把"查"加入读关键词、或读关键词优先于"帮我"。
3. **抽参失败**：`extractDays` 靠正则 `(\d+)\s*天`，"请三天"（中文数字）抠不出来 → days=-1 → 校验拦截（安全降级）。真实项目由模型 Tool Calling 输出结构化参数。

## 验收清单

- [ ] 六场景全部跑通，输出与实测表一致
- [ ] 亲眼确认场景5 重复提交余额只扣一次（幂等）
- [ ] 亲眼确认场景4 超额申请余额不变（校验拦截）
- [ ] 能说清"读链路怕幻觉、写链路怕重复"的分工
- [ ] 能说清 `Decision` 四个字段各自回答什么问题
