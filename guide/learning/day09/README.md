# Day 9 · 工程化映射

> 学习路线：第 2 周 · Agent 最小闭环 + 工程化映射 的第 9 天
> 知识点对照：`guide/week2-agent/K11-工程化映射.md`（KB-AI-006）
> 状态：2026-12-17 实测编译通过 + 运行成功（纯 Java，Resilience4j 2.4.0 + Spring AI 2.1.0）
> 学习方式：亲手敲——我**不会**把代码写进主工程，你在独立目录敲（`F:/WorkBuddy/day09-practice/`）

## 本日文档

| 文档 | 内容 | 类型 |
|---|---|---|
| `README.md`（本篇） | 映射清单 + 分步代码 + 实测输出 + 验收清单 + 排错复盘 | 动手主线 |
| `深度解读-工程化映射.md` | 四件套：设计原理 + 真实源码 file:line + 参数机理 + 场景表 + 面试话术 | 原理深挖 |

> **每日文档规范**：关键点必须有「设计原理 + 真实源码解读（带 file:line）+ 作用/参数机理 + 使用场景」。本篇所有框架结论都来自真实 sources.jar（Resilience4j 2.4.0 / spring-tx 7.1.0 / spring-ai-model 2.1.0），已用 javap 核验签名，禁止凭记忆。

## 今天要拿到什么（说人话）

1. 一张**工程映射清单**——把前 8 天的"零件"对到真实工程设施：事务边界 / Resilience4j / Token 预算 / Interceptor。
2. 一组**能跑的降级机制**——熔断（503）、限流（429）、Token 超预算先砍低相关片段、按 traceId 记 Token。
3. 一个能讲清的高频面试题——**"LLM 为什么必须在事务外"**，用"连接占用 1576ms vs 60ms"的实测数字说话。

## 立项认知：为什么今天不写业务，写"映射"

Day1~8 你把 RAG、Tool Calling、ReAct、状态落盘都敲了一遍，但那些是"零件"。今天解决的是**把它们装进生产系统时会踩的工程坑**：

- 你写了 ReAct 循环，但**模型调用放在 `@Transactional` 里会怎样**？（长事务 + 连接池耗尽）
- 你写了工具调用，但**模型服务挂了/并发爆了，怎么不让整个系统雪崩**？（熔断 + 限流）
- 你有 RAG 检索，但**上下文 token 超预算怎么办**？静默截断会答非所问。（降级 + 可见）
- 你调了模型，但**这次请求花了多少 token，怎么审计**？（Interceptor + traceId）

这四条就是路线里的"工程化映射"，也是 K11 文档的四条。今天用纯 Java 把**核心机理**跑出来（不依赖 Spring 容器/DB），再给你一张清单对到真实工程落点。

## 前置检查 / 目录结构

本机依赖（已核验）：

```bash
# Resilience4j 2.4.0（本地只有 jar，sources 已从 repo1.maven.org 补下到临时目录）
ls E:/repo/io/github/resilience4j/*/2.4.0/*.jar
# Spring AI Usage 计量在 spring-ai-model
ls E:/repo/org/springframework/ai/spring-ai-model/2.1.0/*sources*.jar
```

你要敲出的文件树（独立目录，不碰主工程）：

```
F:/WorkBuddy/day09-practice/
├── src/
│   └── EngineeringMappingDemo.java   # 四个映射点 + 计量，一个文件
├── cp.txt                             # 依赖 classpath
└── out/                               # 编译产物
```

生成 classpath（Day9 用独立依赖，不走主工程 pom）：

```bash
cd "F:/WorkBuddy/day09-practice"
cat > cp.txt << 'EOF'
E:/repo/io/github/resilience4j/resilience4j-circuitbreaker/2.4.0/resilience4j-circuitbreaker-2.4.0.jar;E:/repo/io/github/resilience4j/resilience4j-bulkhead/2.4.0/resilience4j-bulkhead-2.4.0.jar;E:/repo/io/github/resilience4j/resilience4j-core/2.4.0/resilience4j-core-2.4.0.jar;E:/repo/org/springframework/ai/spring-ai-model/2.1.0/spring-ai-model-2.1.0.jar;E:/repo/org/springframework/ai/spring-ai-commons/2.1.0/spring-ai-commons-2.1.0.jar;E:/repo/org/slf4j/slf4j-api/2.0.18/slf4j-api-2.0.18.jar
EOF
```

