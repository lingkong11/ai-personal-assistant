# ai-personal-assistant — 项目上下文

> 给「第一次打开本仓库的人 / AI Agent」看的入口。行为契约以 `openspec/specs/` 为准。

## 1. 这是什么

基于 Spring AI Alibaba 的个人 AI 助理：会**调用工具**的助手（查你的知识库、记/查笔记、算数、看时间）+ 个人知识库 RAG 问答（带来源引用）。

- 后端：Java 17、Spring Boot 3.2、Spring AI Alibaba 1.0.0.2（DashScope/Qwen）、PostgreSQL、Apache Tika、内存向量存储
- 前端：Vue 3 + TypeScript + Element Plus
- 无 API Key 时自动走本地规则引擎（MockAgentBrain）与 Mock 向量，功能可跑通、可测试

## 2. 模块（包结构 `com.ai.kb`）

| 包 | 说明 |
| --- | --- |
| `controller` | REST 接口：`/api/agent/**`（会话/问答）、`/api/knowledge-bases/**`、`/api/documents/**`、`/api/notes`、`/api/profile`、`/api/auth/**`、`/api/admin/**` |
| `service` | `AgentService`? 不，Agent 在 `agent` 包；`RAGService`、`DocumentService`、`EmbeddingService`、`KbPermissionService`、`AgentNoteService`、`ProfileService` … |
| `agent` | `AgentService`（会话与持久化、引擎选择）、`AgentBrain` 接口、`SpringAiAgentBrain`（大模型 + 工具调用）、`MockAgentBrain`（规则引擎）、`AgentTrace`（工具轨迹/来源）、`Calculator` |
| `agent.tool` | `KnowledgeTools`、`NoteTools`、`UtilityTools`（给模型调用的工具；薄封装，不直接碰 repository） |
| `agent.dto` | `AgentChatRequest`、`AgentChatResponse`（含 `steps`、`sources`、`mode`、`model`） |
| `entity` / `repository` | JPA 实体与仓储（AgentConversation、AgentMessage、AgentNote、KnowledgeBase、Document、DocumentChunk、ChatSession…） |
| `security` | JWT 过滤器、`SecurityConfig` |
| `dto` / `config` / `aspect` / `utils` | 请求响应 DTO、配置、切面、工具类 |

## 3. 外部接口（摘要）

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| POST | `/api/agent/chat` | 对话（可带 `conversationId`）；返回 `answer`、`steps`、`sources`、`mode`、`model` |
| GET | `/api/agent/conversations` · `/api/agent/conversations/{id}/messages` | 会话列表 / 历史消息 |
| DELETE | `/api/agent/conversations/{id}` | 删除会话 |
| POST/GET | `/api/knowledge-bases` · `/api/knowledge-bases/{id}` | 知识库 CRUD（权限过滤） |
| POST/GET | `/api/knowledge-bases/{id}/permissions` | 授予/查询权限（属主可授 EDITOR/VIEWER） |
| POST | `/api/documents/upload` | 上传文档（PDF/Word/Excel/MD/TXT/HTML）→ 异步解析切片向量化 |
| POST/GET | `/api/rag/**` | RAG 问答（SSE 流式 / 同步）、会话管理、来源引用 |
| GET/POST/DELETE | `/api/notes` | 笔记 |
| GET/PUT | `/api/profile` · `/api/profile/password` | 个人资料 / 改密 |

## 4. 文档地图

1. `openspec/specs/**` —— 当前行为（what）
2. `openspec/changes/**` —— 变更（archive/ 是历史）
3. `docs/DESIGN.md` —— 学习蓝图
4. `docs/ARCH-SPEC.md` —— 分层与编码规范
5. `docs/cases/C1–C3` —— 案例卡
6. `docs/PRD-2026-v2.0.md` · `PROJECT-PLAN-v2.0.md` · `TEST-REPORT.md` —— v2.0 历史文档

## 5. 在改什么（2026-12-31）

| change | 状态 | 说明 |
| --- | --- | --- |
| `archive/2026-12-31-sdd-baseline-and-arch-guard` | 已归档 | 建立 SDD 基线 specs；ProfileController 下沉到 ProfileService、controller 内部 DTO 移到 dto 包；ArchUnit 守护；docs/DESIGN、ARCH-SPEC、cases C1–C3 |

## 6. 约定速记

- Agent 只通过 `AgentBrain` 接口交互；新引擎实现 `AgentBrain` 并声明 `@Order`，`available()` 返回是否可用。
- 工具类（`agent.tool`）只做参数校验 + 调用 service + 把结果写进 `AgentTrace`（轨迹与来源），不直接访问 repository。
- 知识库访问必须先过 `KbPermissionService`（OWNER / EDITOR / VIEWER）。
- 无 Key 环境一切 AI 功能必须可用（降级 Mock），测试不得依赖真实 API Key。
