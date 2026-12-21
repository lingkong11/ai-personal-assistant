# Day 14 · 准备 3 个演示（纯 RAG 问答 / Agent 工具任务 / 失败降级场景）

> 路线原文（第 3 周 Day 14）：**准备 3 个演示——纯 RAG 问答、Agent 工具任务、失败降级场景**，产出「演示脚本」。
> 第 3 周验收：**失败场景演示比成功场景更能体现工程能力；每个技术点能对应到具体模块。**
>
> 学习方式：今天**不写新 Java 类**——用 bash 脚本把前 13 天已落地的 `DemoServer` 接口编排成 3 个可复现演示。先实测通过，你在 `F:/WorkBuddy/day14-practice/` 亲手敲脚本、跑一遍、对着讲解词讲出来。
>
> 📖 深度解读见 [`深度解读-演示设计与技术点映射.md`](./深度解读-演示设计与技术点映射.md)（演示顺序设计原理 + 技术点→模块映射矩阵 + 失败演示说服力机理 + 面试话术）。**源码结论一律来自 sources.jar 解包与主工程真实代码，不凭记忆编。**

---

## 一、今天要拿到的东西

| 演示 | 脚本 | 复用接口 | 对应技术点 | 压轴证据 |
|---|---|---|---|---|
| ① 纯 RAG 问答 | `demo1-rag.sh` | `/ask` | 权限预过滤(D4) + 检索(D5) + 空结果兜底(D10) | 越权问薪资 → `RETRIEVAL_EMPTY` |
| ② Agent 工具任务 | `demo2-agent.sh` | `/apply` `/state` `/recover` | 强校验(D6) + 幂等落盘(D8) + 编排(D11) + HITL(D12) | 余额 **12 不是 9** |
| ③ 失败降级（压轴） | `demo3-failure.sh` | `/ask` 多 budget + `/apply` 超额 | Token 降级(D9) + 空结果兜底(D10) + 强校验(D6) | 降级三级 + 不静默 |

**为什么是这个顺序**：① 成功路径建立基线 → ② 写操作展示副作用与幂等 → ③ 失败降级压轴。路线明说"失败演示比成功更能体现工程能力"，所以把③放最后、讲最久。这是今天最核心的设计决策，深度解读第 1 节展开。

---

## 二、前置检查（今天依赖 Day13 的服务）

今天不需要新依赖——直接用 Day13 的 `DemoServer`（纯 JDK HttpServer + Jackson 3）。确认三样东西：

```bash
# 1. Day13 服务代码与 classpath 还在
ls F:/WorkBuddy/day13-practice/src/DemoServer.java
ls F:/WorkBuddy/day13-practice/cp.txt
ls F:/WorkBuddy/day13-practice/out/demo/DemoServer.class

# 2. curl 可用
curl --version | head -1

# 3. 18080 端口空闲（不能有遗留进程占着）
netstat -ano | grep :18080
# 有输出 → 先停掉那个 PID：taskkill //F //PID <PID>（Git Bash 用双斜杠）
```

> ⚠️ **我踩过的坑**：上一轮实测的 java 进程没停干净，占着 18080，新服务启动报 `BindException`，结果 curl 全打到旧进程上——看到"首次提交就幂等跳过、余额 12"的假象。**每次演示前先确认端口空闲**，否则你验证的是旧状态不是新代码。

---

## 三、建目录 + 4 个脚本

```bash
mkdir -p "F:/WorkBuddy/day14-practice"
cd "F:/WorkBuddy/day14-practice"
```

### 脚本 0：启动服务 `start-server.sh`

```bash
cat > start-server.sh << 'EOF'
#!/usr/bin/env bash
# Day14 演示公共前置：启动 Day13 联调服务（干净状态）
set -u
BASE="F:/WorkBuddy/day13-practice"
CP=$(cat "$BASE/cp.txt")

echo "===== 清理上次落盘（保证余额从 15 开始）====="
rm -f "$BASE/states/"*.json

echo "===== 检查 18080 端口 ====="
if netstat -ano 2>/dev/null | grep -q ":18080 .*LISTENING"; then
  echo "!! 18080 已被占用，请先停掉旧服务"; exit 1
fi

echo "===== 启动 DemoServer（另开终端跑演示脚本）====="
"D:/Install/JDK17/bin/java.exe" -Dfile.encoding=UTF-8 -cp "$BASE/out;$CP" demo.DemoServer
EOF
chmod +x start-server.sh
```