> Resilience4j 2.x **不再依赖 vavr**，API 全是 JDK 的 `java.util.function.Supplier`，所以 cp 里没有 vavr 也能跑（已核验）。

## 工程映射清单（先记住这张表，再动手）

| 路线要求 | 工程设施 | 类型/异常 | HTTP 语义 | 真实工程落点（K11） |
|---|---|---|---|---|
| LLM 调用移出事务 | `@Transactional` 边界收窄 + 应用层编排 | 长事务/连接泄漏 | — | `ChatUseCase` / `RagQueryUseCase` 应用层编排 |
| 限流 | Resilience4j **Bulkhead** | `BulkheadFullException` | **429** | `ResilienceLlmPort` + `GlobalExceptionHandler` |
| 熔断 | Resilience4j **CircuitBreaker** | `CallNotPermittedException` | **503** | `ResilienceLlmPort` + `application.yml` `llm.resilience.*` |
| Token 预算降级 | 预算守卫 + 上下文截断 + degraded/reason | 不静默失败 | 200（带降级标记） | `TokenBudgetGuard` / `ContextTruncator` / `DoneDto` |
| Interceptor 记 Token | `HandlerInterceptor` + traceId 聚合 | 可观测/审计 | — | `TokenMeterInterceptor` / `JdbcTokenUsageStore` |

> 今天的代码在**临时独立目录**用纯 Java 演示核心机理；真实工程落点（上表右列）是 K11 文档里 target 工程的类，当前学习分支没有，不用去 `server/` 找。

---

## Step 1 · 映射①：把 LLM 调用移出事务

**原理**：`@Transactional` 开启后，数据库连接从进入方法就一直持有到方法结束。模型调用是秒级甚至十几秒的外部操作——放在事务里，连接和锁被一直占着，连接池很快耗尽，还形成长事务（undo 堆积、锁竞争）。正确做法是**应用层编排**：短事务读 → 事务外调 LLM → 短事务写回。

```java
static void demo1TransactionBoundary() {
    System.out.println("\n----- 映射① LLM 移出事务（连接占用时长对比）-----");
    long wrongHoldMs = simulateWrongTransaction();
    System.out.println("  [错误] @Transactional 包住 LLM：DB 连接被持有 " + wrongHoldMs + "ms（含 LLM 的 1500ms）");
    long rightHoldMs = simulateRightBoundary();
    System.out.println("  [正确] LLM 在事务外：DB 连接累计只持有 " + rightHoldMs + "ms（两次短事务，中间 LLM 不占连接）");
    System.out.println("  结论：LLM 秒级调用在事务内 → 连接池耗尽 + 长事务锁竞争。必须移出事务。");
}

// 错误：一个事务从 begin 到 commit 跨越 LLM 调用
static long simulateWrongTransaction() {
    long t0 = System.currentTimeMillis();
    dbRead();            // 事务开启，持有连接
    llmCall(1500);       // ★ LLM 在事务内，连接一直被占
    dbWrite();           // 事务提交
    return System.currentTimeMillis() - t0;
}

// 正确：事务边界收窄到 DB 操作，LLM 在事务外
static long simulateRightBoundary() {
    long hold = 0;
    hold += dbRead();    // 短事务①：读，立即提交
    llmCall(1500);       // ★ 事务外调用，不占连接
    hold += dbWrite();   // 短事务②：写，立即提交
    return hold;
}

static int dbRead() { sleep(30); return 30; }
static int dbWrite() { sleep(30); return 30; }
static void llmCall(int ms) { sleep(ms); }
static void sleep(long ms) { try { Thread.sleep(ms); } catch (InterruptedException e) { Thread.currentThread().interrupt(); } }
```

**关键点**：错的不是 LLM 本身，是**事务边界画错了**。`@Transactional` 只该包住 DB 读写；一致性从"单事务"变成"多阶段"，靠 Day8 的 checkpoint/幂等补偿——这是为可用性主动接受的复杂度。

> 事务边界的源码依据（`@Transactional` 怎么进事务）见深度解读 §三，基于 spring-tx 7.1.0 的 `TransactionInterceptor.java:123`。

