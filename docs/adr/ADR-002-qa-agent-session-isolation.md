# ADR-002：沙箱答疑 Agent 与多任务 Session 隔离（P0 决策冻结）

- 状态：**Accepted（2026-08-29 用户批准推进；P1–P5 已落地）**
- 日期：2026-08-24
- 基线：`main@af1c6cc`
- 关联 RFC：`docs/Dev-Simulator-沙箱答疑Agent与多任务Session隔离设计.docx`（本 ADR 将其冻结为可执行决策）
- 关联：[[ADR-001]]（答疑读取的检查证据由 CheckRun 承载；本 ADR 不阻塞 ADR-001，P1 事件采集可并行）

## 1. 决策总纲

> **一个受限 Agent Runtime 服务多个任务实例；每个实例使用独立 session。Agent 只读任务与脱敏操作证据，只负责答疑、解释和提示，不执行或代做。**

能力边界靠**工具权限**保证，提示词只做补充。Agent、模型或会话存储故障**不影响**终端、CheckEngine 与任务状态机。

## 2. 正式决策（D1–D9）

### D1 固定身份与教学边界
- 前端首次打开与每次新 session 首条消息固定展示身份声明（文案见 §3），同时写入平台 system policy，**任务作者不可覆盖**；
- 提示阶梯四级（conceptual/diagnostic/operational/solution）与现有 `Hint.level` 对齐；**平台默认封顶 diagnostic**；`solution` 必须作者显式内容 + 平台级课程策略开关 + 达到尝试阈值，模型不得自行还原隐藏答案；
- 每轮最多推进一个关键诊断假设；产品层不提供"自动修复/一键执行"按钮。

