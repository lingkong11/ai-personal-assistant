package com.ai.kb.agent.demo;

import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.DefaultToolCallingChatOptions;
import org.springframework.ai.model.tool.DefaultToolCallingManager;
import org.springframework.ai.model.tool.ToolCallConfirmationPolicy;
import org.springframework.ai.model.tool.ToolCallConfirmationRequiredException;
import org.springframework.ai.model.tool.ToolCallDecision;
import org.springframework.ai.model.tool.ToolCallDecisions;
import org.springframework.ai.model.tool.ToolCallingManager;
import org.springframework.ai.model.tool.ToolExecutionResult;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.function.FunctionToolCallback;
import org.springframework.ai.tool.metadata.ToolMetadata;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Day12 · Human-in-the-Loop 审批边界（最终版，五场景）。
 * 写操作不可逆，宁可暂停等人，不可静默执行。
 */
public class HitlDemo {
    static final Map<String, Integer> BALANCE = new HashMap<>(Map.of("E1001", 15));

    public static void main(String[] args) {
        System.out.println("========== Day12 HITL 审批边界 五场景 实测 ==========");

        ToolCallback queryTool = readTool();
        ToolCallback submitTool = writeToolRequiresConfirm();

        // 场景1：无决策 → 整批暂停
        System.out.println("\n----- 场景1 无决策 → 整批暂停 -----");
        ToolCallingManager mgr = manager(ToolCallConfirmationPolicy.fromToolMetadata());
        AssistantMessage.ToolCall writeCall = call("c1", "submitLeaveRequest",
                "{\"employeeId\":\"E1001\",\"days\":3}");
        try {
            mgr.executeToolCalls(prompt(queryTool, submitTool), response(writeCall));
            System.out.println("  ✗ 意外执行了（不该发生）");
        } catch (ToolCallConfirmationRequiredException e) {
            System.out.println("  ✓ 抛 " + e.getClass().getSimpleName()
                    + "，待决策 key=" + e.getToolCallIds()
                    + "，余额=" + BALANCE.get("E1001") + "（应 15）");
        }

        // 场景2：allow → 执行
        System.out.println("\n----- 场景2 allow → 执行写操作 -----");
        ToolCallDecisions allow = ToolCallDecisions.of(ToolCallDecision.allow("c1"));
        ToolExecutionResult r2 = mgr.executeToolCalls(prompt(queryTool, submitTool), response(writeCall), allow);
        System.out.println("  ✓ 余额=" + BALANCE.get("E1001") + "（应 12）");
        printLastToolResponse(r2);

        // 场景3：deny → 不执行 + 回填拒绝理由
        System.out.println("\n----- 场景3 deny → 不执行 + 回填拒绝理由 -----");
        BALANCE.put("E1001", 15);   // 重置
        ToolCallDecisions deny = ToolCallDecisions.of(
                ToolCallDecision.deny("c1", "用户拒绝：本次请假申请需主管审批后再提交"));
        ToolExecutionResult r3 = mgr.executeToolCalls(prompt(queryTool, submitTool), response(writeCall), deny);
        System.out.println("  ✓ 余额=" + BALANCE.get("E1001") + "（应 15，未执行）");
        printLastToolResponse(r3);

        // 场景4：读工具无决策 → 直接执行（审批边界只划在写操作）
        System.out.println("\n----- 场景4 读工具免审批 → 直接执行 -----");
        AssistantMessage.ToolCall readCall = call("c2", "queryLeaveBalance", "{\"employeeId\":\"E1001\"}");
        ToolExecutionResult r4 = mgr.executeToolCalls(prompt(queryTool, submitTool), response(readCall));
        System.out.println("  ✓ 读工具无决策直接执行");
        printLastToolResponse(r4);

        // 场景5：forTools 策略 → 元数据没打标也拦截（回答第2步伏笔）
        System.out.println("\n----- 场景5 forTools 策略 → 未打标也拦截 -----");
        ToolCallback plainWriteTool = writeToolNoMetadata();   // 元数据未声明
        ToolCallingManager mgr2 = manager(ToolCallConfirmationPolicy.forTools("submitLeaveRequest"));
        AssistantMessage.ToolCall wc = call("c3", "submitLeaveRequest",
                "{\"employeeId\":\"E1001\",\"days\":2}");
        try {
            mgr2.executeToolCalls(prompt(queryTool, plainWriteTool), response(wc));
            System.out.println("  ✗ 意外执行了");
        } catch (ToolCallConfirmationRequiredException e) {
            System.out.println("  ✓ 元数据没声明，forTools 策略仍拦截: " + e.getToolCallIds());
            System.out.println("    余额 E1001=" + BALANCE.get("E1001") + "（应 15）");
        }

        System.out.println("\n========== 五场景全部结束 ==========");
    }

    // ===== 读工具：免审批 =====
    static ToolCallback readTool() {
        return FunctionToolCallback.builder("queryLeaveBalance",
                        (Map<String, Object> args, ToolContext ctx) ->
                                "E1001 余额 " + BALANCE.get("E1001") + " 天")
                .description("查余额").inputType(Map.class).build();
    }

    // ===== 写工具：元数据打标需审批 =====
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
                .toolMetadata(meta).build();
    }

    // ===== 写工具：不打标（供 forTools 策略演示）=====
    static ToolCallback writeToolNoMetadata() {
        return FunctionToolCallback.builder("submitLeaveRequest",
                        (Map<String, Object> args, ToolContext ctx) -> {
                            int days = Integer.parseInt(String.valueOf(args.get("days")));
                            String emp = String.valueOf(args.get("employeeId"));
                            int left = BALANCE.get(emp) - days;
                            BALANCE.put(emp, left);
                            return "已提交：" + emp + " 请假 " + days + " 天，余额 " + left;
                        })
                .description("提交请假").inputType(Map.class).build();
    }

    // ===== 辅助方法 =====
    static ToolCallingManager manager(ToolCallConfirmationPolicy policy) {
        return DefaultToolCallingManager.builder().toolCallConfirmationPolicy(policy).build();
    }

    static AssistantMessage.ToolCall call(String id, String name, String args) {
        return new AssistantMessage.ToolCall(id, "function", name, args);
    }

    static Prompt prompt(ToolCallback... tools) {
        var options = DefaultToolCallingChatOptions.builder().toolCallbacks(tools).build();
        return new Prompt(List.of(new UserMessage("测试")), options);
    }

    static ChatResponse response(AssistantMessage.ToolCall call) {
        AssistantMessage am = AssistantMessage.builder()
                .content("")
                .toolCalls(List.of(call))
                .build();
        return new ChatResponse(List.of(new Generation(am)));
    }

    static void printLastToolResponse(ToolExecutionResult r) {
        List<Message> history = r.conversationHistory();
        Message last = history.get(history.size() - 1);
        if (last instanceof ToolResponseMessage trm) {
            for (var resp : trm.getResponses()) {
                System.out.println("    回填给模型: [" + resp.name() + "] " + resp.responseData());
            }
        } else {
            System.out.println("    最后消息: " + last.getText());
        }
    }
}