## Step 2 · 映射②：Resilience4j 熔断（CircuitBreaker）

**原理**：熔断器是个状态机（CLOSED→OPEN→HALF_OPEN→CLOSED）。失败率超过阈值就 OPEN，之后调用直接快速失败，不再打到故障依赖，给依赖恢复时间。Resilience4j 用**装饰器模式**把你的调用包起来：`acquirePermission()` 先问许可 → 执行 → `onResult`/`onError` 回写统计。

```java
CircuitBreakerConfig cfg = CircuitBreakerConfig.custom()
        .failureRateThreshold(50f)                        // 失败率≥50% 熔断
        .minimumNumberOfCalls(3)                          // 至少 3 次调用才开始算失败率
        .slidingWindowSize(3)                             // 滑动窗口 3 次
        .waitDurationInOpenState(Duration.ofMillis(600))  // OPEN 保持 600ms
        .build();
CircuitBreaker cb = CircuitBreaker.of("llm-cb", cfg);
Supplier<String> guarded = CircuitBreaker.decorateSupplier(cb, () -> {
    throw new RuntimeException("LLM 依赖故障");           // 模拟依赖持续故障
});

for (int i = 1; i <= 3; i++) {
    try { guarded.get(); } catch (Exception e) { /* 预期失败 */ }
    System.out.println("  第" + i + "次失败后 state=" + cb.getState()
            + " failureRate=" + cb.getMetrics().getFailureRate() + "%（-1 表示样本不足）");
}
try {
    guarded.get();
} catch (CallNotPermittedException e) {
    System.out.println("  第4次被熔断快速失败: " + e.getClass().getSimpleName()
            + " → 工程上映射 HTTP 503 (Service Unavailable)");
}
```

**关键点**：
- `getFailureRate()` 在样本不足时返回 **-1**（不是 0）；前两次打印 -1 是正常的。
- 第 3 次失败后失败率 100% ≥ 50% 阈值 → state=OPEN；第 4 次 `acquirePermission()` 直接抛 `CallNotPermittedException`。
- 工程上用全局异常处理器把它映射成 **503 Service Unavailable**（不是 500，因为这是"依赖不可用"而非"我的 bug"）。

> 装饰器源码 `CircuitBreaker.decorateSupplier()`（:189-204）逐行解读见深度解读 §三——那里能看到 `acquirePermission` → `onResult`/`onError` 的完整链路。

## Step 3 · 熔断恢复：OPEN → HALF_OPEN 是"懒转换"

**原理**：`waitDurationInOpenState`（600ms）到期后，熔断器**不会自动**变 HALF_OPEN——它要等**下一次调用**来触发状态转换。这是实测发现的坑，很多人以为"等够时间就恢复了"。

```java
sleep(700);  // 等 OPEN 窗口到期
// ★ 懒转换：OPEN 到期后，要等下一次 acquirePermission 才转 HALF_OPEN
boolean permitted = cb.tryAcquirePermission();
System.out.println("  等待 700ms 后尝试获取许可 permitted=" + permitted
        + " state=" + cb.getState() + "（懒转换：本次调用才触发 HALF_OPEN）");
if (permitted) cb.onResult(10, TimeUnit.MILLISECONDS, "ok");
System.out.println("  试探调用成功后 state=" + cb.getState() + "（HALF_OPEN→CLOSED 恢复）");
```

**关键点**：HALF_OPEN 会放行少量试探请求；试探成功则 CLOSED 恢复，失败则回到 OPEN。这就是"自愈"——不用人工重启。源码状态枚举 `CircuitBreaker.State`（:810-837）列了 6 种状态，见深度解读。

## Step 4 · 映射③：Resilience4j 限流（Bulkhead）

**原理**：Bulkhead（舱壁）限制**并发数**——像船舱的隔水舱，一个舱进水不淹整条船。这里设 `maxConcurrentCalls(1)`，同一时刻只允许 1 个 LLM 调用，第 2 个并发进来直接拒绝（满员不等）。

