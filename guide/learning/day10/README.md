# Day 10 · 失败演练（工具异常 / JSON 截断 / 检索为空 + 兜底降级）

> 学习路线：第 2 周 · Agent 最小闭环 + 工程化映射 的第 10 天（第 2 周收官日）
> 知识点对照：`guide/week2-agent/` 失败与降级相关（K11 工程化映射延伸）
> 状态：2026-12-21 实测编译通过 + 运行成功（纯 Java，Spring AI 2.1.0 真实源码 + Jackson 3）
> 学习方式：亲手敲——我**不会**把代码写进主工程，你在独立目录敲（`F:/WorkBuddy/day10-practice/`）

## 本日文档

| 文档 | 内容 | 类型 |
|---|---|---|
| `README.md`（本篇） | 三场景失败演练 + 分步代码 + 实测输出 + 验收清单 + 排错复盘 | 动手主线 |
| `深度解读-失败兜底与降级.md` | 四件套：设计原理 + 真实源码 file:line + 参数机理 + 场景表 + 面试话术 | 原理深挖 |

> **每日文档规范**：关键点必须有「设计原理 + 真实源码解读（带 file:line）+ 作用/参数机理 + 使用场景」。本篇所有框架结论都来自真实 sources.jar（spring-ai-model 2.1.0），已用 javap 核验签名，禁止凭记忆编造。

## 今天要拿到什么（说人话）

1. 三套**能跑的兜底机制**：工具异常（回填 / 抛出 / 白名单）、JSON 截断（检测→补全→降级）、检索为空（拒绝幻觉）。
2. 一个贯穿三场景的核心认知——**失败不可怕，静默失败才可怕**：所有兜底都必须返回 `degraded=true` + `reason`，让上游能提示用户。
3. 一个高频面试题——**"Agent 里工具报错了你怎么处理"**，用"回填 vs 抛出"的取舍和源码证据讲清。

## 立项认知：为什么第 2 周最后一天专门练"失败"

Day6~9 你敲的全是**成功路径**：工具正常调用、ReAct 正常收敛、状态正常落盘、工程映射正常运行。但面试和生产的分水岭恰恰在**失败路径**：

- 你调工具，**工具抛异常了**，Agent 是崩溃、还是能自我纠正？（→ 场景1：框架的异常回填）
- 模型按 JSON Schema 输出，**max_tokens 用尽把它截断了**，你的 `ObjectMapper.readValue` 直接炸，怎么办？（→ 场景2：截断检测与降级）
- 权限过滤后**一条文档都没命中**，你是让模型自由发挥编一段，还是明确说"没找到"？（→ 场景3：拒绝幻觉）

路线原文第 2 周验收要求"失败场景可演示"——今天就是把这三个失败场景逐个跑通，并给每个配上"降级但可见"的兜底。记住路线一页纸的话：**失败场景演示比成功场景更能体现工程能力**。

## 前置检查 / 目录结构

本机依赖（已核验，2026-12-21）：

```bash
# spring-ai-model 含 ToolExecutionExceptionProcessor / BeanOutputConverter
ls E:/repo/org/springframework/ai/spring-ai-model/2.1.0/*sources*.jar
# Jackson 3（Spring AI 2.1 内部用 tools.jackson，非 com.fasterxml.jackson 2.x）
ls E:/repo/tools/jackson/core/jackson-databind/3.1.8/jackson-databind-3.1.8.jar
```

你要敲出的文件树（独立目录，不碰主工程）：

```
F:/WorkBuddy/day10-practice/
├── src/
│   └── FailureDrillDemo.java   # 三场景，一个文件
├── cp.txt                       # 依赖 classpath
└── out/                         # 编译产物
```

生成 classpath：

```bash
cd "F:/WorkBuddy/day10-practice"
cat > cp.txt << 'EOF'
E:/repo/org/springframework/ai/spring-ai-model/2.1.0/spring-ai-model-2.1.0.jar;E:/repo/org/springframework/ai/spring-ai-commons/2.1.0/spring-ai-commons-2.1.0.jar;E:/repo/org/springframework/spring-core/7.1.0/spring-core-7.1.0.jar;E:/repo/org/springframework/spring-jcl/6.2.9/spring-jcl-6.2.9.jar;E:/repo/tools/jackson/core/jackson-databind/3.1.8/jackson-databind-3.1.8.jar;E:/repo/tools/jackson/core/jackson-core/3.1.8/jackson-core-3.1.8.jar;E:/repo/com/fasterxml/jackson/core/jackson-annotations/2.21/jackson-annotations-2.21.jar;E:/repo/org/slf4j/slf4j-api/2.0.18/slf4j-api-2.0.18.jar
EOF
```

