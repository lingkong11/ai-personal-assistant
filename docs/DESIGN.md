# 个人 AI 助理（Agent + RAG）· 学习型设计蓝图

> 定位：ai-personal-assistant 用一条「用户提问 → 模型决定调工具 → 检索个人知识库/记笔记 → 带来源回答」的链路，把 **Agent 工具调用**、**RAG**、**降级可用性** 做成可运行、可验证、可对比的教材。
> 行为契约见 `openspec/specs/`，实现规范见 `docs/ARCH-SPEC.md`，案例卡见 `docs/cases/`。

## 1. 系统画像（2026-12-31）

| 维度 | 已有 |
| --- | --- |
| 技术栈 | Java 17 · Spring Boot 3.2 · Spring AI Alibaba 1.0.0.2（DashScope/Qwen）· PostgreSQL · Apache Tika · 内存向量（Cosine）· Vue 3 |
| Agent | `AgentService`（会话/消息/上下文）+ `AgentBrain` 策略（`SpringAiAgentBrain` 优先、`MockAgentBrain` 兜底）+ 5 类工具（知识库列表、知识库检索、笔记增删查、当前时间、四则运算） |
| 可观测/可审计 | 响应带 `steps`（工具名/入参/结果/耗时）与 `sources`（命中片段来源） |
| RAG | 多格式文档解析 → 可配置切片 → 向量化 → 余弦检索 → 带来源引用回答（同步 + SSE 流式，多知识库） |
| 权限 | 知识库三级权限：OWNER / EDITOR / VIEWER；JWT 认证 |
| 记忆 | 最近 10 条会话历史 + 笔记落库 + 知识库 RAG |
| 测试 | 67 个测试（含 5 条 ArchUnit 规则）；无 Key 可全绿 |

## 2. 场景地图

| # | 场景 | 经典问题 | 关键技术 | 状态 | 案例 |
| --- | --- | --- | --- | --- | --- |
| S1 | Agent 工具调用 | 模型乱调工具 / 不调工具；调了不知道调了什么 | `@Tool` 描述 + 工具薄封装 + `AgentTrace`（steps） | ✅ | C1 |
| S2 | RAG 检索增强 | 答非所问、编造来源；检索不到怎么办 | 切片 + 向量检索 + 来源引用 + 无命中明确提示 | ✅ | C2 |
| S3 | 降级可用性 | 没 API Key 整个功能 500；模型调用失败 | `AgentBrain` 策略 + `@Order` + 失败自动换下一个引擎（Mock） | ✅ | C3 |
| S4 | 多轮记忆 | 上下文太长/乱序；跨会话串数据 | 最近 10 条按时间正序 + 会话归属校验 | ✅ | C1 |
| S5 | 知识库权限 | 别人能看你/改你的知识库 | OWNER/EDITOR/VIEWER + `KbPermissionService` 统一校验 | ✅ | C2 |
| S6 | 文档接入 | 大文件阻塞请求；格式多 | 异步处理 + Tika 解析 + 切片参数可配 + Mock 向量 | ✅ | — |
| S7 | 检索质量评估 | RAG 效果无法量化 | 评估集（问题→期望命中文档）+ 召回率/命中率测试 | ⬜ | C2 边界 |
| S8 | MQ 链路 traceId | 跨服务排查 | traceId 透传 | ⬜ | — |

## 3. 方案对比

### 3.1 Agent 工具调用

| 方案 | 优点 | 缺点 | 结论 |
| --- | --- | --- | --- |
| 关键字路由（if 包含"知识库"→查库） | 无模型依赖、可控 | 意图稍微复杂就错；无法组合工具 | ❌（只作为无 Key 兜底） |
| **模型 Function Calling / Tool Calling** | 模型自主选工具、可多轮组合 | 需要模型支持；有不确定性，要测试契约 | ✅ 主路径（Spring AI `@Tool`） |
| 固定工作流（Chain / Graph） | 稳定可预期 | 不灵活，新增能力要改图 | 留作扩展（复杂任务编排） |

### 3.2 引擎降级

| 方案 | 结论 |
| --- | --- |
| 写死某一个模型 | 换模型全改、无 Key 不可用 ❌ |
| 配置开关切 Mock（人工） | CI/演示还得改配置 ❌ |
| **`AgentBrain` 列表 + `available()` + 调用失败自动试下一个** | ✅ 采用：启动时按 `@Order` 排好，`AgentService` 逐个尝试 |

### 3.3 检索与来源

| 方案 | 结论 |
| --- | --- |
| 直接问模型（无检索） | 会编、不知道你的文档 ❌ |
| 关键词/全文检索 | 简单但召回差（同义词、表述不同） |
| **向量（余弦）检索 + 来源引用** | ✅ 采用；内存向量存储（单机、演示/学习友好），生产可换 PGVector / Milvus（同一 `EmbeddingService` 抽象） |

## 4. 数据模型（核心）

```
users(id UUID, username, password, email, role, status, ...)
knowledge_bases(id, owner_id, name, description, embedding_model, chunk_size, chunk_overlap, document_count, chunk_count, status)
knowledge_base_permissions(id, knowledge_base_id, user_id, permission[OWNER|EDITOR|VIEWER])
documents(id, knowledge_base_id, filename, file_type, status, chunk_count, ...)
document_chunks(id, document_id, knowledge_base_id, content, embedding, ...)
chat_sessions(id, knowledge_base_id, user_id, title, ...)
chat_messages(id, session_id, role, content, sources, ...)
agent_conversations(id, user_id, title, message_count, updated_at)
agent_messages(id, conversation_id, role, content, tool_steps(json), sources(json), created_at)
agent_notes(id, user_id, content, tags, ...)
```

## 5. 路线图

| 阶段 | 内容 | 状态 |
| --- | --- | --- |
| P0 | v3.0：Agent + Tool Calling + 轨迹/来源 + Mock 兜底 + RAG + 权限（58 测试） | ✅ |
| P1 | 规范化：SDD 基线 specs、ARCH-SPEC、ProfileController 下沉 Service、controller 内部 DTO 移出、ArchUnit、案例 C1–C3（67 测试） | ✅ |
| P2 | 检索质量评估集（问题→期望文档，测召回率/命中率） | ⬜ |
| P3 | SSE 工具步骤流式推送 + 前端展示轨迹 | ⬜ |
| P4 | 向量存储替换测试（PGVector）与多租户隔离 | ⬜ |

## 6. 已知边界（如实记录）

- **Mock 引擎不是真模型**：无 Key 时回答是规则模板（关键词匹配意图 → 调对应工具 → 拼文本），能证明「链路通、工具通、有轨迹」，不能代表回答质量。
- **内存向量存储**：重启丢数据、无近似最近邻索引（O(n) 余弦计算），只适合学习/演示规模；生产换 PGVector/Milvus。
- **工具调用轮数**：由模型自主决定，没有硬上限（模型可能反复调同一工具）→ P3 需要加 max steps 保护。
- **上下文**：只取最近 10 条消息，不做摘要；长对话会丢早期信息。
- **RAG 评估**：目前没有量化指标（召回率/准确率），只能人工看；P2 补评估集。
- **流式**：SSE 只做文本流式，工具步骤不在流里逐步推送（要等整轮结束）。