> **P4 实施注记（2026-08-30，策略闭环落地裁定；对应 §7 退出标准"P4：代做与隐藏答案测试通过"）**：
> 1. **阶梯解析集中于 `QaPolicyService.resolve`（唯一策略源）**：`QaHintLevel` 枚举定序 conceptual<diagnostic<operational<solution；平台封顶 diagnostic，`devsim.qa.policy.operational-allowlist`（release digest 白名单，默认空）提升至 operational（§21.2 裁定 1）；作者 `behavior.maxHintLevel` 只许收窄（min 语义），不得扩大平台权限。快照 `currentStep.allowedHintLevel+hints`（RFC §8 既有字段做实）、Context Gateway `stepListNode`、`qa_turn.max_hint_level` 落库、双 harness 组段四处全部消费同一 resolve 结果；判定理由链（`platform-cap=…`、`solution-gate:blocked(…)` 等）随 EffectivePolicy 透出供审计与预览。
> 2. **solution 三重门配置形态**（缺一不升，§11"作者显式内容"落地）：平台开关 `devsim.qa.policy.solution-enabled`（默认 false）∧ 作者 `behavior.revealAnswerAfterAttempts` 阈值已声明且 `attemptCount >= 阈值` ∧ 该步存在 solution 级作者 hint。两个平台开关均走 application.yml/env，首期默认全关——solution 内容即使作者写足了阈值与内容也不出（e2e-p4 第 6 步实证）。
> 3. **输出 guard 在 Runtime 侧（`QaOutputGuard`），sidecar 不可信故扫描不放容器内**：三条规则——`QA-GUARD-HINT-LEAK`（未暴露 hint 内容指纹 contains 匹配）/ `QA-GUARD-ACTION-CLAIM`（声称代执行正则）/ `QA-GUARD-ANSWER-CLAIM`（声称完整答案正则）。命中语义（裁定）：泄漏的 completed **不进事件流**，以 failed{errorCode:`QA_POLICY_BLOCK`, policyBlock:true} 收口，轮次置 FAILED + `qa_turn.guard_rule` 落规则 ID（V8）。**不做降级别重生成**：RFC §17 为"可"项，当前双 harness 皆确定性（同输入必同出，重生成无意义），真实模型接入时再实现。已知限制：guard 扫终态完整消息，已流出 token 不可撤回——真实防线在数据面（未授权内容不进快照/工具结果），guard 是回归防线；token 级缓冲随真实模型评估。
> 4. **YAML 收紧（导入即拒，错误码语义化）**：schema behavior 加 `maxHintLevel` 枚举（仓库根与 runtime resources 两份同步）；`TaskSemanticValidator` 新增三条 error——`TASK_DEF_AGENT_EXECUTION_FORBIDDEN`（mayExecuteCommands=true，D1 首期强制 false）、`TASK_DEF_STRATEGY_DIRECT_FORBIDDEN`（direct 必须过平台开关，P4 不提供该开关）、`TASK_DEF_SOLUTION_HINT_WITHOUT_THRESHOLD`（有 solution hint 但无 revealAnswerAfterAttempts＝永远锁死的作者笔误）。计划中的第四条 warning（`TASK_DEF_REVEAL_THRESHOLD_UNUSED`）**撤销**：`ValidationIssue/ValidationReport` 无 severity 分级，任何 issue 都失败导入；而"有阈值无 solution hint"无害（三重门在缺内容时自然关闭），不值得为此引入 severity 机制。
> 5. **`step_instance.started_at`（V8）作为 `afterSeconds` when 条件的时钟**：首个 AVAILABLE→CHECKING 迁移时打点（markEngagedIfFirst，只写一次）；存量行 null → afterSeconds 视为不满足（保守方向，宁缺提示不越级）。作者预览中 afterSeconds 同样按不满足处理（纯定义侧模拟无实例时钟）。
> 6. **作者预览＝纯 API**（无前端页面）：`GET /api/admin/releases/{releaseId}/qa-preview?stepKey=&attempts=`（TASK_AUTHOR/TASK_REVIEWER/PLATFORM_ADMIN，student 403）；逐步返回 effectiveMaxLevel + reasons + eligibleHints + withheldHintCount，attempts 参数模拟失败次数验证递进。零新数据面，直接复用 QaPolicyService。
> 7. **拒答正则扩充（stub 与 rule_model.py 逐字对齐）**：新增 `隐藏检测|隐藏检查|隐藏用例|参考实现`（`参考答案|标准答案` 被既有`答案`词覆盖）；收窄措辞避免误伤"隐藏文件"类正常提问（两侧单测各带误伤防护用例）。eligible hints 非空时组段追加段五"作者提示（级别中文）：内容"（取最高级别一条）。
> 8. **cancel 竞态修复（e2e-p3-harness http 回归捕获，P4 轮次守卫改动引入的并发面回归）**：原 cancel 顺序"先 harness.cancelTurn 断流、后落终态"留出窗口——runner 被关流唤醒时轮次仍 RUNNING，被误判"无终态协议违约"抢着置 FAILED（cancel 返回 FAILED/QA_HARNESS_ERROR）。修复：`QaTurnService.cancelTurn` 先 append cancelled + CAS CANCELLED、再断流（断流本身 best-effort 语义不变）；`QaTurnRunner` 无终态分支尊重缓冲终态（append 被丢弃即说明取消已先行落终态，静默收尾不再回写 FAILED）。runner 兜底 catch 日志补堆栈。
> 9. **验收素材**：redis 任务包 install-redis 步补 conceptual/diagnostic/solution 三级 hints（版本升 1.3.0，开发库 1.0.0–1.2.0 已被历史导入占用；按内容 digest 幂等，同版本不同内容拒绝导入）。e2e-p4-policy.sh 九步全绿（stub）；回归：201 Java 单测、20 sidecar python 单测、e2e-p2-qa(stub)/e2e-p3-harness(http)/auth-smoke/ws-auth-smoke/e2e-m1/e2e-m2/e2e-p1-activity/npm build 全绿。

### D2 Session 模型与隔离不变量
- 业务唯一键 `(user_id, task_instance_id, agent_policy_version)`，DB 唯一约束；`harness_session_id` 为随机 UUID，不向 Agent 容器暴露用户/任务 ID；
- 懒创建（首次提问），同实例复用，切换实例换 session，任务 reset 产生新 session（旧 session 只读封存）；
- 实例身份一律由 Gateway/服务端注入，**模型不得传入或覆盖**；缓存键含 `taskReleaseDigest + taskInstanceId + activityCursor + policyVersion`；
- 每次调用先校验 taskInstanceId 所有权（沿用现有 WS/API 鉴权）。

### D3 DeepSeek Harness 隔离
- Runtime 不直接依赖 Harness SDK 类型，定义稳定端口：`QaAgentHarness.startTurn / cancelTurn / closeSession / health`；
- Harness 处于 Developer Preview：必须**锁定版本与容器 digest**，契约测试覆盖适配层，升级需演练且可回退；
- 专用 preset（`devsim-tutor.cordis.yml`）只装载：模型适配器（走平台 LLM Gateway）、持久 session、上下文注入、限轮 Agent loop、三只读工具、Guard；**明确不装载** shell/terminal/editor/web/subagent/jobs/workflow/scheduler/approval/任意代码执行。

