# Python Studio 后端接入

本次新增独立的 `studio` 与 `workspace` 后端模块，复用现有身份认证、租户、冻结制品、作者验证、审核发布与步骤验收。前端调用封装位于 `web/src/api/studio.ts`、`web/src/api/workspace.ts`；现有 Studio/IDE 页面仍需将本地状态与这些接口连接。

## 部署与验证

在仓库根目录执行：

```powershell
docker build -f deploy/images/python/Dockerfile -t simulator/python:1 .
python scripts/test_studio_backend.py
cd runtime
mvn package -DskipTests
mvn dependency:build-classpath -Dmdep.outputFile=target/studio-classpath.txt
cd ..
python scripts/e2e_studio.py --self-host
```

`--self-host` 使用一次性 PostgreSQL、独立 HTTP 端口和 `runtime/target/` 下的制品目录。测试结束回收数据库、应用进程及学员沙箱，结果写入 `runtime/target/studio-e2e-*/report.json`。不指定该参数时，通过 `--api` 指向开发环境；脚本会创建独立测试租户与课程版本。

新增迁移 `V21__studio_drafts.sql`。生产账号与现有数据库连接配置沿用项目部署设置。Python 镜像包含 Python 3.12 与 Jedi 0.19.2；编译时镜像必须已经存在于 Docker 主机，产物使用不可变的 `sha256` 镜像 ID。已有验证模块需要 `V17`、`V20` 及匹配的协议文件。

## 身份与草稿

请求使用现有 Bearer token 和 `X-Tenant-Id`，返回统一 `ApiResponse`。

| 方法与路径 | 请求 / 行为 |
| --- | --- |
| `GET /api/authoring/studio/drafts` | 当前租户、当前作者最近 100 份草稿 |
| `GET /api/authoring/studio/drafts/{id}` | `{draft, revision, updatedAt}` |
| `PUT /api/authoring/studio/drafts/{id}` | `{baseRevision, draft}`；首次保存使用 `baseRevision: 0` |
| `DELETE /api/authoring/studio/drafts/{id}?revision=N` | 仅删除指定版本 |
| `POST /api/authoring/studio/drafts/{id}:compile` | `{revision}`，返回 `{draftId, sourceRevision, release}` |

这些接口要求工作空间 `TASK_AUTHOR` 权限。数据库主键为 `(tenant_id, owner_id, draft_id)`，跨租户和其他作者均无法读取。更新与首次创建都由 PostgreSQL 比较版本；旧版本保存返回 `409 STUDIO_REVISION_CONFLICT`，详情含 `currentRevision`，客户端需重新读取并展示合并选择，不能静默覆盖。

草稿沿用 `devsim.studio/v1`：`steps`、`files` 与 `checks` 对应现有前端格式。补充以下显式验收字段：

```json
{
  "expectedStdout": "85.0\n",
  "astRules": [
    {"path": "main.py", "node": "FunctionDef", "name": "normalize_scores", "minimum": 1},
    {"path": "main.py", "node": "If", "minimum": 1}
  ]
}
```

选中 stdout 时必须提供 `expectedStdout`（允许空字符串）；按原始输出精确比较，包含换行。选中 AST 时必须提供规则。AST 检查使用 Python `ast.parse` 和真实节点，支持 `FunctionDef`、`AsyncFunctionDef`、`ClassDef`、`If`、`For`、`While`、`Return`、`Call`、`Try`、`Raise`、`ListComp`；`name` 用于定义名称或调用目标名匹配。

当前编译要求起始文件 `main.py`、参考答案 `reference/main.py`；选择单测时需要至少一份 Python 测试。其他起始文件的参考答案放在 `reference/<起始路径>`，未提供时保留起始版本。参考文件只存储在作者制品中，不注入学员沙箱，也不出现在工作区读取接口中。

## 编译、验证与发布

编译产生标准 `task.yaml`、`workspace.json`、`verification.json` 和 `tests/author-suite.json`，通过既有验证器进入 `DRAFT` 候选。文件快照、作者测试、镜像以及规则共同参与制品摘要；相同内容重复编译复用候选。

