# C3 引擎降级（无 Key 也要能用）

## 场景（业务里发生了什么）

本地开发、CI、演示环境**没有 DashScope API Key**；生产环境偶尔模型调用超时/额度用尽。
如果「没 Key 就 500」「模型挂了整个助手不可用」，开发没法跑、CI 没法测、演示当场翻车。

## 问题（为什么会坏）

- 在 `AgentService` 里写死 `new ChatClient(...)`：无 Key 启动失败 / 调用抛异常；
- 只有「有模型」和「报错」两态：没有兜底；
- 降级只是「返回一句固定文案」：不调工具、没有 steps，轨迹/来源全空，前端没法展示；
- 引擎选择散落在 controller / service 多处，改优先级要改多处。

## 方案对比

| 方案 | 优点 | 缺点 | 结论 |
| --- | --- | --- | --- |
| 无 Key 直接抛错 | 简单 | 开发/CI/演示不可用 | ❌ |
| 配置开关强制 Mock | 可切 | 人工切换、容易忘 | ❌ |
| **`AgentBrain` 列表 + `available()` + 调用失败逐个尝试** | 自动选择、失败自动降级、无 Key 可跑通同一批工具 | 降级静默（仅日志），要返回 `mode` 让调用方知道 | ✅ 采用 |

## 实现

- `AgentBrain`：`available()`、`respond(AgentContext)`、`name()`。
- `SpringAiAgentBrain`（`@Order(1)`）：`available()` 看 `DASHSCOPE_API_KEY` 是否配置（`DashScopeKeyPresentCondition`）；`respond` 走 ChatClient + 工具。
- `MockAgentBrain`（`@Order(2)`）：`available()` 恒 true；本地规则引擎——按关键词识别意图（知识库/笔记/时间/算术），调用**同一批工具**（`KnowledgeTools` / `NoteTools` / `UtilityTools`），把工具结果与 `AgentTrace` 拼成回答。
- `AgentService.chat` 的引擎循环：
  ```java
  for (AgentBrain candidate : brains) {          // 已按 @Order 排好
      if (!candidate.available()) continue;
      try {
          trace.clear();
          answer = candidate.respond(ctx);        // 成功即返回
          brain = candidate;
          break;
      } catch (Exception e) {
          log.warn("引擎 {} 失败，尝试降级", candidate.name(), e);   // 失败 → 试下一个
      }
  }
  if (answer == null) throw new IllegalStateException("所有 Agent 推理引擎均不可用或调用失败");
  ```
  `finally { trace.clear(); }` 防止轨迹残留到下一个请求。
- 响应带 `mode`（最终使用的引擎）与 `model`；前端/日志能区分「真模型」与「本地兜底」。
- ArchUnit / 单测：`AgentServiceTest` 覆盖「无可用引擎抛错」「选第一个可用引擎」「第一个抛异常降级到下一个」。

## 验证

```bash
cd server && mvn test -Dtest='AgentServiceTest,MockAgentBrainTest,ApplicationSmokeTest'
```

| 用例 | 结果 |
| --- | --- |
| 没有可用引擎 → 抛 `IllegalStateException`，不写 ASSISTANT 消息 | ✅ `AgentServiceTest.chat_noAvailableBrain_throws` |
| 多个引擎可用 → 选第一个 | ✅ `chat_picksFirstAvailableBrain` |
| 第一个引擎抛异常 → 自动尝试下一个并返回回答 | ✅ `chat_fallsBackToNextBrainWhenFirstThrows` |
| 无 Key 环境（测试默认）对话可用、可调工具、有 steps | ✅ `MockAgentBrainTest`（10 例）+ `ApplicationSmokeTest` |
| 规则引擎对时间/算术/笔记/知识库意图都走对应工具 | ✅ `MockAgentBrainTest` |

## 边界（不适用的场景、代价）

- **降级静默**：只有日志 warn + 响应 `mode`；前端没有醒目提示「这是本地兜底」，用户可能以为是大模型回答。
- 没有超时控制：大模型调用卡住 30s 才失败降级（配置里 `llm.timeout-ms` 未真正接入）——需要给模型调用加超时/重试/熔断。
- 规则引擎的能力有限（关键词匹配），复杂问题答不了；它不是「小模型」，只是可用性兜底。
- 只在 `AgentService` 的对话链路做了降级；RAG 问答的 LLM 调用降级走的是另一套（`LlmService`/Mock 策略），两套策略不统一。
- 没有对「降级率」打指标（多少次请求用了 Mock）。

## 思考题

1. 为什么「降级到 Mock」也要调用同一批工具、产出 steps/sources？只返回固定文案有什么问题？
2. 如果模型调用挂起 30 秒，「逐个尝试」的降级会有什么问题？超时应该设在哪一层？
3. 怎么让调用方/前端明确知道「这是降级结果」？`mode` 字段够吗？
4. 如果新增第三个引擎（比如本地小模型），要改哪些地方？`@Order` 的优先级怎么定？