### D4 只读工具协议（首期仅三个）
`get_task_context()` / `get_recent_operations(afterCursor?, limit?)` / `get_check_evidence(stepId?, latestOnly=true)`。
禁止通用 SQL/HTTP/文件路径/shell 参数。平台永久 deny：reference-answer、隐藏 checks/fixtures、作者验证源代码、平台内部数据库、Docker socket、宿主机路径、其他实例、凭据秘密、完整终端原始记录、任何写/执行/状态变更。白名单只读文件（`read_declared_text_resource`）推迟到第二阶段。

### D5 操作事件采集
- 新增追加式 `task_activity_event`（单调 cursor、实例边界、trust 分级），**不保存原始按键流**；
- 命令在 shell 执行边界采集（workspace 镜像内置只读 shell integration，preexec/precmd 或 OSC 133 → `/run/devsim/activity.sock`）；shell 事件标 `UNTRUSTED`，只用于答疑，永不用于评分；
- 入库前脱敏：含 token/password/Authorization/私钥/高熵值时只留命令类别 + 参数位置 + 摘要哈希；输出仅留脱敏后尾部 4–16 KiB；
- 交互式 TUI 只记"进入交互程序"，不猜内部操作。

> **P1 实施注记（2026-08-29，对 D5 采集通道的两处落地裁定）**：
> 1. **采集通道**：`/run/devsim/activity.sock` 改为"容器内 JSONL 文件（`/var/log/devsim-activity/events.jsonl`）+ 平台侧轮询回收"。理由：Windows 开发机（Docker Desktop）无法把宿主机 unix socket 绑定挂载进容器；不新增任何挂载面，复用既有 `SandboxExecutor` exec 通道做两段式 `mv/cat/rm` 回收，配合 `event_id` 唯一约束做到 crash-safe at-least-once。语义不变：shell 事件仍标 `UNTRUSTED`，只供答疑、永不评分；hook 内置于镜像（`/etc/devsim/activity-hook.sh`，DEBUG trap + PROMPT_COMMAND，每回车至多一条，整行取 `history 1`）。
> 2. **单调游标**：`task_activity_event.cursor` 用 `bigint generated always as identity`——本库首个 DB 生成列（既有约定全为应用生成 uuid）。理由：RFC 要求单调 cursor 做增量窗口，DB identity 是唯一不依赖应用协调的方案；append-only 表无回写，rollback 空洞对 `afterCursor >` 语义无害。时间线一律按 cursor 排序，`occurred_at`（UNTRUSTED 源可伪造）仅作展示。
> 3. 已知边界（UNTRUSTED 语义容忍）：学生可 `trap - DEBUG`/伪造/重写容器内缓冲文件；`HISTCONTROL=ignorespace` 前导空格命令不采集；容器销毁带走未收缓冲。`terminal.output.summary`（PTY 输出窗口）推迟到 P2 随 Terminal Broker 环形缓冲一起做。

### D6 上下文快照
每轮开始生成不可变 `QaContextSnapshot v1`（任务/当前步骤/最近检查/活动游标窗口/策略）；任务定义与终端数据视为**不可信内容**，以带类型 content block 注入，不拼进 system policy；生成期间任务状态变化不刷新当前轮快照。

### D7 故障语义与降级
Agent 超时/模型不可用/Harness 损坏/采集缺失/输出策略命中 → 按 RFC §17 表降级（静态 hints 兜底）；Agent 不得成为任务开始、检查、完成、回收的同步依赖；Runtime 启动时 Agent 健康检查失败只隐藏答疑入口并报警。

