# C1 Agent 工具调用与轨迹

## 场景（业务里发生了什么）

用户问「我昨天记的关于 Redis 的笔记是什么」「我的知识库里有没有讲 JVM 调优的」「1+2*3 等于几」「现在几点」。
一个只会聊天的模型答不了这些——它不知道用户的笔记、文档、当前时间，也可能算错算术。
需要让模型**自己决定**调用哪些工具、调用几轮，并且把「调了什么、入参是什么、结果是什么、用了多久」留下来，方便回放与排错。

## 问题（为什么会坏）

- 用 `if 消息包含"知识库" then 检索` 的硬编码路由：意图稍复杂就错（「帮我看看简历里写的项目经历有没有和文档冲突」）；
- 工具直接访问 repository：工具逻辑与存储耦合，没法单测、绕过了权限校验；
- 工具报错直接抛给模型/用户：一次工具失败打断整轮对话；
- 不知道模型调了什么：回答错了没法查是「没调工具」「调了但结果错」还是「模型没用好结果」；
- 多轮对话不带上下文，或者把所有人/所有会话的历史混在一起。

## 方案对比

| 方案 | 优点 | 缺点 | 结论 |
| --- | --- | --- | --- |
| 关键字路由 | 无模型依赖 | 复杂意图失败、不能组合工具 | ❌（只用于无 Key 兜底） |
| **模型 Tool Calling（Spring AI `@Tool`）** | 模型自主选工具、可多轮组合 | 有不确定性，需要契约测试 | ✅ 主路径 |
| 固定工作流（DAG/Graph） | 可预期 | 不灵活 | 留作扩展 |

## 实现

- **`AgentBrain` 接口**：`available()`、`respond(AgentContext)` → `AgentAnswer(answer, model)`、`name()`。
  `SpringAiAgentBrain`（`@Order(1)`，配置了 `DASHSCOPE_API_KEY` 才 `available`）用 ChatClient + 工具对象；
  `MockAgentBrain`（`@Order(2)`）本地规则引擎，同样调用同一批工具。
- **工具（`agent/tool`，薄封装、无状态、每次请求新建）**：
  - `KnowledgeTools`：`list_knowledge_bases`、`search_knowledge_base`（语义检索，返回片段 + 写入 `sources`）；
  - `NoteTools`：`create_note` / `search_notes` / `list_notes` / `delete_note`；
  - `UtilityTools`：`current_time`、`calculate`（`Calculator` 纯函数：四则运算 + 括号）。
  - 工具描述（`@Tool(description=...)`）写清「何时调、什么时候不要调」——描述就是 prompt 的一部分。
- **轨迹 `AgentTrace`**（请求级，`ThreadLocal` 或新实例更好）：`steps`（工具名、入参、结果摘要、耗时 ms）与 `sources`（文档/片段/知识库标识）；`AgentService` 在 `try/finally` 里 `clear()`（防线程复用串数据）。
- **多轮记忆**：`AgentService.loadHistory` 取最近 20 条按时间正序排，截取最近 `HISTORY_LIMIT=10` 条作为上下文；会话与消息都按 `userId` 归属校验。
- **持久化**：`agent_messages` 的 `tool_steps` / `sources` 以 JSON 列保存，回放历史消息也能看到当时的轨迹。
- **分层**：`ArchitectureTest` 断言 `agent.tool` 不依赖 controller / repository（工具只调 service）。

## 验证

```bash
cd server && mvn test -Dtest='AgentServiceTest,KnowledgeToolsTest,NoteToolsTest,UtilityToolsTest,MockAgentBrainTest,CalculatorTest,ArchitectureTest'
```

| 用例 | 结果 |
| --- | --- |
| 新会话：自动建会话、保存 USER+ASSISTANT 两条消息、返回 `steps`/`sources` | ✅ `AgentServiceTest.chat_newConversation_persistsMessagesAndReturnsTrace` |
| 续接会话：历史消息按时间正序传入（最多 10 条） | ✅ `chat_reusesConversationAndPassesHistoryInChronologicalOrder` |
| 空消息 → 400；访问他人会话 → 「会话不存在或无权访问」 | ✅ `chat_blankMessage_throws` / `chat_conversationOfAnotherUser_throws` |
| 知识库检索工具返回片段并写入 sources；知识库列表工具只列可访问的库 | ✅ `KnowledgeToolsTest` |
| 笔记工具增/查/列/删 + 归属校验 | ✅ `NoteToolsTest`、`AgentNoteServiceTest` |
| 时间/算术工具（含运算优先级与非法表达式） | ✅ `UtilityToolsTest`、`CalculatorTest`（7 例） |
| 本地规则引擎对不同意图选择对应工具并产出 steps | ✅ `MockAgentBrainTest`（10 例） |
| 工具层不直接依赖 controller / repository | ✅ `ArchitectureTest.toolsDoNotTouchControllersOrRepositories` |

## 边界（不适用的场景、代价）

- 工具调用**轮数没有硬上限**：模型可能反复调用同一个工具；需要 `max-steps` 保护（P3）。
- 规则引擎只是「关键词 → 工具」的兜底，不能理解复杂意图；Mock 的 steps 不能代表真实模型的决策质量。
- 轨迹只记录工具层，不含模型内部的思考/Token 消耗；没有 token 计费统计。
- `AgentTrace` 是请求内共享对象，如果将来工具并行执行要改成线程安全结构。
- 工具描述改一个字都可能改变模型行为——没有「工具描述回归测试」，只靠工具单测保护契约。

## 思考题

1. 工具为什么要「薄封装 + 调 service」，而不是直接查 repository？（提示：权限、可测性、复用）
2. 如果模型连续 5 次调用同一个工具，你会在哪里、怎么截断？
3. `steps`/`sources` 除了回放，还能用来做什么（评测、告警、前端展示）？
4. 工具描述怎么写才能减少「该调不调」和「不该调乱调」？