> **Jackson 版本坑**：Spring AI 2.1 内部用 **Jackson 3**（`tools.jackson.databind.json.JsonMapper`），不是网上老教程的 `com.fasterxml.jackson.databind.ObjectMapper`。用错包编译就报 `找不到符号`。本机 Jackson 3 是 3.1.8，annotations 仍是 2.21（Jackson 3 沿用 annotations 2.x 的坐标）。

---

## Step 1 · 场景1：工具异常 —— 框架帮你兜，但你要选策略

**原理**：工具执行抛异常时，Spring AI 不会让 Agent 直接崩。链路是：`FunctionToolCallback.call()` 把工具的异常包装成 `ToolExecutionException` → `DefaultToolCallingManager` 捕获后交给 `ToolExecutionExceptionProcessor.process()` → 决定是**把异常消息转成文本回填给模型**（模型看到错误可自我纠正），还是**直接抛出**（应用自己兜底）。选择权在你。

```java
ToolDefinition def = DefaultToolDefinition.builder()
        .name("queryLeaveBalance")
        .description("查询假期余额")
        .inputSchema("{}")
        .build();

// 工具内部抛异常 → 被包装成 ToolExecutionException
ToolExecutionException tex = new ToolExecutionException(def,
        new RuntimeException("余额服务连接超时（模拟依赖故障）"));

// ① 默认 processor：alwaysThrow=false → 返回异常 message 文本回填给模型
ToolExecutionExceptionProcessor lenient = new DefaultToolExecutionExceptionProcessor(false);
String backfill = lenient.process(tex);   // "余额服务连接超时（模拟依赖故障）"

// ② 严格 processor：alwaysThrow=true → 直接抛出
ToolExecutionExceptionProcessor strict = new DefaultToolExecutionExceptionProcessor(true);
// strict.process(tex) → 抛 ToolExecutionException

// ③ 白名单：指定异常类型强制抛出
ToolExecutionExceptionProcessor whitelist = DefaultToolExecutionExceptionProcessor.builder()
        .alwaysThrow(false)
        .rethrowExceptions(List.of(IllegalStateException.class))
        .build();
```

**关键点**（实测五条路径）：
- **默认 `alwaysThrow=false`**：`process()` 返回异常 message 字符串，框架把它作为 tool response 回填给模型 → 模型可道歉、换参数重试。适合**读操作**和"可自我纠正"的失败。
- **`alwaysThrow=true`**：直接抛 `ToolExecutionException`，打断循环。适合**高风险写操作**——不能让"扣款失败"被静默当成"扣款成功"。
- **白名单 `rethrowExceptions`**：源码 `:62-64` 用 `isAssignableFrom` 匹配异常类型，命中就 unwrap 后重抛。适合"鉴权失败"这类必须中断的异常。
- **非 RuntimeException 的 cause 永远重抛**（源码 `:66-70`）：IOException、OutOfMemoryError 这类 checked 异常不会被吞成文本。
- **空 message 有兜底**（源码 `:75-79`）：框架自动拼 `Exception occurred in tool: <name> (<type>)`，不会返回 null。

> 异常回填的源码逐行解读（含 4 条分支的判断顺序）见深度解读 §三，基于 `DefaultToolExecutionExceptionProcessor.java:57-85`。

## Step 2 · 场景2：JSON 截断 —— 框架不兜底，你必须自己补

**原理**：模型按 JSON Schema 输出时，`max_tokens` 用尽会把 JSON 截断在任意位置。框架的 `BeanOutputConverter.convert()`（源码 `:190-195`）只做两件事：文本清洗 → `jsonMapper.readValue(text, type)`。**截断的 JSON 直接抛 `UnexpectedEndOfInputException` / `StreamReadException`（非受检，继承 `JacksonException extends RuntimeException`），框架不做任何修复**。所以"检测→补全→降级"必须自己写。

```java
JsonMapper mapper = JsonMapper.builder().build();

// 完整 JSON：直接解析成功
Answer ok = mapper.readValue(
    "{\"answer\":\"住宿费每月800\",\"confidence\":90,\"sources\":[\"s1\",\"s2\"]}",
    Answer.class);

// 截断 JSON：readValue 直接抛 JacksonException（非受检）
// 三种典型截断：断在数组中间 / 断在数字中间 / 断在逗号后
// {"answer":"...","sources":["s1","s2"    ← 断在数组
// {"answer":"...","confidence":9           ← 断在数字
// {"answer":"...","confidence":90,         ← 断在逗号
```