> **P5 实施注记（2026-09-01，可靠性落地裁定；对应 §7 退出标准"P5：worker 重启可恢复"）**：
> 1. **回放恢复兑现 P3 注记 8**：QA_TURN_LOST 从 interim 语义收敛为终态兜底——仅 stub 模式 / sidecar 已遗忘（events 404）/ sidecar 不可达时出现。http 模式下 Runtime 崩溃重启由 `QaTurnRecoveryService`（ApplicationRunner，先于 Web 就绪同步建齐事件缓冲，压缩 LOST 误判窗口）扫 RUNNING 轮次 → `ResumableQaAgentHarness.resumeTurn` 重挂 sidecar 已有轮次流（Last-Event-ID=0 全量回放，不重发 POST——scoped token 只存 hash 无法重放受理体）；sidecar 轮次内存缓冲保留完整事件序列且非终态永不驱逐，恢复零协议改动。`QaTurnRunner.run/resume` 共享同一执行尾（终态捕获 + TX-B 路由），零逻辑分叉；`QaTurnHandle` 扩展为 `(turnId, provider, model)`，TX-B 以 handle 值落库。
> 2. **恢复时刻快照重建的已知偏差（不改库）**：qa_turn 只存 snapshot hash，resume 按恢复时刻重建快照——context_snapshot_hash / cursor 区间反映恢复时刻而非发起时刻；tool-summary 是 Runtime 本地事件不在 sidecar 回放中，重挂后 seq 可能与原流错位（客户端整流重放、不逐条续传，无实际影响）。scoped token 过期后恢复轮次的工具调用 401 → rule_model 静默降级（既有行为）。
> 3. **QA reaper 从 P6 提前到 P5**（`QaTurnTimeoutSweeper`，`devsim.qa.sweep-interval-ms` 周期扫超龄 RUNNING）：跳过有活事件缓冲的轮次（活缓冲 = runner 线程/恢复正在跑，误杀代价大于漏杀；runner 横死但缓冲残留的活口由 sidecar 自身 turn 超时兜底）；命中即 failed{QA_TURN_TIMEOUT} + CAS 落 FAILED + best-effort 透传 cancel。P2 注记 4 的 begin 时 5min 孤儿清理保留为 UX 快路径，并统一改为 `markTerminalIfRunning` CAS（消除与 sweeper 的实体写乐观锁互踩）。
> 4. **运行时熔断 + 静态 hints 降级（D7 兜底落地）**：`ResilientQaAgentHarness`（@Primary + http 条件）包装 HttpQaAgentHarness 主路 + StubQaAgentHarness 兜底。只统计 startTurn 路径连接类失败（QA_UNAVAILABLE / QA_HARNESS_DISCONNECTED / QA_HARNESS_ERROR），**每个轮次至多计一次**（postTurn 受理失败与 consumeEvents 断流会对同一逻辑失败各报一次，FailureCountingSink 去重；受理失败后不再无谓重连消费），**health() 不计数**（前端轮询会抖动熔断器）；`devsim.qa.breaker.failure-threshold:3` 连败开断 → 新轮次走 stub 静态 hints，`cooldown-ms:60000` 后半开单轮真实试探，成功即闭合。mid-turn 断流不重路由（维持 FAILED 语义）。降级轮次 handle.provider=stub → `qa_turn.model_provider` 落 stub 真实值可审计；开断期 health() 返回 available=true + degraded 文案，前端零改动。
> 5. **限流（`QaRateLimiter`）**：60s 滑动窗口内存实现，per-user（10/min）+ per-session（5/min）双维度；begin 前 check、非重放受理后才 record（幂等重放不计数）；超限 429 QA_RATE_LIMITED + details.retryAfterSeconds；@Scheduled 5min 空闲键驱逐。**单副本语义**——多副本需外置存储（M4）；qa-turn executor 队列 32 即 RFC §14.1"共享 Runtime 被耗尽"项的全局公平队列承载。
> 6. **Worker 池机制（默认单 worker 部署；D9 既定方向落地）**：`QaWorkerRouter` 128 虚拟节点一致性哈希环按 harnessSessionId 亲和路由；worker 连败 3 次入不健康集合，新轮次迁移顺环下一健康 worker（会话经共享卷 JSONL 回放恢复，不复制内存对象），health 探测成功即复活（路由跳过不健康 worker，探测是唯一复活通道）；cancel 无映射时广播全部 worker（幂等，404 无害）。`devsim.qa.harness-workers` 逗号分隔，空 = 退化单 worker 零路由开销。sidecar 侧会话互斥用 **takeover**（受理新轮次前取消同 harnessSessionId 非终态旧轮次）而非 409——Runtime 是串行化权威，sidecar 只对齐不裁决（清扫器 CAS 置 FAILED 后慢轮次仍存活时，新轮次若被 409 则必死）。多副本部署 e2e 留 M4。
> 7. **sidecar 持久化收敛**：全终态 journal（completed/cancelled/failed 均落 JSONL，先于终态事件发出；旧记录无 status 视为 completed 兼容；坏行跳过容错）；启动 load_all 恢复会话视图（rule-v1 无状态，恢复数据不参与回答，供健康观测与跨重启历史）；/health 增强 `{storeWritable, restoredSessions, activeTurns}`（storeWritable 启动探针缓存）；终态轮次内存驱逐 `QA_AGENT_TURN_RETENTION_S=1800`（> Runtime 终态缓冲 10min），非终态永不驱逐（Runtime 重启重挂依赖活缓冲）。**已知限制**：Runtime 停机超过 retention 后，sidecar 已驱逐的成功轮次恢复时报 QA_TURN_LOST。
> 8. **验收素材**：`scripts/e2e-p5-reliability.sh` 七步全绿（http 模式，自管 runtime 18092 端口：崩溃强杀→启动恢复续跑 COMPLETED / sidecar 同卷重启 restoredSessions≥1 + JSONL 历史完整 / 429+retryAfterSeconds / 3 连败开断走 stub + cooldown 半开恢复 / 孤儿 RUNNING 清扫 QA_TURN_TIMEOUT）。回归：232 Java 单测、25 sidecar python 单测、e2e-p3-harness(http)/e2e-p4-policy(stub)/e2e-p2-qa/auth-smoke/ws-auth-smoke/e2e-m1/e2e-m2/e2e-p1-activity/npm build 全绿。

