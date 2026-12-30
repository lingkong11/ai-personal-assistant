package com.ai.kb.agent;

/**
 * Agent 推理引擎抽象
 *
 * 实现：
 * - SpringAiAgentBrain：Spring AI Alibaba（DashScope/Qwen）+ Tool Calling，需配置 DASHSCOPE_API_KEY
 * - MockAgentBrain：无 API Key 时的本地规则引擎，不调用大模型，但仍会调用同一批工具
 */
public interface AgentBrain {

    /** 引擎标识，会写进响应（mode 字段） */
    String name();

    /** 当前环境是否可用（例如是否配置了大模型 API Key） */
    boolean available();

    /** 生成回答；工具调用产生的步骤与来源通过 AgentTrace 记录 */
    AgentAnswer respond(AgentContext context);

    /** 回答结果 */
    record AgentAnswer(String answer, String model) {
    }
}
