package com.ai.kb.agent.loopself;

import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.NoSuchAlgorithmException;
import java.util.*;

public class StatePersistenceDemo {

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

    static class StateStore {
        private final Path dir;
        private final ObjectMapper mapper = JsonMapper.builder().build();

        StateStore(Path dir) throws Exception {
            this.dir = dir;
            Files.createDirectories(dir);
        }

        Path file(String sessionId) { return dir.resolve(sessionId + ".json"); }

        // 落盘：每一步后调用，形成 checkpoint
        void save(AgentState state) throws IOException {
            String json = mapper.writerWithDefaultPrettyPrinter().writeValueAsString(state);
            Files.writeString(file(state.sessionId), json, StandardCharsets.UTF_8);
        }

        // 加载：重启后从文件恢复；文件不存在返回 null
        AgentState load(String sessionId) throws IOException {
            Path f = file(sessionId);
            if (!Files.exists(f)) return null;
            return mapper.readValue(Files.readString(f, StandardCharsets.UTF_8), AgentState.class);
        }

        void clear(String sessionId) throws Exception { Files.deleteIfExists(file(sessionId)); }
    }

    static String argsHash(String argsJson) throws NoSuchAlgorithmException {   // 与 Day7 同款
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

    private static int extractDays(String args) {
        // 极简解析：从 {"employeeId":"E1001","days":3} 里抠 days 数字
        var m = java.util.regex.Pattern.compile("\"days\"\\s*:\\s*(\\d+)").matcher(args);
        return m.find() ? Integer.parseInt(m.group(1)) : 0;
    }

    // 固定的 4 步计划（真实场景由模型一步步产出，这里脚本化）
    record PlanStep(String tool, String args) {}
    static final List<PlanStep> PLAN = List.of(
            new PlanStep("submitLeaveRequest", "{\"employeeId\":\"E1001\",\"days\":3}"),  // 写
            new PlanStep("queryLeaveBalance",   "{\"employeeId\":\"E1001\"}"),
            new PlanStep("queryLeaveBalance",   "{\"employeeId\":\"E1002\"}"),
            new PlanStep("queryLeaveBalance",   "{\"employeeId\":\"E1003\"}")
    );

    static void run(AgentState state, StateStore store, int crashAtStep) throws IOException, NoSuchAlgorithmException {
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

}