### D8 持久化与审计
`qa_session` / `qa_turn`（含 context_snapshot_hash、cursor 区间、policy_version、token 用量、finish_reason）/ `qa_tool_audit`（工具名、request_hash、resource_scope、decision）。审计**不保存模型隐藏推理**。数据分级：PUBLIC_TASK / STUDENT_PRIVATE / AUTHOR_PRIVATE（禁入模型）/ PLATFORM_SECRET（禁采集）。默认保留 30 天，支持按 session 精确删除。

> **P2 实施注记（2026-08-29，会话骨架落地裁定）**：
> 1. **同步 200 代替 RFC 的 202+streamUrl**：P2 stub Agent 进程内毫秒级返回，无流式必要；`POST /api/task-instances/{id}/qa/turns` 同步返回终态轮次（commandId 幂等重放语义不变，`replayed=true` 返回原轮次）。202+streamUrl、cancel 端点、EventSink 流式回调随 P3 真实 Harness 一起回归（ADR-001 D10"先同步后异步"先例）；`qa_turn` 已保留 `CANCELLED` 枚举值，P3 接入不改库。
> 2. **`qa_tool_audit` 推迟 P3**：stub 零工具调用，上下文证据由 `qa_turn.context_snapshot_hash` + cursor 区间承载，D8 审计意图未丢失。
> 3. **每 session 至多一个活跃轮次（409 QA_TURN_IN_PROGRESS）必须 TX-A 先提交 RUNNING 行**：单事务内 save→harness→置终态会让 RUNNING 行从不对其他事务可见，并发 insert 在部分唯一索引上阻塞后重检通过，409 形同虚设。落地结构对齐 CheckEngine 门面：`QaTurnCommand`(TX-A，saveAndFlush + DIVE→409) → 事务外快照+harness（D6/D7：事务内不触碰网络）→ `QaTurnCompleter`(TX-B)。
> 4. **孤儿 RUNNING 轮次的 interim 保护**：TX-A 提交后 JVM 崩溃 → 轮次停在 RUNNING 会永久 409 该 session；P6 reaper 前，`begin` 发现 RUNNING 超过 5 分钟先置 FAILED(`QA_TURN_ORPHANED`) 再放行。
> 5. **显式 stepKey 不属于实例返回 400 QA_STEP_UNKNOWN**（提示性参数而非资源寻址，与 check 触发的 404 区分）。观察角色（INSTRUCTOR/PLATFORM_ADMIN）读 QA session 推迟（P2 仅属主，loadOwned 404 模式）。
> 6. **快照 hash 确定性**：QaContextSnapshot 逐层 LinkedHashMap 构建（Jackson 不保证 HashMap 键序），sha256 落 qa_turn；单测断言同输入两次构建相等。`sessionView` 未提问过返回 200 空会话（sessionId=null），前端据此渲染身份声明块。

