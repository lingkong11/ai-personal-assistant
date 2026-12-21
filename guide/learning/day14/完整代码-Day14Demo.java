package com.ai.kb.agent.demo;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.stream.Stream;

/**
 * Day14 · 三演示编排器（纯 RAG 问答 / Agent 工具任务 / 失败降级场景）。
 *
 * <p>路线第 3 周 Day14 任务：准备 3 个演示，验收标准是「失败场景演示比成功场景
 * 更能体现工程能力；每个技术点能对应到具体模块」。本类把三演示从 bash+curl
 * 固化为纯 Java 编排：同包直接调用 {@link DemoServer} 的真实方法（ask/apply/
 * state/recover 均为包级可见 static），零 HTTP、零 Spring 依赖、可复现。</p>
 *
 * <p>演示顺序：① 成功基线 → ② 写操作 → ③ 失败降级压轴。先证明能跑，再证明
 * 跑得稳，最后证明出问题也不崩——这是叙事节奏，不是技术偏好。</p>
 *
 * <p>复用真实代码落点（file:line 来自当前仓库）：
 * <ul>
 *   <li>权限预过滤 DemoServer.java:89-93（tenant + PUBLIC 双过滤）</li>
 *   <li>空结果兜底 DemoServer.java:100-103（RETRIEVAL_EMPTY）</li>
 *   <li>Token 降级 DemoServer.java:106-122（按 score 降序、尾部砍、超限跳过）</li>
 *   <li>强校验 DemoServer.java:136-140（days 1~20 → VALIDATION_FAILED）</li>
 *   <li>幂等落盘 DemoServer.java:144-167（tool#argsHash → completedCalls）</li>
 *   <li>崩溃恢复 DemoServer.java:180-197（跳过已完成调用，余额 12 不是 9）</li>
 * </ul>
 *
 * <p>运行：
 * <pre>
 *   mvn -o compile
 *   java -Dfile.encoding=UTF-8 -cp "target/classes;$(cat cp.txt)" com.ai.kb.agent.demo.Day14Demo
 * </pre>
 */
public class Day14Demo {

    static int step = 0;

    static void n(String title) {
        step++;
        System.out.println();
        System.out.println("----- 步骤 " + step + "：" + title + " -----");
    }

    public static void main(String[] args) throws Exception {
        reset();
        demo1Rag();       // ① 成功基线
        demo2Agent();     // ② 写操作 + 幂等
        demo3Failure();   // ③ 压轴失败降级
        printMapping();   // 技术点 → 模块映射矩阵
    }

    /** 可复现性：清落盘 json + 进程内余额复位到 15（对应深度解读第 4 节）。 */
    static void reset() throws Exception {
        Path dir = DemoServer.STATE_DIR;
        Files.createDirectories(dir);
        try (Stream<Path> s = Files.list(dir)) {
            for (Path p : s.toList())
                if (p.toString().endsWith(".json")) Files.deleteIfExists(p);
        }
        DemoServer.BALANCE.put("E1001", 15);
        System.out.println("===== 状态已重置：余额 E1001=15，落盘清空（保证每次从同一状态演示）=====");
    }

    // ============ 演示 1 · 纯 RAG 问答 ============
    static void demo1Rag() {
        step = 0;
        System.out.println("\n========== 演示 1 · 纯 RAG 问答（权限过滤 → 检索 → 空结果兜底）==========");

        n("制度问答：住宿费能报多少（命中）");
        System.out.print(DemoServer.ask("住宿费报多少", "t1", 100));
        System.out.println("【讲解】tenant=t1 可见 3 篇 PUBLIC，命中 c-hotel，degraded=false。成功基线。");

        n("越权问题：总监薪资（t1 租户问薪资）");
        System.out.print(DemoServer.ask("薪资", "t1", 100));
        System.out.println("【讲解】薪资文档 t2/HR_ONLY 被 tenant+PUBLIC 双过滤挡在检索池外 → RETRIEVAL_EMPTY 拒答。★ Day4 底线：宁可说没找到，也不泄露。");

        n("知识库没有的问题：食堂几点开饭");
        System.out.print(DemoServer.ask("食堂几点开饭", "t1", 100));
        System.out.println("【讲解】无命中 → 跳过 LLM → 拒绝幻觉。省 token + 不编造。");

        System.out.println("==== 总结：读链路三道闸 = 权限预过滤(D4) → 检索(D5) → 空结果拒幻觉(D10) ====");
    }