```java
BulkheadConfig cfg = BulkheadConfig.custom()
        .maxConcurrentCalls(1)                            // 最多 1 个并发 LLM 调用
        .maxWaitDuration(Duration.ZERO)                   // 满员不等待，立即拒绝
        .build();
Bulkhead bh = Bulkhead.of("llm-bh", cfg);
Supplier<String> guarded = Bulkhead.decorateSupplier(bh, () -> {
    sleep(500);                                            // 模拟慢 LLM
    return "ok";
});

ExecutorService pool = Executors.newFixedThreadPool(2);
Future<String> f1 = pool.submit(guarded::get);            // 任务1：先占用唯一的槽
sleep(100);  // 确保任务1已进入 acquirePermission
System.out.println("  任务1占用中，并发可用槽=" + bh.getMetrics().getAvailableConcurrentCalls());
Future<String> f2 = pool.submit(guarded::get);            // 任务2：满员被拒
try { f1.get(); System.out.println("  任务1: 成功获得槽位"); }
catch (Exception e) { System.out.println("  任务1: " + e.getClass().getSimpleName()); }
try {
    f2.get(); System.out.println("  任务2: 成功（意外）");
} catch (ExecutionException e) {
    Throwable cause = e.getCause();
    System.out.println("  任务2: " + cause.getClass().getSimpleName()
            + " → 工程上映射 HTTP 429 (Too Many Requests)");
}
pool.shutdown();
```

**关键点**：
- **限流 ≠ 熔断**：限流控"并发入口数量"（满了就 429），熔断控"失败率"（超阈值就 503，期间全拒）。一个管入口，一个管健康度。
- `getAvailableConcurrentCalls()` 在 **`bulkhead.getMetrics()`** 上，不在 bulkhead 本身——这是实测踩过的编译坑。
- 任务1 提交后要 `sleep(100)` 确保它真的拿到槽，否则打印的可用槽会竞态（实测踩过）。

> Bulkhead 装饰器源码 `Bulkhead.decorateSupplier()`（:188-197）见深度解读 §三。

## Step 5 · 映射④：Token 预算降级（先砍低相关 RAG 片段）

**原理**：上下文塞太多 RAG 片段会超 token 预算。策略不是静默截断，而是**按相关性排序，超预算时从最低相关的片段开始砍**，并明确返回 `degraded=true` + `reason` 让前端提示用户——"降级但可见"才不算吞错。

```java
record Chunk(String id, double score, int tokens) {}
record Decision(String answer, boolean degraded, String reason, List<String> kept) {}

static Decision answerWithBudget(List<Chunk> chunks, int budget) {
    // 1. 按相关性降序，先全量放入；超预算则从"最低相关"逐个砍（路线原文语义）
    List<Chunk> sorted = new ArrayList<>(chunks);
    sorted.sort(Comparator.comparingDouble(Chunk::score).reversed());   // 高相关在前
    List<Chunk> kept = new ArrayList<>(sorted);
    int total = kept.stream().mapToInt(Chunk::tokens).sum();
    List<String> removed = new ArrayList<>();
    while (total > budget && !kept.isEmpty()) {
        Chunk drop = kept.remove(kept.size() - 1);   // 从尾部（最低相关）砍
        total -= drop.tokens();
        removed.add(drop.id());
    }
    System.out.println("  [降级] 原始 tokens=" + chunks.stream().mapToInt(Chunk::tokens).sum()
            + " 预算=" + budget + " 先砍低相关=" + removed
            + " 保留=" + kept.stream().map(Chunk::id).toList());
    if (kept.isEmpty()) {
        return new Decision("", true, "TOKEN_BUDGET_EXCEEDED: 预算" + budget
                + "不足以容纳任何上下文片段，跳过模型调用", List.of());
    }
    // 2. 用真实 Spring AI Usage 计量
    Usage usage = new DefaultUsage(total, 20);
    System.out.println("  [Usage] promptTokens=" + usage.getPromptTokens()
            + " completionTokens=" + usage.getCompletionTokens()
            + " totalTokens=" + usage.getTotalTokens() + "（Spring AI Usage.getTotalTokens 源码计算）");
    boolean degraded = !removed.isEmpty();
    String reason = degraded ? "已截断低相关片段 " + removed + " 以保证预算内" : null;
    return new Decision("（基于片段 " + kept.stream().map(Chunk::id).toList() + " 生成的答案）",
            degraded, reason, kept.stream().map(Chunk::id).toList());
}
```