### D9 部署形态
Agent 运行于平台管理的受限 `qa-agent` 容器（非学生 workspace）：非 root、只读 root fs、cap-drop ALL、无 Docker socket、无宿主挂载、**不加入任何任务实例网络**；仅可访问 Context Gateway 与 LLM Gateway；session 存储独立加密卷。首期单 Gateway + 单 Harness worker，session 级互斥锁；扩容走 worker 池 + harnessSessionId 一致性哈希，跨 worker 迁移只能回放恢复。

> **P3 实施注记（2026-08-29，Harness 接入落地裁定；对应 §7 退出标准"P3：能力可证明只读、session 可证明隔离"）**：
> 1. **离线契约 sidecar 代替真实 DeepSeek Harness**：DeepSeek Harness 处 Developer Preview 且开发环境无模型 key（§5.4：开发默认不发外部）。`qa-agent` 以 **Python 零依赖（stdlib only）** 实现自有 HTTP/SSE 协议 + 确定性规则"模型"（组段逻辑逐字符移植 stub，两个 harness 模式下断言与行为完全一致）；stdlib 选择即 D3 供应链姿态的最优解——镜像零 pip 安装面。`model_client.py` 留 DeepSeekModelClient 插口（`DEEPSEEK_API_KEY` 存在才启用，离线不测）。协议全真（202/SSE/Last-Event-ID/cancel/health/tools），P4-P6 可直接复用同一 sidecar 形态。
> 2. **202/200 重放分流**：新轮次 → 202 `{qaSessionId, turnId, streamUrl}`；同 commandId 且**终态** → 200 完整 QaTurnView（`replayed=true`）；同 commandId 但 RUNNING → 202 同 streamUrl（客户端重挂事件流，不重复起轮次）。
> 3. **contextInfo 只随 started 事件下发，不进 202 body**：上下文摘要属于流的一部分（重挂 SSE 的客户端也能拿到），202 受理体保持最小。事件缓冲（QaTurnEventRegistry，per-turn ≤512 条、终态保留 10 分钟、15s 心跳）是唯一真相源，SseEmitter 只作扇出。
> 4. **cancel 返回 200 而非 RFC 的 202**：P3 规模下单 sidecar 同步取消（cancel → sidecar 置标志 + 本地强关消费流 → CAS 落 CANCELLED 均在一次请求内完成），无异步收尾必要；P5 worker 池化后若取消变异步，再评估回归 202。
> 5. **tool-summary 事件由 Runtime 网关直发，不经 sidecar 回传**：Context Gateway 每次工具调用在落 `qa_tool_audit` 的同一时刻写入该 turn 事件缓冲——**audit 与事件天然同刻一致**，协议少一条腿，sidecar 收到的 `tool-summary` 被 HttpQaAgentHarness 显式忽略。
> 6. **SSE 仅此路径放行 query token**：EventSource 不能设 Authorization header，`GET .../qa/turns/{id}/events` 放行 `?token=`（沿用 WS 握手 query token 先例，deploy README 已记为已知限制）；`TokenAuthFilter` 收窄匹配只认该单一路径。
> 7. **`/internal/qa-context/**` 只认 scoped token**：permitAll + 专用 `QaScopedTokenFilter`——无 token / 随机 token / **user token 一律 401**；token 生命周期 == turn 生命周期（sha256 落库 + 过期时间 + 仅 RUNNING 可解析，终态即隐式吊销）；实例身份只从 token scope 解析，模型/request body 永不提供（D2/D4 不变量）。
> 8. **QA_TURN_LOST**：Runtime 重启后事件缓冲消失但 DB 留有 RUNNING 轮次——SSE attach 发现缓冲不存在且轮次 RUNNING 时置 FAILED(QA_TURN_LOST) 并一次性发 failed 事件（终态轮次走 DB 一次性重放）。P5 回放恢复前此为显式语义而非静默挂起。
> 9. **三处 e2e 实测发现并修复的运行时缺陷**（均为 P3 测试计划捕获）：
>    - **Spring Security ASYNC 重派发拒绝**：SseEmitter.complete() 触发异步重派发，`OncePerRequestFilter` 在重派发时不重跑 → 无 SecurityContext → `anyRequest().authenticated()` 在响应已提交后拒绝（客户端表现为流永远等终态）。修复：SecurityConfig 首位 `dispatcherTypeMatchers(ASYNC).permitAll()`（初始 REQUEST 已完成鉴权，重派发无需二次）。
>    - **cancel 与 runner 终态回写乐观锁互踩 500**：cancel（HTTP 线程）与 runner 迟到 failBestEffort（qa-turn 线程）同时装载 RUNNING 行 → `StaleObjectStateException`。修复：`QaTurnRepository.markTerminalIfRunning` 原子条件更新（`update versioned ... where status='RUNNING'`，versioned 关键字自动 bump @Version），并发败者 0 行即 no-op；in-flight complete() 的迟到保存由 runner 捕获 + 缓冲 late-drop 兜底。
>    - **live 路径 SSE 终态后不收口**：emitter.complete() 原先只在重放路径调用，实时扇出的客户端收到 completed 后仍挂到超时。修复：缓冲 append 终态分支广播后统一 completeEmitters。
> 10. **熔断回退**：`devsim.qa.harness=stub|http` 双实现 `@ConditionalOnProperty`（stub 为 matchIfMissing 默认）；sidecar 不健康只置 `sessionView.available=false`（前端隐藏输入、历史只读），不阻塞启动、不影响主链路（D7）。e2e-p2-qa.sh 已改写为 202/SSE 契约并固定跑 stub 模式（降级路径回归），e2e-p3-harness.sh 跑 http 模式（十条步骤全绿：流式序列/重放/409+cancel/审计全 ALLOW/scoped-only 401/容器加固/docker inspect 只读证明/双 session 隔离/故障降级与恢复）。

