# AI Personal Assistant

> 基于 **Spring AI Alibaba** 的个人 AI 助理：Agent + Tool Calling + RAG + 个人知识库
> 从「知识库问答」升级为「会调用工具的助理」——能查你的文档、记笔记、算数、看时间。

[![Java](https://img.shields.io/badge/Java-21-ED8B00?style=flat-square&logo=openjdk&logoColor=white)](https://openjdk.org/)
[![Spring Boot](https://img.shields.io/badge/Spring%20Boot-3.4.5-6DB33F?style=flat-square&logo=springboot&logoColor=white)](https://spring.io/projects/spring-boot)
[![Spring AI Alibaba](https://img.shields.io/badge/Spring%20AI%20Alibaba-1.0.0.2-6DB33F?style=flat-square)](https://github.com/alibaba/spring-ai-alibaba)
[![Vue](https://img.shields.io/badge/Vue-3-42b883?style=flat-square&logo=vuedotjs&logoColor=white)](https://vuejs.org/)
[![PostgreSQL](https://img.shields.io/badge/PostgreSQL-15-4169E1?style=flat-square&logo=postgresql&logoColor=white)](https://www.postgresql.org/)
[![License](https://img.shields.io/badge/License-MIT-blue?style=flat-square)](LICENSE)

---

## 核心能力

### 🤖 Agent（v3.0 新增）

- **Spring AI Alibaba ChatClient + Tool Calling**：基于 DashScope（Qwen）的大模型助手，自主决定调用哪些工具、调用几轮
- **工具调用**：知识库检索、知识库列表、笔记增删查、当前时间、四则运算
- **工具调用轨迹**：每次回答附带 `steps`（调用了什么工具、入参、结果、耗时）与 `sources`（命中的文档片段），可回放、可审计
- **多轮记忆**：会话上下文（最近 10 条消息）+ 长期笔记（落库）+ 知识库（RAG）
- **优雅降级**：未配置 `DASHSCOPE_API_KEY` 时自动切换到本地规则引擎（Mock 模式），仍会调用同一批工具；大模型调用失败时也会自动降级

### 📚 个人知识库

- **多格式文档解析**：PDF / Word / Excel / Markdown / TXT / HTML（Apache Tika）
- **智能切片 + 向量化**：可配置切片大小与重叠度，内存向量存储（Cosine 检索）
- **RAG 检索增强问答**：带来源引用的流式问答（SSE）
- **三级权限**：知识库属主（OWNER）/ 编辑者（EDITOR）/ 查看者（VIEWER）

### 👤 账号与系统

- JWT 认证（Access Token + Refresh Token）、RBAC（ADMIN / USER）
- 用户管理、操作日志、统计看板、文档推荐、会话导出

## 架构

```mermaid
flowchart TB
    subgraph Client["Vue 3 + Element Plus"]
        UI[Web UI]
    end

    subgraph Server["Spring Boot 3.4 · Java 21"]
        SEC[Spring Security + JWT]
        CTRL[Controllers<br/>/api/agent · /api/chat · /api/knowledge · /api/documents · /api/notes]
        AGENT[AgentService<br/>会话/历史/引擎选择]
        BRAIN1[SpringAiAgentBrain<br/>ChatClient + Tool Calling]
        BRAIN2[MockAgentBrain<br/>本地规则引擎]
        TOOLS[Tools<br/>KnowledgeTools · NoteTools · UtilityTools]
        RAG[RAGService / EmbeddingService]
    end

    LLM[(DashScope · Qwen)]
    DB[(PostgreSQL 15)]
    MINIO[(MinIO / 本地降级)]

    UI -->|REST + JWT| SEC --> CTRL
    CTRL --> AGENT
    AGENT --> BRAIN1 --> LLM
    AGENT --> BRAIN2
    BRAIN1 --> TOOLS
    BRAIN2 --> TOOLS
    TOOLS --> RAG
    CTRL --> RAG
    AGENT --> DB
    CTRL --> DB
    CTRL --> MINIO
```

**一次 Agent 对话**（详见 [docs/AGENT.md](docs/AGENT.md)）：

```mermaid
sequenceDiagram
    participant U as 用户
    participant A as AgentService
    participant L as Qwen (DashScope)
    participant T as Tools
    participant K as 知识库 / 笔记

    U->>A: POST /api/agent/chat "知识库里有关于 Tika 的资料吗？"
    A->>L: system + history + user + tools
    L->>T: tool_call search_knowledge_base(query="Tika")
    T->>K: 仅在当前用户可访问的知识库中检索
    K-->>T: 命中片段
    T-->>L: 片段文本（同时记录来源）
    L-->>A: 带引用 [1] 的回答
    A-->>U: {answer, steps, sources, mode:"spring-ai-alibaba"}
```

## 技术栈

| 层次 | 技术 |
| --- | --- |
| 后端 | Java 21 · Spring Boot 3.4.5 · Spring Security · JWT (JJWT 0.12) |
| AI | **Spring AI Alibaba 1.0.0.2**（DashScope / Qwen）· Spring AI 1.0.0 Tool Calling |
| 数据 | PostgreSQL 15 · Spring Data JPA · 内存向量存储（Cosine 相似度） |
| 文档 | Apache Tika 2.9 · MinIO 8.5（不可用时自动降级本地文件系统） |
| 前端 | Vue 3 · TypeScript · Element Plus · Pinia · Vite |
| 测试 | JUnit 5 · Mockito · H2（上下文冒烟测试）· JaCoCo |

## 快速开始

### 1. 启动依赖（PostgreSQL + MinIO）

```bash
docker compose up -d postgres minio
```

> 没有 Docker 也可以：本机有 PostgreSQL 即可，MinIO 不可用时会自动降级到 `./minio-data` 本地目录。

### 2. 启动后端

```bash
cd server
mvn spring-boot:run
```

可选环境变量：

```bash
export DASHSCOPE_API_KEY=sk-xxx        # 启用 Spring AI Alibaba 大模型；不配则使用本地 Mock 规则引擎
export ASSISTANT_MODEL=qwen-plus       # 默认 qwen-plus
export LLM_API_KEY=xxx                 # v2 的 RAG 对话（/api/chat）用的 DeepSeek/OpenAI 兼容 Key
export EMBEDDING_API_KEY=xxx           # 不配则使用确定性 Mock 向量
export JWT_SECRET=your-256bit-secret   # 生产环境务必修改
```

### 3. 启动前端

```bash
cd client
npm install && npm run dev
```

打开 http://localhost:3000 ，注册登录后即可使用。

### 4. 试一试 Agent

```bash
# 1) 登录拿 Token
TOKEN=$(curl -s -X POST http://localhost:8081/api/auth/login \
  -H 'Content-Type: application/json' \
  -d '{"username":"your-name","password":"your-password"}' | python3 -c "import sys,json;print(json.load(sys.stdin)['data']['accessToken'])")

# 2) 和助理对话
curl -s -X POST http://localhost:8081/api/agent/chat \
  -H "Authorization: Bearer $TOKEN" -H 'Content-Type: application/json' \
  -d '{"message":"记一下：明天 10 点和产品经理评审需求"}' | python3 -m json.tool
```

响应示例（未配置 Key 时的 Mock 模式，字段结构与大模型模式一致）：

```json
{
  "code": 0,
  "data": {
    "conversationId": "0b0f6c1e-...",
    "answer": "（本地 Mock 模式：未配置 DASHSCOPE_API_KEY ...）\n\n【保存笔记】\n已保存笔记 id=...：明天 10 点和产品经理评审需求",
    "mode": "mock",
    "model": "mock",
    "steps": [
      { "tool": "save_note", "input": "content=明天 10 点和产品经理评审需求", "output": "已保存笔记 id=...", "durationMs": 12 }
    ],
    "sources": []
  }
}
```

## 工具（Tool Calling）

| 工具 | 说明 |
| --- | --- |
| `search_knowledge_base(query, knowledgeBaseName?)` | 在**当前用户可访问**的知识库中语义检索，返回片段 + 相似度，并记录来源 |
| `list_knowledge_bases()` | 列出可访问的知识库（名称、ID、描述） |
| `save_note(content, tags?)` | 保存个人笔记 |
| `search_notes(keyword)` | 按关键词搜索笔记 |
| `list_notes()` | 列出最近笔记 |
| `delete_note(noteId)` | 按 ID 删除笔记 |
| `current_time(zoneId?)` | 当前时间，默认 `Asia/Shanghai` |
| `calculate(expression)` | 四则运算（自研递归下降解析器，不用脚本引擎，避免表达式注入） |

工具实例**按请求创建并绑定 `userId`**，隔离不依赖模型自觉：检索永远限制在用户可访问的知识库内，笔记只能读写自己的。

## API 一览

### Agent

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| POST | `/api/agent/chat` | 与助理对话 `{conversationId?, message}` |
| GET | `/api/agent/conversations` | 我的会话列表 |
| GET | `/api/agent/conversations/{id}/messages` | 会话消息（含 tool_steps / sources） |
| DELETE | `/api/agent/conversations/{id}` | 删除会话 |

### 个人笔记

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| GET | `/api/notes?keyword=` | 笔记列表 / 搜索 |
| POST | `/api/notes` | 新建笔记 `{content, tags?}` |
| DELETE | `/api/notes/{id}` | 删除笔记 |

### 知识库 / 文档 / RAG（v2 已有）

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| POST | `/api/auth/register` · `/api/auth/login` · `/api/auth/refresh` | 注册 / 登录 / 刷新 Token |
| GET / POST | `/api/knowledge` | 知识库列表 / 创建 |
| GET / PUT / DELETE | `/api/knowledge/{id}` | 知识库详情 / 更新 / 删除（按权限） |
| GET / POST | `/api/knowledge/{id}/permissions` | 权限列表 / 授权 |
| POST | `/api/documents/upload` | 上传文档（解析 + 切片 + 向量化） |
| GET | `/api/documents` · `/api/documents/{id}/chunks` | 文档列表 / 切片列表 |
| POST | `/api/chat/session` · `/api/chat/query` · `/api/chat/session/{id}/history` | RAG 会话与问答 |
| GET | `/api/health` | 健康检查 |

## 测试

```bash
cd server && mvn test
```

共 **67 个测试**（JaCoCo 生成覆盖率报告 `server/target/site/jacoco/index.html`）：

| 测试类 | 覆盖点 |
| --- | --- |
| `ApplicationSmokeTest` | 用 H2 启动完整 Spring 上下文：Bean 装配、JPA 建表、无 Key 时回落 Mock 引擎 |
| `AgentServiceTest` | 会话创建/复用、历史消息顺序、消息与 tool_steps/sources 落库、引擎选择与降级、越权会话拦截、删除会话 |
| `KnowledgeToolsTest` | 多知识库合并检索与排序、按名称过滤、无权限/无命中/空查询、来源与步骤记录 |
| `NoteToolsTest` | 新增/列表/搜索/删除笔记、非法 UUID、笔记不存在、错误信息透传 |
| `UtilityToolsTest` | 时区（默认/指定/非法）、四则运算成功与失败 |
| `MockAgentBrainTest` | 意图识别 → 工具调用 → 回答文本（时间/计算/记笔记/列笔记/知识库/兜底提示） |
| `CalculatorTest` | 优先级、括号、小数、一元负号、全角符号、除零、非法表达式 |
| `AgentNoteServiceTest` | 内容/标签清洗、空内容校验、关键字搜索、删除存在性判断 |
| `ProfileServiceTest`（4） | 个人资料查重（邮箱/用户名）、改密（旧密码校验、长度、加密保存）、用户不存在 |
| `ArchitectureTest`（5 条规则） | controller 不依赖 repository；service 不依赖 controller；repository 不依赖 service；`agent.tool` 不依赖 controller/repository；顶层类命名约定 |

## 目录结构

```
ai-personal-assistant/
├── server/                                   # 后端（Spring Boot 3.4 / Java 21）
│   └── src/main/java/com/ai/kb/
│       ├── agent/                            # ★ v3.0 Agent 层
│       │   ├── AgentService.java             #   会话/消息/引擎选择
│       │   ├── AgentBrain.java               #   推理引擎接口
│       │   ├── SpringAiAgentBrain.java       #   Spring AI Alibaba ChatClient + Tool Calling
│       │   ├── MockAgentBrain.java           #   无 Key 时的本地规则引擎
│       │   ├── AgentModelConfig.java         #   按条件装配 DashScopeChatModel
│       │   ├── AgentTrace.java               #   工具调用轨迹 + 来源
│       │   ├── Calculator.java               #   四则运算求值器
│       │   └── tool/                         #   @Tool 工具：知识库 / 笔记 / 时间计算
│       ├── controller/                       # REST 控制器（含 AgentController、NoteController）
│       ├── service/                          # 业务服务（RAG、Embedding、文档、笔记...）
│       ├── entity/ · repository/ · dto/ · config/ · security/ · aspect/ · utils/
│       └── resources/application.yml
├── client/                                   # 前端（Vue 3 + TypeScript + Element Plus）
├── docs/
│   ├── AGENT.md                              # ★ Agent 设计说明（流程/工具/隔离/降级）
│   ├── PRD-2026-v2.0.md · UI-DESIGN-v2.0.md · PROJECT-PLAN-v2.0.md
│   └── ...
├── docker-compose.yml                        # PostgreSQL + MinIO（可选：后端/前端容器）
├── sql/                                      # 数据库迁移脚本
└── README.md
```

## 设计要点

1. **引擎抽象 + 有序降级**：`AgentBrain` 接口屏蔽「大模型 / 规则引擎」差异，`AgentService` 按 `@Order` 依次尝试，失败自动切换，响应 `mode` 如实标注实际使用的引擎。
2. **不依赖 Key 也能跑**：排除 DashScope 自动装配，改为 `assistant.dashscope.api-key` 非空时才装配 `DashScopeChatModel`，避免「没配 Key 启动就挂」。
3. **请求级工具实例做租户隔离**：`KnowledgeTools` / `NoteTools` 构造时绑定 `userId`，越权在工具内部就不可能发生。
4. **可观测**：每次工具调用记录 `{tool, input, output, durationMs}`，来源记录 `{title, content, score}`，随消息一起落库（JSON 列）。
5. **不用脚本引擎做计算**：自研递归下降解析器 `Calculator`，只支持四则运算，杜绝表达式注入。

## 文档

- [docs/DESIGN.md](docs/DESIGN.md) — 学习型设计蓝图：场景地图（S1–S8）、方案对比、路线图、已知边界
- [docs/ARCH-SPEC.md](docs/ARCH-SPEC.md) — 架构与实现规范：分层、Agent 开发规则、知识库权限、测试规范、PR 自检
- [openspec/](openspec/) — SDD 规格：`specs/`（agent-chat / rag-qa / document-ingest 行为契约）· `changes/archive/`（变更历史）
- [docs/cases/](docs/cases/) — 案例卡：C1 Agent 工具调用与轨迹 / C2 RAG 问答、来源与权限 / C3 引擎降级
- [docs/PRD-2026-v2.0.md](docs/PRD-2026-v2.0.md) · [docs/PROJECT-PLAN-v2.0.md](docs/PROJECT-PLAN-v2.0.md) — v2.0 产品文档
- [docs/TEST-REPORT.md](docs/TEST-REPORT.md) — 测试报告

## License

MIT