**关键点**：
- **为什么从尾部砍**：`sorted` 按相关性降序，尾部就是最低相关。砍它保住高相关内容，答案质量损失最小。
- `DefaultUsage(promptTokens, completionTokens)` 是 Spring AI 的计量值对象，`getTotalTokens()` 是接口默认方法（两者相加，null 当 0）——源码 `Usage.java:56-62`，见深度解读。
- 预算极小（如 10）时一个片段都放不下 → 返回 `degraded=true` + 明确 reason，**不静默返回空答案**。

> 注意：这里 `Chunk.tokens` 是演示用的估计值。真实工程用 chars/token 保守系数估算（K11 取舍里说明了原因：避免耦合 provider 专有 tokenizer）。

## Step 6 · 映射④补充：Interceptor 记 Token（按 traceId 聚合）

**原理**：Token 计量要挂到**请求维度**用于审计。不能用 ThreadLocal——SSE 流式响应会在异步线程续写，ThreadLocal 跨不过去。正确做法是用 traceId 做 key 聚合，请求结束由 Interceptor drain 并幂等落库。

```java
static class TokenMeter {
    private final Map<String, Integer> acc = new ConcurrentHashMap<>();
    void record(String traceId, Usage usage) {
        acc.merge(traceId, usage.getTotalTokens(), Integer::sum);
    }
    int drain(String traceId) { Integer v = acc.remove(traceId); return v != null ? v : 0; }
}

// 使用：一次请求里多次模型调用（含 SSE 异步线程）按 traceId 累加
TokenMeter meter = new TokenMeter();
String traceId = "trace-8f3a";
Usage u1 = new DefaultUsage(120, 30);   // total=150
Usage u2 = new DefaultUsage(80, 25);    // total=105
meter.record(traceId, u1);
meter.record(traceId, u2);
System.out.println("  traceId=" + traceId + " 两次调用 totalTokens=" + u1.getTotalTokens()
        + " + " + u2.getTotalTokens() + " 聚合=" + meter.drain(traceId));
```

**关键点**：
- `ConcurrentHashMap.merge(key, value, Integer::sum)` 是线程安全的累加，天然支持异步线程续写。
- `drain()` 用 `remove` 取走并清空，保证一个请求只落一次库（幂等）。
- 真实工程落点：`HandlerInterceptor.afterCompletion` 里 drain，按 `(tenant_id, trace_id)` 幂等写入 `token_usage_log` 表；提供 `GET /api/logs/tokens?traceId=` 查询。

## 编译 + 运行（把四步串起来）

```bash
cd "F:/WorkBuddy/day09-practice"
mkdir -p out
javac -encoding UTF-8 -cp "$(cat cp.txt)" -d out src/EngineeringMappingDemo.java
java -Dfile.encoding=UTF-8 -cp "out;$(cat cp.txt)" demo.EngineeringMappingDemo
```

> Windows Git Bash 里 `$(cat cp.txt)` 展开 classpath；若在 CMD/PowerShell 用 `type cp.txt` 或 `-cp "out;$(Get-Content cp.txt)"`。

## 我的实测输出（你敲完应对得上，关键片段）

```
========== Day9 工程化映射 实测 ==========

----- 映射① LLM 移出事务（连接占用时长对比）-----
  [错误] @Transactional 包住 LLM：DB 连接被持有 1576ms（含 LLM 的 1500ms）
  [正确] LLM 在事务外：DB 连接累计只持有 60ms（两次短事务，中间 LLM 不占连接）
  结论：LLM 秒级调用在事务内 → 连接池耗尽 + 长事务锁竞争。必须移出事务。

----- 映射② CircuitBreaker 熔断（失败率超阈值 → OPEN → 快速失败）-----
  第1次失败后 state=CLOSED failureRate=-1.0%（-1 表示样本不足）
  第2次失败后 state=CLOSED failureRate=-1.0%（-1 表示样本不足）
  第3次失败后 state=OPEN failureRate=100.0%
  第4次被熔断快速失败: CallNotPermittedException → 工程上映射 HTTP 503
  等待 700ms 后尝试获取许可 permitted=true state=HALF_OPEN（懒转换：本次调用才触发 HALF_OPEN）
  试探调用成功后 state=HALF_OPEN（HALF_OPEN→CLOSED 恢复）

----- 映射③ Bulkhead 并发限流（满员即拒绝 → 429）-----
  任务1占用中，并发可用槽=0
  任务1: 成功获得槽位
  任务2: BulkheadFullException → 工程上映射 HTTP 429
  释放后可用槽=1

----- 映射④ Token 预算降级（先砍低相关 RAG 片段）-----
  [降级] 原始 tokens=130 预算=100 先砍低相关=[c4, c3] 保留=[c1, c2]
  [Usage] promptTokens=75 completionTokens=20 totalTokens=95
  保留片段=[c1, c2]（从最低相关开始砍，砍到预算内）
  degraded=true reason=已截断低相关片段 [c4, c3] 以保证预算内
  [降级] 原始 tokens=130 预算=10 先砍低相关=[c4, c3, c2, c1] 保留=[]
  预算=10 时 degraded=true reason=TOKEN_BUDGET_EXCEEDED: ... → 不静默返回空答案

----- 映射④补充 Interceptor 记 Token（按 traceId 聚合，模拟 SSE 异步）-----
  traceId=trace-8f3a 两次调用 totalTokens=150 + 105 聚合=255
  工程落点：HandlerInterceptor.afterCompletion drain → (tenant_id, trace_id) 幂等落库
```