1. 编译响应取得 `release.releaseId`。
2. `POST /api/authoring/releases/{releaseId}/verifications`，请求 `{commandId: UUID}`；轮询现有验证接口。
3. 验证包含原始状态、参考答案、两种错误语法负例，每种状态独立沙箱重复三次，共 12 个用例。原始状态必须未通过，参考答案必须通过；编译本身不代表验证成功。负例检查语法拒绝能力，作者仍需在单元测试中覆盖业务边界。
4. 验证成功且资源回收后，通过原有 `/api/admin/releases/{releaseId}/submit` 提交，再由审核角色调用 `approve` 发布。
5. 发布后按原有 `/api/task-instances` 启动实例；发布前可使用现有作者预览接口。

`python.acceptance@1` 是注册的检查器，将单测、stdout、AST 的真实结果送入既有步骤检查、证据与完成状态流程。全部课程步骤都验证同一份最终验收契约；当前作者验证最多支持 50 个步骤，不会把阅读步骤标记为已掌握。执行超时或平台错误保留为 `TIMEOUT` / `ERROR`，不记为学员业务失败。验收期间文件发生变化会返回错误，要求重新验收。

## 沙箱文件与执行

以下路径前缀均为 `/api/task-instances/{instanceId}/workspace`，严格校验当前租户与实例属主，拒绝已终止或过期实例。

| 方法与路径 | 请求 / 响应 |
| --- | --- |
| `GET /files` | `{files: [{path, content, role, readOnly, revision}]}` |
| `PUT /files` | `{files: [{path, content, baseRevision}]}` |
| `POST /executions` | `{kind: "run" 或 "unit" 或 "stdout" 或 "ast", path?: "main.py"}` |
| `POST /debug` | 见调试协议 |
| `POST /language` | 见语言服务 |

`revision` 为实际文件字节的 SHA-256。写入仅允许课程契约中的 `starter`，版本不匹配返回 `409 WORKSPACE_REVISION_CONFLICT`；验收文件写入返回 `403 WORKSPACE_READ_ONLY`。批量请求先完成校验，单文件使用原子替换。通过目录描述符和 `O_NOFOLLOW` 拒绝符号链接、目录逃逸与特殊文件；单文件不超过 200 KB，草稿文件总大小不超过 1 MB。

Python 实例被服务端强制设置为 `10001:10001` 用户，删除全部 Linux capabilities，保留 `no-new-privileges`、CPU/内存/PID 限额及隔离网络。起始文件位于独立可写卷 `/workspace`；平台 agent 与验收测试存放在 root 所有的 `/opt/devsim`，学员进程不能覆盖。平台后端不在宿主机执行课程 Python。

执行结果包含 `status`、`exitCode`、`stdout`、`stderr`、`durationMs`、`truncated`；单测增加 `testsRun` 与逐条 `cases`。零测试、跳过与预期失败不能满足验收。单次程序执行上限 10 秒，超时终止进程组，输出分别限制 32 KiB。手动运行接口只用于编辑器反馈；正式证据由已有步骤检查接口创建。

## 真实调试

调试使用 Python 标准库 `bdb`，在实际执行位置暂停，返回真实局部变量及调用栈。每实例允许一个活动会话，最长 15 分钟；沙箱销毁后会话随之结束。控制通道是实例内 Unix socket，无需暴露调试网络端口。不提供表达式求值或远程代码执行调试命令。

```json
{"action":"start","path":"main.py","revision":"文件 SHA-256","breakpoints":[{"path":"main.py","line":8}]}
```

响应为 `{sessionId, status, stopId, reason, stack, stdout, truncated}`。启动后首先停在入口；轮询 `{action:"state", sessionId}` 读取状态。`stack` 每帧含 `path`、`line`、`function`、`variables`。

`continue`、`next`、`step`、`return` 必须携带当前 `stopId`，旧控制请求返回 `409 DEBUG_STATE_CONFLICT`。`pause`、`stop` 携带 `sessionId`；`breakpoints` 在暂停状态替换断点。变量展示有数量和长度限制，避免调用学员自定义 `__repr__`。

## Python 语言服务

`POST /language` 请求 `{operation, path, content?, line?, column?}`，操作支持 `diagnostics`、`completion`、`hover`、`definition`。语法诊断由 Python AST 提供，补全、悬浮信息与跳转由沙箱内 Jedi 提供，分析时不执行学员程序。

这是供前端使用的 HTTP 接口。`line` 从 1 开始，`column` 从 0 开始并按 Unicode 字符计数；Monaco 接入时需转换 UTF-16 列号。返回跳转路径仅包含工作区内相对路径。缺少 Jedi 的自定义镜像返回 `503 PYTHON_LANGUAGE_UNAVAILABLE`；客户端可以保留本地编辑功能并展示服务不可用。