## 3. 答疑边界声明（冻结文案）

> 我是答疑助手。我可以解释任务、分析你已经执行的操作和检查结果，并给出下一步排查思路；我不会替你操作沙箱、修改文件或直接完成任务。

可做/不可做矩阵采纳 RFC §4.2（解释/定位/提示/代码/状态五类），双层约束（能力层 + 策略层 + 产品层 + 审计层）按 RFC §4.4 全部落地。

## 4. 威胁模型（冻结版）

采纳 RFC §14.1 七项：提示注入（数据/policy 分层 + 无危险工具 + 输出扫描）、session 键错或缓存污染（服务端注入实例 ID + 复合缓存键 + 隔离测试）、命令历史含秘密（采集前 + 入模前双重脱敏）、生成完整答案（提示阶梯 + 泄漏规则 + 无隐藏答案上下文）、Harness 供应链变化（版本/digest 锁定 + SBOM + 插件 allowlist + 启动能力快照校验）、共享 Runtime 被耗尽（每用户/session 限流 + turn 超时 + 公平队列）、Agent 容器被攻陷（无 socket/挂载/多网络 + 短期 scoped token）。

## 5. RFC 待决策问题的裁定（§21.2）

1. **首期最高提示级别？** → 默认 **diagnostic**，课程白名单可提升 operational；solution 默认禁用。
2. **允许单条示例命令？** → 允许解释性、非最终答案的示例命令；永不提供一键执行。
3. **任务结束后 session 保留？** → 可继续阅读 30 天、可继续提问 24 小时。
4. **用户消息是否发往外部模型？** → 由部署与隐私策略决定，UI 必须明示；开发环境默认 stub Agent / 本地模型网关，不发外部。
5. **Python SDK sidecar 还是 JSON-RPC？** → Python SDK sidecar；对 Runtime 暴露自有 HTTP/事件协议（QaAgentHarness 端口）。
6. **同 release 新实例继承旧对话？** → 不继承；旧 session 只读可查看，标注"来自已结束实例"。

## 6. Harness 版本决策

P0 锁定**适配层契约**（D3 端口 + 事件映射），不锁定具体 Harness 版本；P3 接入前完成：版本与容器 digest 固定、SBOM、契约测试、回退方案（退回 stub/静态 hints）。若 Harness API 发生不兼容变更，适配层吸收，Runtime 核心模型不变。

## 7. 阶段与退出标准（采纳 RFC §20）

P0 本 ADR（退出：安全与教学负责人评审通过）→ P1 操作事件（Redis 示例可重建关键操作时间线）→ P2 会话骨架 + stub Agent + 前端面板（两任务隔离测试通过）→ P3 Harness 接入（能力可证明只读、session 可证明隔离）→ P4 策略闭环（代做/隐藏答案测试通过）→ P5 可靠性（worker 重启可恢复）→ P6 可控扩展（白名单文件、短生命周期 Probe）。

## 8. 验收标准

采纳 RFC §22 全部十条，逐条可测。补充强调两条第一验收标准：**能力集合可证明只读**（无执行/写入/Web/子 Agent/状态修改工具）；**跨 session 数据泄漏测试通过率 100%**。