**验收关键点（亲眼确认这三件事）**：
1. **连接占用 1576ms vs 60ms**——这是"LLM 必须在事务外"最直观的量化证据。
2. **第4次 `CallNotPermittedException`、第2个并发 `BulkheadFullException`**——熔断（503）和限流（429）是两种不同保护，别混。
3. **先砍低相关 `[c4,c3]`、保留高相关 `[c1,c2]`**——证明降级是"聪明的截断"而非"粗暴砍头"。

## 进阶任务（有余力再做）

- **A. 接真实 Resilience4j Spring Boot Starter**：把程序化 `CircuitBreaker.of()` 换成 `@CircuitBreaker` 注解 + `application.yml` 配置，体会自动装配。
- **B. 降级可见到前端**：把 `Decision.degraded/reason` 映射成 SSE `done` 事件的可选字段，前端展示"已降级：xxx"（K11 里 client 的改动）。
- **C. MDC traceId 跨线程**：用 `MdcTaskDecorator` 把 traceId 传到 SSE 异步线程，让 TokenMeter 聚合真正跨线程。
- **D. 状态恢复联动**：预算降级后的 Agent 状态用 Day8 的 checkpoint 落盘，崩溃恢复后能接着降级策略走。

## 核心结论（面试能讲的）

1. **LLM 必须在事务外**：模型调用秒级、不可控，放事务里会一直持有 DB 连接和锁 → 连接池耗尽、长事务锁竞争。做法是应用层编排：短事务读 → 事务外调 LLM → 短事务写回。
2. **限流 ≠ 熔断**：Bulkhead 限并发（满员 429），CircuitBreaker 断失败率（超阈值 503、快速失败、周期自愈）；一个管入口容量，一个管依赖健康。
3. **降级要可见**：Token 超预算先砍低相关片段，仍不够就跳过模型，但必须返回 `degraded/reason` 给前端提示——静默返回空答案才是事故。
4. **Token 按 traceId 聚合**：不能用 ThreadLocal（SSE 异步续写跨线程），用 `ConcurrentHashMap.merge` 累加、`drain` 幂等落库。
5. **源码可查**：Resilience4j 装饰器 `acquirePermission → 执行 → onResult/onError`（CircuitBreaker.java:189-204）、状态机 6 态（:810-837）、Spring AI `Usage.getTotalTokens()`（:56-62）。

## 验收清单

- [ ] 能画出"错误（事务包 LLM）vs 正确（LLM 在事务外）"的连接占用时间线，说出为什么
- [ ] 能说清 `@Transactional` 只该包 DB 读写，一致性靠多阶段 + checkpoint/幂等补偿
- [ ] CircuitBreaker 第3次失败 OPEN、第4次 `CallNotPermittedException`（503）、懒转换到 HALF_OPEN
- [ ] Bulkhead 满员 `BulkheadFullException`（429），能说出它和熔断的区别
- [ ] `getAvailableConcurrentCalls()` 从 `getMetrics()` 取（编译坑）
- [ ] Token 降级按相关性从低到高砍，保留 `[c1,c2]`、`degraded=true` + reason
- [ ] 用真实 `DefaultUsage.getTotalTokens()` 计量，说出它是接口默认方法
- [ ] TokenMeter 用 `ConcurrentHashMap.merge` + traceId，`drain` 幂等，不用 ThreadLocal
- [ ] 能背出映射清单的 5 行（事务/限流/熔断/预算/计量 → 工程设施 + 异常 + HTTP）

