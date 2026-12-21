package com.ai.kb.agent.demo;

import org.springframework.ai.rag.postretrieval.document.DecisionDocumentFilter;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class EndToEndDemo {

    // ① 统一契约：比 Day10 多一个 route 字段
    record Decision(String answer, boolean degraded, String reason, String route) {}

    // ② 意图枚举
    enum Intent { RAG_QUERY, WRITE_ACTION }

    // ★ 第3步新增：模拟知识库，带 tenant + doc_type 权限标签
    record Policy(String id, String tenant, String docType, String question, String answer) {}
    static final List<Policy> KB = List.of(
            new Policy("p1", "t1", "PUBLIC",  "住宿费", "一线城市出差住宿费上限 800 元/晚，需提供发票。"),
            new Policy("p2", "t1", "PUBLIC",  "年假天数", "入职满一年享 15 天年假，按自然年计算。"),
            new Policy("p3", "t2", "HR_ONLY", "薪资",  "（敏感）t2 租户薪资表：总监级月薪 80000。")
    );

    static final Map<String, Integer> BALANCE = new HashMap<>(Map.of("E1001", 15, "E1002", 8));
    static final Map<String, Set<String>> SESSION_CALLS = new HashMap<>();

    public static void main(String[] args) {
        System.out.println("========== Day11 端到端主链路 实测 ==========");
        Orchestrator orch = new Orchestrator();

        System.out.println("\n--- 1 制度问答（读链路命中）---");
        System.out.println("  " + orch.handle("一线城市出差住宿费能报多少？", "t1", "s1"));

        System.out.println("\n--- 2 提交申请（写链路成功）---");
        System.out.println("  " + orch.handle("帮我提交3天年假申请，原因是休息", "t1", "s2"));
        System.out.println("  余额 E1001=" + BALANCE.get("E1001") + "（应 12）");

        System.out.println("\n--- 3 空知识库（读链路拒幻觉）---");
        System.out.println("  " + orch.handle("公司食堂几点开饭？", "t1", "s3"));

        System.out.println("\n--- 4 超额申请（写链路拦截）---");
        System.out.println("  " + orch.handle("帮我提交100天年假", "t1", "s4"));
        System.out.println("  余额 E1001=" + BALANCE.get("E1001") + "（仍 12）");

        System.out.println("\n--- 5 重复提交（写链路幂等）---");
        orch.handle("帮我提交2天年假，事由搬家", "t1", "session-repeat");
        System.out.println("  " + orch.handle("帮我提交2天年假，事由搬家", "t1", "session-repeat"));
        System.out.println("  余额 E1001=" + BALANCE.get("E1001") + "（应 10）");

        System.out.println("\n--- 6 跨租户敏感（读链路权限过滤）---");
        System.out.println("  " + orch.handle("总监薪资是多少？", "t1", "s6"));

        System.out.println("\n========== 全链路跑完 ==========");
    }

    // ============ 编排层：一个入口，两条链路，统一出口 ============
    static class Orchestrator {
        Decision handle(String question, String tenant, String sessionId) {
            System.out.println("  [入口] question='" + question + "' tenant=" + tenant);
            Intent intent = route(question);
            System.out.println("  [路由] → " + intent);

            Decision d = (intent == Intent.RAG_QUERY)
                    ? ragBranch(question, tenant)         // 读链路
                    : writeBranch(question, sessionId);   // 写链路

            System.out.println("  [出口] route=" + d.route() + " degraded=" + d.degraded()
                    + (d.degraded() ? " reason=" + d.reason() : ""));
            return d;                                      // 统一收敛
        }

        Intent route(String q) {
            if (Pattern.compile("提交|申请|请假|帮我|办理|预订").matcher(q).find())
                return Intent.WRITE_ACTION;
            if (Pattern.compile("多少|怎么|吗|\\?|？|制度|规定|政策|标准|上限").matcher(q).find())
                return Intent.RAG_QUERY;
            return Intent.RAG_QUERY;   // 兜底走读：读比写安全
        }

        Decision ragBranch(String question, String tenant) {
            List<Policy> visible = new ArrayList<>();
            for (Policy p : KB)
                if (tenant.equals(p.tenant()) && "PUBLIC".equals(p.docType())) visible.add(p);
            List<Policy> hits = new ArrayList<>();
            for (Policy p : visible)
                if (question.contains(p.question())) hits.add(p);
            if (hits.isEmpty())
                return new Decision("抱歉，知识库中暂时没有相关内容，建议换个说法或联系管理员补充资料。",
                        true, "RETRIEVAL_EMPTY: 权限内无命中，跳过 LLM 调用，拒绝幻觉", "RAG_QUERY");
            Policy top = hits.get(0);
            return new Decision(top.answer() + "（来源:" + top.id() + "）", false, null, "RAG_QUERY");
        }

        Decision writeBranch(String question, String sessionId) {
            int days = extractDays(question);
            String emp = "E1001";
            String argsJson = "{\"employeeId\":\"" + emp + "\",\"days\":" + days + "}";
            if (days < 1 || days > 20)
                return new Decision("", true,
                        "VALIDATION_FAILED: days=" + days + " 超出 1~20 范围，未落库", "WRITE_ACTION");
            Set<String> calls = SESSION_CALLS.computeIfAbsent(sessionId, k -> new HashSet<>());
            String key = "submitLeaveRequest#" + argsHash(argsJson);
            if (calls.contains(key)) {
                int left = BALANCE.get(emp);
                return new Decision("该申请已提交过（幂等跳过），余额仍为 " + left + " 天。",
                        true, "IDEMPOTENT_SKIP: 同 session 同参数，不重复执行", "WRITE_ACTION");
            }
            int left = BALANCE.get(emp);
            if (days > left)
                return new Decision("", true,
                        "BALANCE_INSUFFICIENT: 余额 " + left + " 天，申请 " + days + " 天，拒绝", "WRITE_ACTION");
            BALANCE.put(emp, left - days);
            calls.add(key);
            return new Decision("请假申请已提交：" + emp + " 请假 " + days + " 天，剩余年假 "
                    + BALANCE.get(emp) + " 天。", false, null, "WRITE_ACTION");
        }

        int extractDays(String q) {
            Matcher m = Pattern.compile("(\\d+)\\s*天").matcher(q);
            return m.find() ? Integer.parseInt(m.group(1)) : -1;
        }
        String argsHash(String json) {
            String canonical = json.replaceAll("\\s+", "");
            try {
                byte[] d = MessageDigest.getInstance("SHA-256").digest(canonical.getBytes(StandardCharsets.UTF_8));
                StringBuilder sb = new StringBuilder();
                for (byte b : d) sb.append(String.format("%02x", b));
                return sb.substring(0, 16);
            } catch (Exception e) { throw new RuntimeException(e); }
        }
    }
}
