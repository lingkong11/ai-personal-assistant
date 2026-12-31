# Proposal

## Why

仓库已具备 Agent 工具调用、RAG 问答、三级权限与本地引擎降级（58 个测试），但：

- 没有 SDD 规格（行为契约只在 README / PRD 里）；
- `ProfileController` 直接注入 `UserRepository` 并写业务（邮箱查重、改密），`KnowledgeBaseController` / `NoteController` 把 DTO 定义成 controller 的内部类，分层边界不清晰；
- 没有架构规则守护，后续改动容易把 repository 调用写回 controller。

本次变更：建立 SDD 基线规格与学习型文档，做最小分层收敛并用 ArchUnit 固化。

## What Changes

- 新增 `openspec/` 基线：`agent/agent-chat`、`knowledge/rag-qa`、`knowledge/document-ingest` 三个 capability 规格。
- `ProfileController` 的业务逻辑（查资料/改资料/改密码）下沉到新的 `ProfileService`；controller 只做转发。
- 把 controller 内部 DTO（`KnowledgeBaseVO`、`GrantPermissionRequest`、`CreateNoteRequest`）移到 `dto` 包。
- 引入 ArchUnit（test scope）+ `ArchitectureTest`（5 条规则）：controller 不依赖 repository、service 不依赖 controller、repository 不依赖 service、`agent.tool` 不直接依赖 controller/repository、顶层类命名约定。
- 补 `ProfileServiceTest`（4 例）。
- 文档：`docs/DESIGN.md`、`docs/ARCH-SPEC.md`、`docs/cases/C1–C3`、README 更新。

## Capabilities

纯重构 + 文档 + 测试（行为不变），`.openspec.yaml` 标记 `skip_specs: true`；三个 capability 规格是**现有行为的基线**。

## Impact

- 行为：不变（接口路径、响应结构不变）。
- 代码：新增 `ProfileService`；`ProfileController` 精简；3 个 DTO 迁移到 `dto` 包；新增 `ArchitectureTest`、`ProfileServiceTest`。
- 依赖：`server/pom.xml` 加 `archunit-junit5:1.3.0`（test）。