### 脚本 1：纯 RAG 问答 `demo1-rag.sh`

```bash
cat > demo1-rag.sh << 'EOF'
#!/usr/bin/env bash
# 演示 1 · 纯 RAG 问答（权限过滤 → 检索 → 空结果兜底）
set -u
BASE="http://localhost:18080"
step=0
n() { step=$((step+1)); echo; echo "----- 步骤 $step：$1 -----"; }
curl -s "$BASE/health" 2>/dev/null | grep -q "OK" || { echo "!! 先运行 start-server.sh"; exit 1; }
echo "==== 演示 1 · 纯 RAG 问答 ===="

n "制度问答：住宿费能报多少（命中）"
curl -s -G "$BASE/ask" --data-urlencode "q=住宿费报多少" --data-urlencode "budget=100" --data-urlencode "tenant=t1"
echo "【讲解】tenant=t1 可见 3 篇 PUBLIC；命中 c-hotel，degraded=false。成功路径。"

n "越权问题：总监薪资（t1 租户问薪资）"
curl -s -G "$BASE/ask" --data-urlencode "q=薪资" --data-urlencode "budget=100" --data-urlencode "tenant=t1"
echo "【讲解】薪资文档是 t2/HR_ONLY，被双过滤挡在检索池外 → RETRIEVAL_EMPTY 拒答。"
echo "        ★ Day4 底线「权限预过滤不可省」现场证据：宁可说没找到，也不泄露。"

n "知识库没有的问题：食堂几点开饭"
curl -s -G "$BASE/ask" --data-urlencode "q=食堂几点开饭" --data-urlencode "budget=100" --data-urlencode "tenant=t1"
echo "【讲解】无命中 → 跳过 LLM → 拒绝幻觉。省 token + 不编造。"

echo "==== 总结：读链路三道闸 = 权限预过滤(D4) → 检索(D5) → 空结果拒幻觉(D10) ===="
EOF
chmod +x demo1-rag.sh
```

### 脚本 2：Agent 工具任务 `demo2-agent.sh`

```bash
cat > demo2-agent.sh << 'EOF'
#!/usr/bin/env bash
# 演示 2 · Agent 工具任务（强校验 → 幂等落盘 → 崩溃恢复）
set -u
BASE="http://localhost:18080"
step=0
n() { step=$((step+1)); echo; echo "----- 步骤 $step：$1 -----"; }
curl -s "$BASE/health" 2>/dev/null | grep -q "OK" || { echo "!! 先运行 start-server.sh"; exit 1; }
echo "==== 演示 2 · Agent 工具任务（前置：服务刚启动，余额=15）===="

n "提交申请：请假 3 天（15 → 12）"
curl -s -G "$BASE/apply" --data-urlencode "session=demo-s1" --data-urlencode "days=3"
echo "【讲解】强校验(1~20通过) → 扣余额 → 落盘 checkpoint。对应 Day6/Day8。"

n "重复提交：同 session 同参数（网络重试模拟）"
curl -s -G "$BASE/apply" --data-urlencode "session=demo-s1" --data-urlencode "days=3"
echo "【讲解】幂等键 tool#argsHash 命中 → IDEMPOTENT_SKIP，余额仍 12。"

n "查看落盘状态"
curl -s -G "$BASE/state" --data-urlencode "session=demo-s1"; echo
echo "【讲解】JSON 有 completedCalls(幂等键)+currentStep+intermediateResults+status = Day8 落盘。"

n "崩溃恢复续跑（余额应仍 12，不是 9）"
curl -s -G "$BASE/recover" --data-urlencode "session=demo-s1"
echo "【讲解】★ 跳过 1 个已完成调用，余额 12 而非 9。没幂等就会再扣一次变 9。硬证据。"

n "强校验拦截：请假 100 天"
curl -s -G "$BASE/apply" --data-urlencode "session=demo-s2" --data-urlencode "days=100"
echo "【讲解】超 1~20 → VALIDATION_FAILED，未落库、余额零影响。框架挡不住业务值(Day6)。"

echo "==== 总结：写链路四道闸 = 强校验(D6) → 幂等落盘(D8) → 恢复跳过(D8) → 审批(D12) ===="
EOF
chmod +x demo2-agent.sh
```

