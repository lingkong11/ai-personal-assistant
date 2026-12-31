# 架构与实现规范（ai-personal-assistant）

> 读/写代码前先看这一份。配套：`docs/DESIGN.md`（为什么）、`openspec/specs/`（做什么）、`docs/cases/`（怎么验证）。

## 1. 分层与依赖方向

```
controller → service → repository → entity/DB
               ↑
            agent（AgentService / AgentBrain 实现 / agent.tool）
```

| 层 | 允许依赖 | 禁止依赖 | 职责 |
| --- | --- | --- | --- |
| `controller` | `service`、`agent`（仅 AgentController 调 AgentService）、`dto`、`entity`（仅 `@AuthenticationPrincipal User`） | `repository` | 参数接收/校验、HTTP 转发、响应包装（`ApiResponse`）；不写业务、不查库 |
| `service` | `repository`、`entity`、`dto` | `controller` | 业务规则、权限校验（`KbPermissionService`）、事务边界 |
| `repository` | `entity` | `controller`、`service` | Spring Data JPA |
| `agent` | `service`、`repository`（仅会话/消息持久化）、`entity`、`agent.tool` | — | `AgentService`（会话/消息/引擎选择/降级）、`AgentBrain` 接口、`SpringAiAgentBrain`、`MockAgentBrain`、`AgentTrace` |
| `agent.tool` | `service`、`entity`、`agent`（`AgentTrace` / `Calculator`） | `controller`、`repository` | 给模型调用的**薄封装**：参数校验 → 调 service → 把结果与来源写入 `AgentTrace` |
| `dto` | — | — | 请求/响应对象（controller 内部不要定义 DTO 类） |
| `security` / `aspect` / `config` / `utils` | — | — | 横切能力 |

`ArchitectureTest`（ArchUnit）强制：
- controller 不依赖 repository；
- service 不依赖 controller；repository 不依赖 controller/service；
- `agent.tool` 不依赖 controller/repository；
- 顶层类命名：`*Controller` / `*Service` / `*Repository`。

## 2. Agent 开发规则

1. **引擎只通过 `AgentBrain` 交互**：新引擎实现 `AgentBrain`（`available()`、`respond(AgentContext)`、`name()`），用 `@Order` 决定优先级；`AgentService` 会按顺序取第一个 `available()` 的，失败自动尝试下一个。
2. **无 Key 必须可用**：本地引擎（`MockAgentBrain`）是兜底，必须能调用**同一批工具**并产生 `steps`/`sources`；任何 AI 功能不能在无 Key 环境返回 5xx。
3. **工具是无状态的**：每个对话请求构造新的工具实例（携带 `userId`、`conversationId`、`AgentTrace`），不要把用户态放在单例字段里。
4. **工具必须留痕**：调用开始/结束都写 `AgentTrace`（工具名、入参、结果摘要、耗时）；检索类工具把命中的片段写入 `sources`。
5. **工具描述就是 prompt**：`@Tool(description=...)` 要写清「何时该调、什么时候不要调」，模型靠描述决策；改动描述等于改行为，要跑 `KnowledgeToolsTest` / `MockAgentBrainTest`。
6. **会话只能本人访问**：所有会话/消息查询带 `userId`（`findByIdAndUserId`），跨用户一律「会话不存在或无权访问」。

## 3. 知识库权限规则

- 三级权限：`OWNER`（属主）> `EDITOR`（可写）> `VIEWER`（只读）；非属主需 `KnowledgeBasePermission` 授权；
- 统一入口 `KbPermissionService`：`isOwner` / `hasAccess` / `isEditor`（`hasAccess` 包含属主与授权）；
- 文档上传/删除、知识库修改要求 EDITOR+；问答与读取要求 VIEWER+；授权管理仅属主；
- 检索/问答前先过权限，无权限返回错误而不是空结果（避免探测）。

## 4. 异常与响应

- 统一包装 `ApiResponse<T>`（success / message / data）；业务校验失败抛 `IllegalArgumentException`（400），未认证 401，无权限 403，资源不存在 404/业务错误；
- `GlobalExceptionHandler` 统一转 JSON，不把内部堆栈返回给前端；
- 工具内异常要捕获并返回「工具执行失败」文本给模型，不要让异常打断整个对话（由 `AgentService` 兜底降到下一个引擎）。

## 5. 测试规范

| 类型 | 方式 | 例子 |
| --- | --- | --- |
| 单元 | JUnit 5 + Mockito | `AgentServiceTest`（12）、`MockAgentBrainTest`（10）、`ProfileServiceTest`（4） |
| 工具 | 直接构造工具实例 + mock service | `KnowledgeToolsTest`、`NoteToolsTest`、`UtilityToolsTest` |
| 冒烟 | `@SpringBootTest` + H2 | `ApplicationSmokeTest` |
| 架构 | ArchUnit | `ArchitectureTest`（5 条规则） |

- 测试**不得依赖真实 API Key**：默认走 `MockAgentBrain` / Mock 向量；
- 断言模型相关行为时，断言**契约**（是否调用了工具、steps/sources 是否包含、是否降级），不要断言自然语言回答的具体措辞。

## 6. PR 自检清单

- [ ] `cd server && mvn test` 全绿（含 ArchUnit）
- [ ] 新工具：在 `agent.tool` 里、无状态、写 `AgentTrace`、描述写清何时调用、补工具测试
- [ ] 无 Key 环境下新功能仍可用（降级到本地引擎）
- [ ] 会话/知识库/文档访问都做了权限与归属校验
- [ ] 对外行为变更同步 `openspec/specs/`
- [ ] controller 里没有 repository 调用、没有内部 DTO 类
