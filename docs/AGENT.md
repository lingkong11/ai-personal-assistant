# Agent 设计说明

## 1. 从「RAG 问答」到「个人助理」

v2.0 的问答是「一个问题 → 检索一个知识库 → 生成回答」的单步流程。v3.0 引入 Agent 层：

| | RAG 问答（/api/chat） | Agent 助理（/api/agent） |
| --- | --- | --- |
| 入口 | 绑定单个知识库的会话 | 不绑定知识库的个人助理会话 |
| 能力 | 只能检索 | 检索知识库、读写笔记、查时间、算数 |
| 决策 | 固定流程 | 大模型自主决定调用哪些工具、调用几轮 |
| 输出 | 回答 + 来源 | 回答 + **工具调用轨迹** + 来源 |

## 2. 组件

```
com.ai.kb.agent
├── AgentController          REST: /api/agent/chat, /api/agent/conversations...
├── AgentService             会话/消息持久化、历史上下文、引擎选择与降级
├── AgentBrain               推理引擎接口（name / available / respond）
├── SpringAiAgentBrain       Spring AI Alibaba ChatClient + Tool Calling（DashScope / Qwen）
├── MockAgentBrain           无 API Key 时的规则引擎（仍调用同一批工具）
├── AgentModelConfig         按条件（api-key 非空）装配 DashScopeChatModel
├── AgentTrace               ThreadLocal 收集工具步骤 + 检索来源
├── Calculator               安全的四则运算求值器（递归下降）
├── AgentContext / dto/*     请求上下文与响应 DTO
└── tool
    ├── KnowledgeTools       search_knowledge_base / list_knowledge_bases
    ├── NoteTools            save_note / search_notes / list_notes / delete_note
    └── UtilityTools         current_time / calculate
```

## 3. 一次对话的流程

```mermaid
sequenceDiagram
    autonumber
    participant C as 前端
    participant Ctrl as AgentController
    participant S as AgentService
    participant DB as PostgreSQL
    participant B as SpringAiAgentBrain
    participant M as DashScope (Qwen)
    participant T as Tools (@Tool)

    C->>Ctrl: POST /api/agent/chat {conversationId?, message}
    Ctrl->>S: chat(userId, request)
    S->>DB: 加载会话（新会话则创建）+ 最近 10 条历史消息
    S->>DB: 保存 USER 消息
    S->>B: respond(context)

    B->>M: ChatClient.prompt(system + history + user).tools(...)
    M-->>B: tool_call: search_knowledge_base(query)
    B->>T: 反射调用 KnowledgeTools.searchKnowledgeBase
    T->>DB: embeddingService.search(可访问的知识库...)
    T-->>B: 片段文本 + 记录 trace
    B->>M: 工具结果回填，继续对话
    M-->>B: 最终回答（可能还有多轮 tool_call）
    B-->>S: AgentAnswer

    S->>DB: 保存 ASSISTANT 消息（tool_steps / sources JSON）
    S-->>Ctrl: AgentChatResponse
    Ctrl-->>C: {conversationId, answer, mode, model, steps, sources}
```

## 4. 工具调用怎么写

工具就是带 `@Tool` 注解的普通 Java 方法，Spring AI 会通过反射把它注册成模型可调用的函数：

```java
@Tool(name = "search_knowledge_base",
      description = "在当前用户的个人知识库中做语义检索，返回最相关的文档片段。")
public String searchKnowledgeBase(
        @ToolParam(description = "检索问题或关键词") String query,
        @ToolParam(description = "可选：知识库名称", required = false) String knowledgeBaseName) {

    // 1. 只在该用户可访问的知识库中检索（多租户隔离）
    List<KnowledgeBase> kbs = knowledgeBaseService.findAccessible(userId);
    // 2. 向量检索 + 合并排序
    // 3. 记录到 AgentTrace：调用步骤 + 引用来源
    trace.addStep("search_knowledge_base", input, output, costMs);
    trace.addSources(...);
    return formattedHits;
}
```

调用时只需把工具对象交给 `ChatClient`：

```java
String answer = ChatClient.builder(chatModel).build()
        .prompt()
        .system(SYSTEM_PROMPT)
        .messages(historyMessages)
        .user(message)
        .tools(new KnowledgeTools(userId, ...), new NoteTools(userId, ...), new UtilityTools(trace))
        .call()
        .content();
```

## 5. 为什么用「请求级工具实例」做租户隔离

工具实例在每次请求时创建并绑定 `userId`：

- `KnowledgeTools` 检索范围固定为 `knowledgeBaseService.findAccessible(userId)`，模型无法「越权查别人的知识库」；
- `NoteTools` 的所有读写都带 `userId`，只能操作自己的笔记；
- 会话读取/删除校验 `conversation.userId == 当前用户`。

这样隔离不依赖模型的自觉，也不需要在每个工具方法里反复传用户身份。

## 6. 记忆

| 层次 | 存储 | 说明 |
| --- | --- | --- |
| 短期上下文 | `agent_message` | 每次请求取最近 10 条消息作为 ChatClient 的 history |
| 长期笔记 | `agent_note` | 用户说「记一下」→ `save_note` 落库；之后可用 `search_notes` 查找 |
| 知识库 | `knowledge_base` / `document_chunk` | 通过 `search_knowledge_base` 做 RAG 检索 |

每条 ASSISTANT 消息的 `tool_steps` / `sources` 以 JSON 存库，前端回放历史时能还原工具调用过程。

## 7. 引擎选择与降级

`AgentService` 按 `@Order` 依次尝试可用的 `AgentBrain`：

1. `SpringAiAgentBrain`（`@Order(1)`）：存在 `ChatModel` Bean 时可用（配置了 `assistant.dashscope.api-key`）
2. `MockAgentBrain`（`@Order(100)`）：始终可用

如果大模型调用抛异常（网络故障、额度用尽、Key 失效），会自动尝试下一个引擎，响应里的 `mode` 字段会如实告诉前端这次是谁回答的。

### 关于 DashScope 自动装配

`spring-ai-alibaba-starter-dashscope` 的自动装配要求必须配置 API Key，否则启动报
`DashScope API key must be set`。本项目在 `application.yml` 中排除了这些自动装配，改由
`AgentModelConfig` 在 `assistant.dashscope.api-key` 非空时手动装配 `DashScopeChatModel`。
好处是：**没有任何 Key 也能启动**，Agent 自动以 Mock 模式工作。

## 8. Mock 模式能做什么

未配置 `DASHSCOPE_API_KEY` 时，`MockAgentBrain` 用关键词识别意图并调用**同一批工具**：

| 用户说 | 触发的工具 |
| --- | --- |
| 现在几点了 / 今天几号 | `current_time` |
| 计算 (120+30)*0.8 | `calculate` |
| 记一下：明天 10 点开会 | `save_note` |
| 列出我的笔记 / 搜索笔记 xxx | `list_notes` / `search_notes` |
| 我有哪些知识库 | `list_knowledge_bases` |
| 知识库里有没有关于 XXX 的内容 | `search_knowledge_base` |

回答开头会带「本地 Mock 模式」声明，响应 `mode` 为 `mock`，不会伪装成大模型输出。