### 脚本 3：失败降级场景（压轴）`demo3-failure.sh`

```bash
cat > demo3-failure.sh << 'EOF'
#!/usr/bin/env bash
# 演示 3 · 失败降级场景（压轴：失败演示比成功更体现工程能力）
set -u
BASE="http://localhost:18080"
step=0
n() { step=$((step+1)); echo; echo "----- 步骤 $step：$1 -----"; }
curl -s "$BASE/health" 2>/dev/null | grep -q "OK" || { echo "!! 先运行 start-server.sh"; exit 1; }
echo "==== 演示 3 · 失败降级场景（压轴）===="

n "降级1：预算充足（degraded=false）"
curl -s -G "$BASE/ask" --data-urlencode "q=住宿费报多少" --data-urlencode "budget=100" --data-urlencode "tenant=t1"
echo "【讲解】40 tokens < 100，全保留，degraded=false。基线。"

n "降级2：砍低相关保高相关（仍有答案）"
curl -s -G "$BASE/ask" --data-urlencode "q=住宿费 年假 餐补" --data-urlencode "budget=60" --data-urlencode "tenant=t1"
echo "【讲解】105 tokens > 60：按相关性降序从低到高砍。砍 c-meal/c-leave 保 c-hotel，degraded=true 仍有答案。"

n "降级3：放不下任何片段（跳过模型）"
curl -s -G "$BASE/ask" --data-urlencode "q=住宿费" --data-urlencode "budget=20" --data-urlencode "tenant=t1"
echo "【讲解】20 < 单片 40 → TOKEN_BUDGET_EXCEEDED，跳过模型。★ 绝不静默返回空，明确 degraded+reason。"

n "兜底：检索为空（拒绝幻觉）"
curl -s -G "$BASE/ask" --data-urlencode "q=totally_unknown_xyz" --data-urlencode "budget=100" --data-urlencode "tenant=t1"
echo "【讲解】无命中 → RETRIEVAL_EMPTY 拒答。对应 Day10 检索为空场景。"

n "兜底：越权（双过滤）"
curl -s -G "$BASE/ask" --data-urlencode "q=薪资" --data-urlencode "budget=100" --data-urlencode "tenant=t1"
echo "【讲解】敏感文档被双过滤挡住 → RETRIEVAL_EMPTY。安全底线验证。"

echo "==== 总结：降级三级 = 全量 → 砍低相关 → 跳过模型；每级 degraded 可观测，绝不静默 ===="
EOF
chmod +x demo3-failure.sh
```

敲完 `ls -la` 确认 4 个脚本都在、都有执行权限（`-rwxr-xr-x`）。

---

## 四、跑演示（顺序很重要）

**终端 A**（启动服务，前台运行）：

```bash
cd "F:/WorkBuddy/day14-practice"
bash start-server.sh
```

看到 `Day13 联调服务已启动 http://localhost:18080` 后，**终端 B** 按顺序跑：

```bash
cd "F:/WorkBuddy/day14-practice"
bash demo1-rag.sh       # ① 成功基线
bash demo2-agent.sh     # ② 写操作 + 幂等
bash demo3-failure.sh   # ③ 压轴失败降级
```

> **重跑规则**：演示②会扣余额、写落盘。要重跑演示②，先回终端 A 按 `Ctrl+C` 停服务，再 `bash start-server.sh`——它会清落盘、余额复位到 15。演示①③是只读/独立 budget，可随时重跑。

---