兜底三级策略（这是今天要亲手敲的核心）：

```java
static <T> Decision parseWithRepair(JsonMapper mapper, String text, Class<T> type) {
    // L1 原样解析
    try { return new Decision(mapper.readValue(text, type).toString(), false, null); }
    catch (JacksonException e) { /* 落到 L2 */ }

    // L2 补全括号/引号/数组后再解析
    String repaired = repairJson(text);
    try {
        T obj = mapper.readValue(repaired, type);
        return new Decision(obj.toString(), true,
            "JSON_TRUNCATED_REPAIRED: 检测到截断，补全结构后解析成功（DEGRADED）");
    } catch (JacksonException e) { /* 落到 L3 */ }

    // L3 降级：不静默返回 null，明确 reason 让上游提示用户重试
    return new Decision("", true,
        "JSON_UNREPAIRABLE: 截断严重无法补全，跳过结构化解析，请以纯文本重试或提高 max_tokens");
}
```

`repairJson()` 按栈追踪未闭合的 `{ [ "`，逐个补回（完整实现见文末"完整代码"或临时 Demo）。

**关键点**（实测四个现象）：
1. 截断抛的是 `UnexpectedEndOfInputException`（断在数组/对象未闭合）或 `StreamReadException`（断在对象条目之间），**都继承 `JacksonException extends RuntimeException`——非受检，不需要 try-catch 受检异常**。
2. 补全能救回大部分截断（断在数组、引号、逗号后），但**标记为 `degraded=true`**——数据虽解析出来，但要让上游知道这是修复过的。
3. **隐蔽陷阱：断在数字中间会静默改值**——`confidence: 90` 被截成 `confidence: 9`，补全后解析成功但值从 90 变成 9，补全是**不会纠正数值**的。这是最危险的一类，面试能讲出来是加分项。
4. 断在非法 token 中间（如 `{"answer": tru`）补全后仍解析失败 → L3 降级，返回空答案 + 明确 reason，绝不静默返回 null。

> `BeanOutputConverter.convert()` 的逐行解读与文本清洗链（ThinkingTagCleaner / MarkdownCodeBlockCleaner / WhitespaceCleaner）见深度解读 §三、§四。

## Step 3 · 场景3：检索为空 —— 拒绝幻觉，明确兜底

**原理**：RAG 检索在权限过滤后可能一条都不命中（Day4 的 `doFilterPredicate` 把越权文档全挡掉）。这时候如果把空上下文丢给模型，模型会**凭空编造答案**——这是 RAG 最典型的生产事故。正确做法：空结果时**跳过 LLM 调用**（省 token + 防幻觉），返回明确兜底话术；低分结果降级标注"仅供参考"。

```java
static Decision retrieveWithFallback(List<Chunk> hits, double threshold) {
    if (hits == null || hits.isEmpty()) {
        // 关键：空结果跳过 LLM 调用，返回兜底话术（拒绝幻觉）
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
            "RETRIEVAL_LOW_SCORE: 全部低于阈值，标注低置信后降级生成");
    }
    return new Decision("基于 " + above.size() + " 个高相关片段生成答案", false, null);
}
```

**关键点**（三分支）：
- **空结果**：`degraded=true` + `RETRIEVAL_EMPTY`，跳过模型。这是"拒绝幻觉"的硬边界——宁可说"没找到"，不可编造。
- **低分结果**：全部低于阈值时仍可生成，但必须标注"相关度较低、仅供参考"，把不确定性暴露给用户。
- **正常命中**：`degraded=false`，正常生成。
- 一个 `Decision` 贯穿三场景（answer / degraded / reason），这就是 Day9 "降级但可见"的统一返回契约——**三场景共用同一个返回结构，前端只要看 `degraded` 就能决定是否提示用户**。

## 编译 + 运行（把三场景串起来）

```bash
cd "F:/WorkBuddy/day10-practice"
mkdir -p out
javac -encoding UTF-8 -cp "$(cat cp.txt)" -d out src/FailureDrillDemo.java
java -Dfile.encoding=UTF-8 -cp "out;$(cat cp.txt)" demo.FailureDrillDemo
```

> Windows Git Bash 里 `$(cat cp.txt)` 展开 classpath；CMD 用 `type cp.txt`，PowerShell 用 `(Get-Content cp.txt) -join ''`。

