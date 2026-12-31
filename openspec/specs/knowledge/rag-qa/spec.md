# 知识库 RAG 问答 Specification

## Purpose

基于知识库的检索增强问答：权限校验、语义检索、带来源引用的回答、会话历史（同步与 SSE 流式）。

## Requirements

### Requirement: 知识库访问权限

系统 SHALL 按知识库权限控制访问：属主（OWNER）可读写、授权用户按 EDITOR / VIEWER 区分；无权限用户 SHALL 被拒绝访问该知识库及其文档/问答。

#### Scenario: 非授权用户访问

- GIVEN 知识库 K 属于用户 A
- WHEN 用户 B 访问 K 的问答或文档
- THEN 返回无权限错误

#### Scenario: VIEWER 只读

- GIVEN 用户 B 对知识库 K 只有 VIEWER 权限
- WHEN B 尝试上传/删除文档或修改知识库
- THEN 返回无权限错误
- AND B 可以读取与问答

### Requirement: 检索增强问答与来源引用

系统 SHALL 在问答时从当前知识库（或指定的一组知识库）检索最相关的切片，基于检索结果生成回答，并在响应中附带来源引用（文档与切片）。未检索到任何相关片段时 SHALL 明确告知没有找到相关资料，而不是编造来源。

#### Scenario: 命中文档

- GIVEN 知识库中有内容相关的文档
- WHEN 提问
- THEN 回答附带至少一条来源引用，指向命中的文档切片

#### Scenario: 无相关资料

- GIVEN 知识库为空或与问题无关
- WHEN 提问
- THEN 返回「未找到相关资料」类回答，且来源列表为空

#### Scenario: 多知识库问答

- GIVEN 用户指定多个自己可访问的知识库
- WHEN 发起问答
- THEN 检索覆盖这些知识库并合并来源

### Requirement: 问答会话

系统 SHALL 为 RAG 问答维护会话与消息历史：创建会话（记录所属用户与知识库）、追加消息、按会话查询历史、删除会话；会话只能由所属用户访问。

#### Scenario: 会话历史

- GIVEN 用户在知识库上发起过问答
- WHEN 查询该会话历史
- THEN 返回按时间正序的用户问题与助手回答

#### Scenario: 流式回答

- GIVEN 前端以 SSE 方式发起问答
- WHEN 服务端生成回答
- THEN 按事件流逐步返回内容并最终给出完成事件
