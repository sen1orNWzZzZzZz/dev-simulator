# ADR-001：CheckEngine 与作者验证运行时重构（P0 决策冻结）

- 状态：**Accepted（2026-08-27 用户批准开工；P1 已落地）**
- 日期：2026-08-24
- 基线：`main@af1c6cc`
- 关联 RFC：`docs/Dev-Simulator-CheckEngine与作者验证运行时重构设计.docx`（本 ADR 将其冻结为可执行决策）
- 关联：[[ADR-002]]（答疑 Agent 读取的检查证据由本决策的 CheckRun 承载）

## 1. 决策总纲

> **课程语义归作者；安全执行与最终状态归平台。**

平台不再为每类课程实现专用 Checker。作者随不可变任务包交付验证程序；CheckEngine 重构为无课程语义的验证编排器，只负责编排、隔离、幂等、证据与状态推进。

## 2. 正式决策（D1–D10）

### D1 责任边界
课程作者负责：场景、输入、阈值、fixture、诊断文案、验证脚本。
平台负责：镜像白名单、资源上限、网络、超时、输出钳制、秘密、幂等、状态机、审计。
CheckEngine 代码中**禁止出现课程分支**（如 `if (scenario == cache-penetration)`）。

### D2 验证能力双轨
- 保留现有 8 种基础 Checker（`command.exists` 等），`@1` 行为不变，作为低成本原子能力；
- 新增**唯一**通用复杂验证入口 `task.test@1`；不再新增任何课程专用 Checker。

### D3 第一阶段 Runner 形态：固定 Runner 镜像 + 作者脚本
- 仅允许平台能力目录中的固定 Runner 镜像（首期 Python 3.12，后续增 k6/Node），作者提交脚本 + 锁定依赖；
- 作者自带 OCI Verifier 镜像**推迟到 P5**（签名、扫描、作者分级完成后）；
- 首期作者全部为内部受信人员；未知第三方只能用声明式基础 Checker。

### D4 CheckRun 聚合（取代 V3 的唯一键放宽）
- 新增 `check_run` 表：一次触发一等公民，`unique(task_instance_id, command_id)`；
- `check_execution` 降级为 CheckRun 子记录（`check_run_id` 外键），不再把 commandId 复制成多条幂等记录；
- CR 整改中 V3 迁移放宽的 `uk_check_command(task_instance_id, command_id, check_key)` 由本聚合**取代**，迁移时回填 synthetic CheckRun（历史行允许 check_run_id 为空、只读）；
- CheckRun 状态机：`QUEUED/RUNNING/PASSED/FAILED/ERROR/TIMEOUT/CANCELLED`，带 `lock_version` 乐观锁与 `plan_json` 计划快照。

### D5 CheckEngine 重构为编排器
目标模块（`runtime/application/checks/`）：
`CheckCommandService`（短事务命令接收）→ `ValidationPlanCompiler`（不可变计划）→ `ValidationExecutor`（SPI：`NativeCheckerExecutor` / `TaskRunnerExecutor`）→ `CheckResultPersister`（结果事务）→ `StepCompletionService` / `FinalCheckService`。
`CheckRunWorker` 承载耗时执行，**Docker/网络调用期间不持有数据库事务**。

### D6 事务模型
- 事务 A：校验命令 → 建 CheckRun(QUEUED) → 步骤 CHECKING → outbox；
- 事务外：创建 Verifier → 执行 → 收报告 → 销毁；
- 事务 B：锁 CheckRun/Step → 存 execution/evidence → 条件求值 → 状态推进 → outbox；
- Worker 崩溃：Reaper 把超时 RUNNING 标 ERROR，允许同一 CheckRun 重试**基础设施**执行；不得增加学生失败次数。

### D7 整包不可变摘要
发布 digest 覆盖：`task.yaml` + `workspace/starter/**` + `checks/**` + `fixtures/**` + `tests/task-test.yaml` + Runner 镜像 digest。按排序后相对路径 + 文件 SHA-256 + Runner digest 计算 package digest；发布后任何变化必须生成新 release。

### D8 TaskTestSuite 发布门禁
提交评审时真实执行作者测试套件：初始态必须失败 / 正确 fixture 必须通过 / 典型错误必须返回指定 diagnostic code / 同 seed 重跑稳定。全部通过才进 TESTED——TESTED 语义从"协议合法"升级为"作者验证程序已被反向验证"。门禁落地前，UI 与文档须标注 TESTED 当前仅为静态校验。

### D9 失败语义（沿用现有约定，扩展至 Verifier）
`FAILED` = 学生目标未达成；`ERROR`/`TIMEOUT` = 平台未能可靠判定，**永远不计学生失败**。Verifier 崩溃/OOM/报告缺失或非法 → ERROR；超时 → TIMEOUT；Evidence 超限 → 截断标记，严重时 ERROR。

### D10 兼容与 API 演进
- 无 `validation` 的旧 YAML 继续走 Native Checker；新旧可混合；
- 对外 API 保持同步响应结构；内部先引入 CheckRun，P2 再暴露 `202 + checkRunId` 异步接口；
- 现有 `GET /check-executions/{id}` 继续可用，逐步增加 `checkRunId` 字段。

## 3. 协议冻结：CheckContext v1 / CheckReport v1

### 3.1 CheckContext v1（平台 → Verifier，只读挂载 `/devsim/input/context.json`）

| 字段 | 类型 | 说明 |
|---|---|---|
| `specVersion` | string | 固定 `devsim.context/v1`，缺省或未知 → 拒绝执行 |
| `executionId` / `taskInstanceId` / `stepId` | string | 平台注入，作者代码不得伪造 |
| `case` | string | 对应 YAML `params.case` |
| `randomSeed` | int64 | 平台生成并落库，保证可复现 |
| `services` | map | 实例网络内 DNS 别名 → 地址（如 `workspace.baseUrl`） |
| `inputs` / `thresholds` | object | YAML params 透传；Schema 只限制大小/深度/键名/基础类型 |
| `deadline` | RFC3339 | 平台硬超时减安全余量 |