## 我的实测输出（你敲完应对得上，关键片段）

```
========== Day10 失败演练 实测 ==========

----- 场景1 工具异常（回填 vs 抛出）-----
  [默认 alwaysThrow=false] process() 返回回填文本: 余额服务连接超时（模拟依赖故障）
    → 模型看到错误文本可自我纠正/道歉，Agent 循环不崩溃
  [严格 alwaysThrow=true] process() 抛出: ToolExecutionException
  [白名单 rethrow] IllegalStateException 被强制抛出 → 源码 :62-64 isAssignableFrom 判定
  [checked cause] 即使 lenient 也强制抛出 → 源码 :66-70 非 RuntimeException 直接 rethrow
  [空 message] 兜底文本: Exception occurred in tool: queryLeaveBalance (RuntimeException)

----- 场景2 JSON 截断（检测→补全→降级）-----
  [截断] readValue 抛 UnexpectedEndOfInputException / StreamReadException（非受检）
  [兜底] 断在数组/逗号 → degraded=true JSON_TRUNCATED_REPAIRED，补全后解析成功
  [静默失真] confidence:9（原 90）→ 补全成功但值被截断成 9，补全不纠正值！
  [降级] {"answer": tru → degraded=true JSON_UNREPAIRABLE，返回空答案 + 明确 reason

----- 场景3 检索为空（分层兜底，拒绝幻觉）-----
  [空结果] degraded=true RETRIEVAL_EMPTY → 抱歉，知识库中暂时没有相关内容...
  [低分] degraded=true RETRIEVAL_LOW_SCORE → 相关度较低（最高 0.31），仅供参考
  [正常] degraded=false → 基于 2 个高相关片段生成答案
```

**验收关键点（亲眼确认这三件事）**：
1. **同一个异常，4 种处理路径**（回填 / 抛出 / 白名单 / checked 强抛）——证明"异常怎么处理"是策略选择，不是框架写死。
2. **截断能补全但会静默改值**（90→9）——这是最容易踩的坑，也是最能体现深度的观察。
3. **空检索跳过 LLM、返回"没找到"**——证明你不会让模型编造答案。

## 进阶任务（有余力再做）

- **A. 接真实模型观察截断**：把 `max_tokens` 设很小（如 20）调用真实 qwen-plus，亲眼看到 JSON 被截断后 `readValue` 抛异常，再套上 L2/L3 兜底。
- **B. 回填文本喂回模型**：场景1 的 `backfill` 文本真正作为 `ToolResponseMessage` 回填，观察模型如何自我纠正（Day6 的异常闭环）。
- **C. 配置化截断阈值**：把 `threshold`、`alwaysThrow`、白名单做成 `@ConfigurationProperties`，不硬编码（呼应 Day9 的工程化映射）。
- **D. 降级联动状态落盘**：把三场景的 `degraded/reason` 用 Day8 的 checkpoint 落盘，崩溃恢复后能追溯"这次答案是降级来的"。

## 核心结论（面试能讲的）

1. **失败不可怕，静默失败才可怕**：所有兜底都返回 `degraded + reason`，让上游能提示用户。这是 Day9 "降级但可见"在三场景的统一落地。
2. **工具异常是策略选择**：`ToolExecutionExceptionProcessor` 默认回填（可自我纠正，适合读），`alwaysThrow=true` 或白名单重抛（不吞错，适合高风险写）；非 RuntimeException 的 cause 框架强制重抛。源码 `DefaultToolExecutionExceptionProcessor.java:57-85`。
3. **JSON 截断框架不兜底**：`BeanOutputConverter.convert()` 只做清洗 + `readValue`，截断直接抛非受检 `JacksonException`。自己写三级兜底：原样→补全→降级。
4. **补全有隐蔽陷阱**：断在数字中间会静默改值（90→9），补全只补结构不纠值——这是必须主动防御的一类。
5. **空检索拒绝幻觉**：空结果跳过 LLM 调用，返回"没找到"；低分标注"仅供参考"。宁可承认不知道，不可编造。

## 验收清单

