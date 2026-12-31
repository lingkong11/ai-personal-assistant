# 文档接入 Specification

## Purpose

知识库文档的上传、解析、切片、向量化与删除（含无 API Key 时的 Mock 向量）。

## Requirements

### Requirement: 上传与异步处理

系统 SHALL 接收文档上传（PDF / Word / Excel / Markdown / TXT / HTML），保存文件后异步完成解析、切片与向量化，并更新文档状态与切片数量。

#### Scenario: 上传并处理成功

- GIVEN 用户对知识库有写权限
- WHEN 上传一个 PDF 文档
- THEN 文档被保存，最终状态为处理完成，切片数与切片内容可查询

#### Scenario: 不支持的格式

- GIVEN 上传文件类型不在支持列表
- WHEN 调用上传
- THEN 返回参数错误（400），不保存文档

#### Scenario: 无 API Key 的向量化

- GIVEN 未配置 Embedding API Key
- WHEN 上传文档
- THEN 使用 Mock 向量完成切片向量化，文档可用（检索效果不代表真实模型）

### Requirement: 删除文档

系统 SHALL 在删除文档时同时清理其切片与向量数据；无写权限的用户不能删除。

#### Scenario: 属主删除

- GIVEN 文档存在
- WHEN 属主删除该文档
- THEN 文档与其切片、向量数据都被移除

#### Scenario: VIEWER 删除

- GIVEN 用户只有 VIEWER 权限
- WHEN 尝试删除文档
- THEN 返回无权限错误，文档保留