限制：总大小 ≤ 64 KiB；嵌套深度 ≤ 8；键名 `^[a-zA-Z0-9_.-]+$`。秘密经临时文件/受限 env 注入，**不进 context.json**。

### 3.2 CheckReport v1（Verifier → 平台，只写 `/devsim/output/report.json`）

| 字段 | 类型 | 说明 |
|---|---|---|
| `specVersion` | string | 固定 `devsim.check/v1` |
| `status` | enum | 仅 `PASSED` / `FAILED`（作者代码不得自报 ERROR/TIMEOUT，由平台判定） |
| `summary` | string ≤ 1024 | 面向学生的结论 |
| `expected` / `actual` | object | 结构化对照 |
| `diagnostics[]` | `{code, message}` | code 大写蛇形，供前端/答疑索引 |
| `evidence[]` | `{kind, summary, payload, sensitivity, redacted}` | sensitivity ∈ `PUBLIC`/`STUDENT_PRIVATE`；AUTHOR_PRIVATE 一律拒收 |

限制：report ≤ 256 KiB；单条 evidence payload ≤ 32 KiB，总附件 ≤ 1 MiB；超限时平台截断并标记。报告缺失/Schema 非法 → ERROR（不计学生失败）。

### 3.3 Verifier 容器契约
只读挂载 `/opt/task-checks`（作者代码）与 `/devsim/input`；唯一可写 `/devsim/output`（tmpfs，有大小上限）；root fs 只读；非 root + cap-drop ALL + no-new-privileges；只加入当前实例网络，默认无公网；固定 argv 入口（`/devsim/runner --entry ... --case ... --context ... --output ...`），**不接受 YAML 拼 Shell**；结束后强制删除并记入审计。

## 4. 威胁模型（冻结版）

| 威胁 | 影响 | 控制（落点） |
|---|---|---|
| 作者代码恶意/失控 | 控制面泄露、资源耗尽 | 作者分级（D3）、固定 Runner、实例网络隔离、资源钳制、无 Docker socket |
| 学生篡改验证程序 | 伪造通过 | checks 只挂 Verifier 不挂 workspace；发布 digest 校验（D7） |
| 并发测试偶发 | 误判学生 | 固定 seed、预热、容差；只重试基础设施错误，不重试业务失败 |
| Runner 依赖漂移 | 同版本结果变化 | 镜像 digest + requirements.lock + 整包 digest（D7） |
| 复杂执行阻塞 API | 请求超时、容量下降 | CheckRun + 异步 Worker + WS 进度（D6，P6 完整落地） |
| 多容器残留 | 磁盘/端口泄露 | ResourceManifest 全量登记、Saga 逆序补偿、Reaper 对账（含 Verifier 孤儿扫描） |
| 报告携带秘密 | 越权泄露 | CheckReport Schema 白名单、大小限制、敏感字段扫描、Evidence 服务端授权 |

## 5. 对现状偏差的处置（RFC §11 逐条裁定）

| 现状问题 | 处置 |
|---|---|
| CheckEngine 同步占 HTTP 线程 | P1 拆事务、P6 异步 Worker；CR 已加 120s 超时封顶作为过渡 |
| services 声明未编译到 ProvisionRequest | P4 落地；落地前发布校验对含 services 的任务包**拒绝发布**（消除"协议看似支持"差异） |
| restricted 网络近似 open | 同 P4；落地前 restricted 策略**拒绝发布** |
| TESTED 语义过强 | D8：门禁前 UI/文档标注"静态校验"，门禁后升级语义 |
| Outbox 写后即标 published | 独立 TODO（可靠 Publisher），不阻塞本改造 |
| WS token 在 URL query | 独立 TODO（短期 ticket），不阻塞 |
| 任务包服务端路径导入 | CR 已加 `DEVSIM_TASK_PACKAGE_ROOTS` 白名单；受控上传留待后续 |
| 多副本 leader 锁 | 独立 TODO（ShedLock），LeaseReaper/CheckRun Reaper 共用 |

## 6. RFC 待决策问题的裁定（§15）

1. **首期作者全部内部受信？** → 是（D3）。
2. **首期 Runner 语言？** → Python 3.12 先行，k6/Node 镜像作为第二个固定 Runner 在 P2 内评估。
3. **CheckRun API 是否 P1 就异步？** → 内部异步、外部兼容同步，P2 暴露 `202 + checkRunId`（D10）。
4. **隐藏验证代码教师可见？** → 作者与审核者可见，学生永不可见；Evidence sensitivity 服务端强制。
5. **作者验证如何观察数据库查询？** → 平台提供测试探针/隔离 metrics endpoint，不依赖学生可伪造的普通接口（P2 配套）。
6. **任务专用 OCI Runner 何时开放？** → 签名 + 扫描 + 审核 + 镜像仓库策略完成后（P5）。

## 7. 阶段与退出标准（采纳 RFC §10.2）

P0 本 ADR（退出：CheckContext/CheckReport Schema 评审通过）→ P1 CheckRun + Executor SPI（现有 Checker 全量回归）→ P2 固定 Runner + task.test（缓存三穿样例）→ P3 整包 digest + TaskTestSuite 门禁 → P4 多服务环境 + restricted 网络 → P5 供应链强化 → P6 异步 Worker + 恢复。

## 8. 验收标准

采纳 RFC §16 全部十条，逐条可测。其中本 ADR 补充强调：新增复杂课程验证**无需修改或重新发布 Runtime** 是本次重构的第一验收标准。