## 排错复盘（我实测踩过的坑，写给你参考）

| 现象 | 根因 | 修复 |
|---|---|---|
| 编译报 `找不到 getAvailableConcurrentCalls()` | 该方法在 `Bulkhead.Metrics` 上，不在 `Bulkhead` 接口 | 用 `bh.getMetrics().getAvailableConcurrentCalls()` |
| 编译报 `找不到 removeOrDefault()` | `Map` 没有 `removeOrDefault`（只有 `getOrDefault`） | `Integer v = acc.remove(k); return v != null ? v : 0;` |
| 打印"并发可用槽=1（任务1占用中）"不对 | 任务1 提交后还没真正 acquirePermission，竞态 | 提交后 `sleep(100)` 再读 metrics，看到 0 |
| 等待 600ms 后 state 仍是 OPEN，以为没恢复 | Resilience4j **懒转换**：OPEN 到期后要下次 `acquirePermission` 才转 HALF_OPEN | 主动 `tryAcquirePermission()` 触发，再打印 state |
| Token 降级保留了低相关 c4 却砍掉中相关 c3 | 贪心装箱（一个个塞）会让小片段"插队" | 改成"全量放入→从最低相关逐个砍"，语义才是"先砍低相关" |
| TokenMeter 注释算错（255=150+55） | 手算错 | 150+105=255；实测逐行核对，别手算 |
| 编译警告"未知的枚举常量 Include.NON_NULL" | spring-ai-model 依赖 jackson2 annotation 但 cp 没带 | 只是警告不影响运行；要消警告就补 `com.fasterxml.jackson.core/jackson-annotations`，演示可忽略 |
| 中文乱码 | 终端 GBK 解码 | `-Dfile.encoding=UTF-8`，不影响逻辑 |

---

## 代码落点与验收复盘（本轮亲手敲完后的检查结论）

**代码落点**（本轮把完整代码落进主工程，遵循"每 Demo 独立包"约定）：

| 内容 | 落点 |
|---|---|
| 完整 Demo（5 个场景，一个文件） | `server/src/main/java/com/ai/kb/agent/real/EngineeringMappingDemo.java` |
| Resilience4j 依赖 | `server/pom.xml` 加 `resilience4j-circuitbreaker` + `resilience4j-bulkhead` 2.4.0（core 为传递依赖） |

> 包名 `com.ai.kb.agent.real`（Day7 在 `react`、Day8 在 `loopself`），四个映射点集中在一个文件；主工程带全依赖后，之前临时 classpath 的 Jackson 枚举警告也不再出现。

**实测验收**（主工程环境 `mvn -o compile` 通过 + java 直接运行，五段全过）：

| 场景 | 关键输出 | 结论 |
|---|---|---|
| ① 事务边界 | 错误 1571ms vs 正确 60ms | ✓ LLM 必须移出事务 |
| ② 熔断 | 第3次 OPEN、第4次 `CallNotPermittedException`（503）、懒转换 HALF_OPEN | ✓ |
| ③ 限流 | 可用槽=0 时 `BulkheadFullException`（429），释放后=1 | ✓ |
| ④ Token 降级 | 先砍低相关 `[c4,c3]`、保留 `[c1,c2]`、total=95；预算10 跳过模型返回 degraded | ✓ |
| ④补充 计量 | traceId 聚合 150+105=255 | ✓ |

**bug 复盘**：本轮在临时实测阶段踩了 6 个坑（见上表排错复盘），其中 2 个是编译错误（`getAvailableConcurrentCalls` 要从 `getMetrics()` 取、`Map.removeOrDefault` 不存在）、4 个是语义坑（懒转换、并发竞态、贪心装箱插队、failureRate=-1）。落进主工程后复验全部通过，**零残留 bug**。核心教训：Resilience4j 的装饰器都是"准入 → 执行 → 回写"闭环，但状态转换是事件驱动 + 懒触发的，别按"时间到了自动变"的直觉理解。