- [ ] 能说出工具异常的默认策略（回填）和它的适用条件（读操作 / 可自我纠正）
- [ ] 能说清 `alwaysThrow=true` 和白名单 `rethrowExceptions` 分别解决什么问题
- [ ] 能背出框架"非 RuntimeException cause 强制重抛"的规则（源码 :66-70）
- [ ] 知道 JSON 截断抛的是非受检 `JacksonException`（`UnexpectedEndOfInputException` / `StreamReadException`）
- [ ] 能写出三级兜底：原样解析 → 补全结构 → 降级返回 degraded + reason
- [ ] 能讲出"补全会静默改值（90→9）"这个隐蔽陷阱
- [ ] 空检索能拒绝幻觉（跳过 LLM + 明确兜底话术），低分能标注低置信
- [ ] 三场景共用 `Decision(answer, degraded, reason)` 返回契约
- [ ] 能回答面试题"Agent 工具报错你怎么处理"（回填 vs 抛出 + 源码依据）

## 排错复盘（我实测踩过的坑，写给你参考）

| 现象 | 根因 | 修复 |
|---|---|---|
| 编译报 `找不到 ObjectMapper` / `readValue 找不到` | Spring AI 2.1 用 Jackson 3（`tools.jackson`），不是 Jackson 2（`com.fasterxml.jackson`） | 用 `tools.jackson.databind.json.JsonMapper`，classpath 加 jackson-databind/core 3.1.8 |
| 编译报 `DefaultToolExecutionExceptionProcessor 构造报错` | 它有两个构造器：`(boolean)` 和 `(boolean, List)` | 简单场景用 `new DefaultToolExecutionExceptionProcessor(false)`，白名单用 builder |
| 截断案例 `{"answer":"住宿费每` 补全后竟解析成功 | 断在字符串中间，补引号+补括号就能成合法 JSON（值为"住宿费每"） | 教学上要区分"可补全"和"不可补全"案例；用 `{"answer": tru` 演示真正降级 |
| "降级"案例没触发 L3 | 补全器太宽容，几乎总能补成合法 JSON | 用断在非法 token 中间的输入（`tru`/`fals`）触发真正失败 |
| 补全后 confidence 从 90 变 9 没报错 | 补全只补结构，不校验数值完整性 | 主动结合 `finish_reason=length` 判断截断，数字类字段要二次确认 |
| 运行有 SLF4J 警告 `No SLF4J providers` | classpath 只有 slf4j-api 无绑定实现 | 演示可忽略（不影响逻辑）；要消就加 slf4j-simple |
| 中文乱码 | 终端 GBK 解码 | `-Dfile.encoding=UTF-8`，不影响逻辑 |

---

## 代码落点与验收复盘（本轮亲手敲完后的检查结论）

> 本节在用户完成亲手敲写后填写：代码落点对照表 / bug 复盘 / 实测输出 / 验收勾选。

**代码落点**（本轮只出文档供手敲，代码仅在临时目录实测）：

| 内容 | 落点 |
|---|---|
| 完整三场景 Demo（主工程实测通过） | `server/src/main/java/com/ai/kb/agent/real/FailureDrillDemo.java` |
| 临时实测参考 | `F:/WorkBuddy/.tmp-orca/day10-demo/src/FailureDrillDemo.java` |

> 2026-12-21 用户明确要求「补全代码类 FailureDrillDemo」，代码已落进主工程同包 `com.ai.kb.agent.real`（与 Day9 `EngineeringMappingDemo` 并列），main 方法串三场景，`mvn -o compile` 通过 + `java -cp` 运行三场景全过。依赖无需改 pom（spring-ai-model + Jackson 3 均已在 pom 中）。**未 commit**。

**实测验收**（主工程环境 `mvn -o compile` 通过 + java 直接运行，三场景全过）：

| 场景 | 关键输出 | 结论 |
|---|---|---|
| ① 工具异常 | 回填文本 / 抛出 / 白名单 / checked 强抛 / 空 message 兜底 | ✓ 5 条路径全覆盖 |
| ② JSON 截断 | `UnexpectedEndOfInputException`；补全成功但 90→9；无法修复 L3 降级 | ✓ 三级兜底 + 静默失真陷阱 |
| ③ 检索为空 | 空结果拒绝幻觉 / 低分降级 / 正常生成 | ✓ 三分支全覆盖 |

**bug 复盘**：本轮临时实测主要踩了 2 个坑——① Jackson 版本（必须用 Jackson 3 的 `tools.jackson`，老教程的 `com.fasterxml.jackson` 2.x 编译不过）；② 教学案例设计（一开始"降级"案例补全后仍能解析，改用断在非法 token 的输入才真正触发 L3）。零残留 bug。核心教训：**兜底代码本身也要测**——"我以为会降级"和"实际真的降级"是两回事，这正是"先实测后交付"的意义。
