package com.ai.kb.agent.real;

import io.github.resilience4j.bulkhead.Bulkhead;
import io.github.resilience4j.bulkhead.BulkheadConfig;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import org.springframework.ai.chat.metadata.DefaultUsage;
import org.springframework.ai.chat.metadata.Usage;

import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Supplier;

/**
 * Day9 · 工程化映射四大机制的可运行演示
 * 四个映射点：① LLM 移出事务 ② 限流熔断 ③ Token 预算降级 ④ Interceptor 记 Token
 *
 * 依赖：Resilience4j 2.4.0（circuitbreaker + bulkhead）、Spring AI 2.1.0（Usage 计量）
 */
public class EngineeringMappingDemo {

    public static void main(String[] args) throws Exception {
        System.out.println("========== Day9 工程化映射 实测 ==========");
        demo1TransactionBoundary();
        demo2CircuitBreaker();
        demo3Bulkhead();
        demo4TokenBudget();
        demo5UsageMetering();
        System.out.println("\n========== 全部场景结束 ==========");
    }

    // ============ 映射①：LLM 调用移出事务 ============
    // 原理：@Transactional 只包 DB 读写；LLM 是秒级外部调用，放事务里会一直持有 DB 连接/锁。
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

    // ============ 映射②：CircuitBreaker 熔断 ============
    static void demo2CircuitBreaker() {
        System.out.println("\n----- 映射② CircuitBreaker 熔断（失败率超阈值 → OPEN → 快速失败）-----");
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
        sleep(700);  // 等 OPEN 窗口到期
        // ★ Resilience4j 懒转换：OPEN 到期后，要等下一次 acquirePermission 才转 HALF_OPEN
        boolean permitted = cb.tryAcquirePermission();
        System.out.println("  等待 700ms 后尝试获取许可 permitted=" + permitted
                + " state=" + cb.getState() + "（懒转换：本次调用才触发 HALF_OPEN）");
        if (permitted) cb.onResult(10, TimeUnit.MILLISECONDS, "ok");
        System.out.println("  试探调用成功后 state=" + cb.getState() + "（HALF_OPEN→CLOSED 恢复）");
    }

    // ============ 映射③：Bulkhead 限流 ============
    static void demo3Bulkhead() throws Exception {
        System.out.println("\n----- 映射③ Bulkhead 并发限流（满员即拒绝 → 429）-----");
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
        System.out.println("  释放后可用槽=" + bh.getMetrics().getAvailableConcurrentCalls());
    }

    // ============ 映射④：Token 预算降级（先砍低相关 RAG 片段）============
    record Chunk(String id, double score, int tokens) {}
    record Decision(String answer, boolean degraded, String reason, List<String> kept) {}

    static void demo4TokenBudget() {
        System.out.println("\n----- 映射④ Token 预算降级（先砍低相关 RAG 片段）-----");
        int budget = 100;
        List<Chunk> chunks = List.of(
                new Chunk("c1", 0.92, 40),   // 高相关
                new Chunk("c2", 0.75, 35),   // 中相关
                new Chunk("c3", 0.41, 30),   // 低相关
                new Chunk("c4", 0.20, 25)    // 更低相关
        );

        Decision d = answerWithBudget(chunks, budget);
        System.out.println("  保留片段=" + d.kept() + "（从最低相关开始砍，砍到预算内）");
        System.out.println("  degraded=" + d.degraded() + " reason=" + d.reason());
        System.out.println("  answer=" + d.answer());

        Decision d2 = answerWithBudget(chunks, 10);
        System.out.println("  预算=10 时 degraded=" + d2.degraded()
                + " reason=" + d2.reason() + " → 不静默返回空答案");
    }

    static Decision answerWithBudget(List<Chunk> chunks, int budget) {
        // 按相关性降序，先全量放入；超预算则从"最低相关"逐个砍（路线原文语义）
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
        // 用真实 Spring AI Usage 计量（保留片段的 prompt token）
        Usage usage = new DefaultUsage(total, 20);
        System.out.println("  [Usage] promptTokens=" + usage.getPromptTokens()
                + " completionTokens=" + usage.getCompletionTokens()
                + " totalTokens=" + usage.getTotalTokens() + "（Spring AI Usage.getTotalTokens 源码计算）");
        boolean degraded = !removed.isEmpty();
        String reason = degraded ? "已截断低相关片段 " + removed + " 以保证预算内" : null;
        return new Decision("（基于片段 " + kept.stream().map(Chunk::id).toList() + " 生成的答案）",
                degraded, reason, kept.stream().map(Chunk::id).toList());
    }

    // ============ 映射④补充：Interceptor 记 Token ============
    static void demo5UsageMetering() {
        System.out.println("\n----- 映射④补充 Interceptor 记 Token（按 traceId 聚合，模拟 SSE 异步）-----");
        TokenMeter meter = new TokenMeter();
        String traceId = "trace-8f3a";
        Usage u1 = new DefaultUsage(120, 30);   // total=150
        Usage u2 = new DefaultUsage(80, 25);    // total=105
        meter.record(traceId, u1);
        meter.record(traceId, u2);
        System.out.println("  traceId=" + traceId + " 两次调用 totalTokens=" + u1.getTotalTokens()
                + " + " + u2.getTotalTokens() + " 聚合=" + meter.drain(traceId));
        System.out.println("  工程落点：HandlerInterceptor.afterCompletion drain → (tenant_id, trace_id) 幂等落库");
    }

    static class TokenMeter {
        private final Map<String, Integer> acc = new ConcurrentHashMap<>();
        void record(String traceId, Usage usage) {
            acc.merge(traceId, usage.getTotalTokens(), Integer::sum);
        }
        int drain(String traceId) { Integer v = acc.remove(traceId); return v != null ? v : 0; }
    }
}