    // ============ 演示 2 · Agent 工具任务 ============
    static void demo2Agent() {
        step = 0;
        System.out.println("\n========== 演示 2 · Agent 工具任务（强校验 → 幂等落盘 → 崩溃恢复）==========");

        n("提交申请：请假 3 天（15 → 12）");
        System.out.print(DemoServer.apply("demo-s1", 3));
        System.out.println("【讲解】强校验(1~20 通过) → 扣余额 → 落盘 checkpoint。对应 Day6/Day8。");

        n("重复提交：同 session 同参数（网络重试模拟）");
        System.out.print(DemoServer.apply("demo-s1", 3));
        System.out.println("【讲解】幂等键 tool#argsHash 命中 → IDEMPOTENT_SKIP，余额仍 12。");

        n("查看落盘状态");
        System.out.println(DemoServer.state("demo-s1"));
        System.out.println("【讲解】completedCalls(幂等键) + currentStep + intermediateResults + status = Day8 落盘。");

        n("崩溃恢复续跑（余额应仍 12，不是 9）");
        System.out.print(DemoServer.recover("demo-s1"));
        System.out.println("【讲解】★ 跳过 1 个已完成调用，余额 12 而非 9。没幂等就会再扣一次变 9。硬证据。");

        n("强校验拦截：请假 100 天");
        System.out.print(DemoServer.apply("demo-s2", 100));
        System.out.println("【讲解】超 1~20 → VALIDATION_FAILED，未落库、余额零影响。框架挡不住业务值(Day6)。");

        System.out.println("==== 总结：写链路四道闸 = 强校验(D6) → 幂等落盘(D8) → 恢复跳过(D8) → 审批(D12) ====");
    }

    // ============ 演示 3 · 失败降级（压轴）============
    static void demo3Failure() {
        step = 0;
        System.out.println("\n========== 演示 3 · 失败降级场景（压轴：失败比成功更体现工程能力）==========");

        n("降级1：预算充足（degraded=false）");
        System.out.print(DemoServer.ask("住宿费报多少", "t1", 100));
        System.out.println("【讲解】40 tokens < 100，全保留，degraded=false。基线。");

        n("降级2：砍低相关保高相关（仍有答案）");
        System.out.print(DemoServer.ask("住宿费 年假 餐补", "t1", 60));
        System.out.println("【讲解】105 tokens > 60：按相关性降序从低到高砍。砍 c-meal/c-leave 保 c-hotel，degraded=true 仍有答案。");

        n("降级3：放不下任何片段（跳过模型）");
        System.out.print(DemoServer.ask("住宿费", "t1", 20));
        System.out.println("【讲解】20 < 单片 40 → TOKEN_BUDGET_EXCEEDED，跳过模型。★ 绝不静默返回空，明确 degraded+reason。");

        n("兜底：检索为空（拒绝幻觉）");
        System.out.print(DemoServer.ask("totally_unknown_xyz", "t1", 100));
        System.out.println("【讲解】无命中 → RETRIEVAL_EMPTY 拒答。对应 Day10 检索为空场景。");

        n("兜底：越权（双过滤）");
        System.out.print(DemoServer.ask("薪资", "t1", 100));
        System.out.println("【讲解】敏感文档被双过滤挡住 → RETRIEVAL_EMPTY。安全底线验证。");

        System.out.println("==== 总结：降级三级 = 全量 → 砍低相关 → 跳过模型；每级 degraded 可观测，绝不静默 ====");
    }

    // ============ 技术点 → 模块映射矩阵（每个技术点指到具体代码行）============
    static void printMapping() {
        System.out.println("\n========== 技术点 → 模块映射矩阵（面试指着代码讲）==========");
        String[][] rows = {
                {"技术点", "哪天", "触发演示", "真实代码落点", "一眼看到的现象"},
                {"权限预过滤", "Day4", "①③ 薪资", "DemoServer.java:89-93", "可见 3 篇 → RETRIEVAL_EMPTY"},
                {"混合检索", "Day5", "① 住宿费", "DemoServer.java:95-96", "命中 c-hotel"},
                {"空结果拒幻觉", "Day10", "①③ 未知词", "DemoServer.java:100-103", "degraded=true + 拒答"},
                {"Token 预算降级", "Day9", "③ 三档 budget", "DemoServer.java:106-122", "砍低相关=[c-meal,c-leave]"},
                {"强校验", "Day6", "② days=100", "DemoServer.java:136-140", "VALIDATION_FAILED 未落库"},
                {"幂等落盘", "Day8", "② 重复提交", "DemoServer.java:144-167", "余额仍 12"},
                {"状态恢复", "Day8", "② /recover", "DemoServer.java:180-197", "余额 12 不是 9"},
                {"端到端编排", "Day11", "贯穿三演示", "EndToEndDemo.java:30", "一个 handle() 分流读/写"},
                {"HITL 审批边界", "Day12", "② 讲解提及", "HitlDemo.java:42,80", "无决策整批暂停"},
        };
        for (String[] row : rows)
            System.out.printf("%-14s %-8s %-14s %-26s %s%n", row[0], row[1], row[2], row[3], row[4]);

        System.out.println("\n==== 验收三锚点：① 恢复后余额 12 不是 9  ② 砍低相关=[c-meal,c-leave] 保 c-hotel  ③ 越权薪资→RETRIEVAL_EMPTY ====");
        System.out.println("==== 失败收敛统一契约 Decision(answer, degraded, reason)：失败不可怕，静默失败才可怕 ====");
    }
}