## 五、实测验收（脚本已在临时目录跑通，输出稳定）

我先把 3 个脚本全部实测过，输出与讲解词一致。关键锚点逐条对照：

**演示① 纯 RAG**
```
[权限预过滤] 可见 3 篇（含 tenant+PUBLIC 双过滤）
[结果] degraded=false reason=null          ← 住宿费命中，成功
[降级] degraded=true reason=RETRIEVAL_EMPTY ← 薪资/食堂：拒答，不编造
```

**演示② Agent 工具任务**
```
[执行] 写操作落地，余额 E1001=12          ← 15→12
[幂等] degraded=true reason=IDEMPOTENT_SKIP  余额 E1001=12（未变）
[恢复] 跳过 1 个已完成调用，余额 12（应为 12 而非 9）  ← 硬证据
[拦截] degraded=true reason=VALIDATION_FAILED days=100  ← 未落库
```

**演示③ 失败降级（压轴）**
```
预算100: 砍掉低相关=[] 保留=[c-hotel]  degraded=false
预算60:  砍掉低相关=[c-meal, c-leave] 保留=[c-hotel]  degraded=true 仍有答案
预算20:  TOKEN_BUDGET_EXCEEDED 跳过模型调用  ← 绝不静默返回空
```

**亲眼看这 3 个数/串，今天就算过了**：
1. 演示②恢复后余额 **12 不是 9**（幂等硬证据）
2. 演示③ `砍掉低相关=[c-meal, c-leave] 保留=[c-hotel]`（降级是"砍低相关"而非"直接不给"）
3. 越权问薪资 → `RETRIEVAL_EMPTY`（权限预过滤不可省）

---

## 六、讲解词速查（每个演示 30 秒）

> **演示①**："读链路三道闸：先按 tenant+PUBLIC 权限预过滤，敏感文档根本不进检索池；再检索；无命中就拒答跳过 LLM。你看问薪资直接 RETRIEVAL_EMPTY——这是 Day4 不可省的底线，宁可说没找到也不泄露。"

> **演示②**："写链路四道闸：强校验挡非法值，幂等键 tool#argsHash 防重复，落盘存断点，恢复时跳过已完成调用。最关键是这个数——提交后恢复余额是 12 不是 9，证明没重复扣款。这就是 Day8 状态落盘不可省的证据。"

> **演示③**（压轴，讲最久）："失败演示比成功更能体现工程能力。看 Token 降级三级：预算够全给；预算中等先砍最不相关的片段、高相关仍出答案；预算太低一个都放不下就跳过模型——每级都标 degraded 和 reason，绝不静默返回空。再加检索为空、越权两种兜底，都是拒答不编造。所有失败收敛到统一的 Decision(answer, degraded, reason)，可观测。"

---

## 七、代码落点与验收复盘

| 内容 | 落点 |
|---|---|
| 3 演示脚本 + 启动脚本（实测参考） | `F:/WorkBuddy/.tmp-orca/day14-demo/*.sh` |
| 用户亲手敲的目录 | `F:/WorkBuddy/day14-practice/` |
| 演示依赖的服务 | `server/src/main/java/com/ai/kb/agent/demo/DemoServer.java`（Day13 已提交） |
| 技术点→模块映射 | 见深度解读第 2 节映射矩阵（含 file:line） |

## 排错复盘（预期踩坑）

1. **服务启动报 BindException**：18080 被上次遗留 java 进程占用 → `netstat -ano | grep :18080` 找 PID，`taskkill //F //PID <PID>`（Git Bash 双斜杠）。我实测踩过，导致 curl 打到旧进程出现"首次就幂等"的假象。
2. **演示②余额对不上（不是 15 起）**：之前跑过扣了余额 → 停服务重跑 `start-server.sh`（会清落盘复位）。
3. **curl 输出中文乱码/挂起**：终端编码要 UTF-8；`sendResponseHeaders` 用字节数非字符数（Day13 已修）。
4. **脚本没执行权限**：`chmod +x *.sh`，或用 `bash demo1-rag.sh` 显式调用。
