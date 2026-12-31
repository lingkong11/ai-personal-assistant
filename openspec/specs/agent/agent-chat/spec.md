# Agent 对话 Specification

## Purpose

Agent 对话：多轮会话、工具调用（知识库 / 笔记 / 工具）、工具调用轨迹与来源引用、推理引擎选择与降级。

## Requirements

### Requirement: 多轮对话与会话持久化

系统 SHALL 为每个用户保存 Agent 会话与消息；首次对话（不带 `conversationId`）自动创建会话并以首条消息生成标题；后续对话带 `conversationId` 续接，并把最近 10 条历史消息作为上下文；用户只能访问自己的会话。

#### Scenario: 新会话

- GIVEN 用户 U 已登录
- WHEN 调用 `POST /api/agent/chat` 且不带 `conversationId`
- THEN 创建一个新会话，保存 USER 与 ASSISTANT 两条消息，返回 `conversationId` 与回答

#### Scenario: 续接会话带上下文

- GIVEN 会话已有历史消息
- WHEN 带 `conversationId` 再次对话
- THEN 引擎收到按时间正序的最近至多 10 条历史消息

#### Scenario: 空消息

- GIVEN 请求消息为空白
- WHEN 调用对话接口
- THEN 返回参数错误（400），不创建会话

#### Scenario: 访问他人会话

- GIVEN 会话属于用户 A
- WHEN 用户 B 用该 `conversationId` 对话或查询消息
- THEN 返回「会话不存在或无权访问」

### Requirement: 工具调用与轨迹

系统 SHALL 让 Agent 自主调用可用工具（列出/检索知识库、笔记增删查、当前时间、四则运算），并在响应中返回 `steps`（工具名、入参、结果、耗时）与 `sources`（命中的文档片段来源）以便回放与审计。

#### Scenario: 知识库检索工具

- GIVEN 用户询问与其文档相关的问题
- WHEN Agent 调用知识库检索工具
- THEN 响应 `steps` 中出现该工具调用及结果
- AND `sources` 列出命中的文档片段（含文档/知识库标识）

#### Scenario: 算术与时间工具

- GIVEN 用户提问「1+2*3」或「现在几点」
- WHEN Agent 调用对应工具
- THEN 返回计算结果/时间，并记录在 `steps`

### Requirement: 推理引擎选择与降级

系统 SHALL 按固定优先级选择可用推理引擎：配置了大模型 API Key 时用大模型引擎，否则用本地规则引擎（Mock）；大模型引擎调用失败（网络/额度/Key 无效）时 SHALL 自动降级到下一个可用引擎，仍返回回答；全部引擎不可用或失败时返回服务器错误。

#### Scenario: 无 Key 自动使用本地引擎

- GIVEN 未配置大模型 API Key
- WHEN 调用 Agent 对话
- THEN 使用本地规则引擎并可调用同一批工具，响应 `mode` 为本地引擎名称，不返回 5xx

#### Scenario: 大模型失败自动降级

- GIVEN 大模型引擎可用但本次调用抛异常
- WHEN 调用 Agent 对话
- THEN 自动尝试下一个可用引擎并返回回答

#### Scenario: 没有可用引擎

- GIVEN 所有引擎都不可用
- WHEN 调用 Agent 对话
- THEN 返回错误（不产生 ASSISTANT 回复消息）
