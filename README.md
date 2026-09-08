# Dev Simulator

Dev Simulator 是一个面向开发实训的本地沙箱平台。任务作者用 YAML 描述实验环境、步骤和验收条件；平台为学员创建隔离的 Docker 环境，提供网页终端，执行确定性检查，并实时展示步骤进度、检查证据和实例状态。

当前代码已实现任务导入与评审发布、五角色权限、实验实例生命周期、Docker 沙箱、网页终端、检查引擎、租约管理和管理端实例观察。Agent 答疑与完整可观测实验仍处于协议和设计阶段。

## 核心流程

```text
任务包 task.yaml
  → 作者导入 DRAFT
  → 提交校验 TESTED
  → 审核员发布 PUBLISHED
  → 学员创建 TaskInstance
  → 异步创建 Docker 沙箱
  → 终端操作 + 按步骤检测
  → requiredSteps 与 finalChecks 通过
  → COMPLETED / 到期回收
```

任务、发布版本、实验实例和检查记录均保存在 PostgreSQL；Flyway 在启动时自动迁移数据库。前端通过 REST 获取权威状态，通过 WebSocket 接收步骤、检查、沙箱和租约事件。

## 技术栈

- 后端：Java 21、Spring Boot 3.4、Spring Security、Spring Data JPA、Flyway
- 前端：React 18、TypeScript 5、Vite 6、TanStack Query、xterm.js
- 基础设施：PostgreSQL 16、Docker Engine / Docker Desktop
- 测试：JUnit 5、Bash/Python 冒烟与端到端脚本

## 仓库结构

```text
runtime/       Spring Boot 模块化单体、数据库迁移和 JUnit 测试
web/           React 前端；页面、组件、API 类型和 WebSocket hooks
schemas/       task.yaml 的 v1alpha1 JSON Schema
task-packages/ 示例任务、测试任务及任务自带资源
deploy/        PostgreSQL Compose、沙箱基础镜像和部署手册
scripts/       鉴权、评审、WebSocket、M1/M2 端到端脚本
docs/          详细设计文档和架构决策记录（ADR）
```

后端按 `api`、`application`、`domain`、`infrastructure` 分层。状态变更由任务发布、实验实例和步骤三套状态机统一约束；检查器通过 `type + checkerVersion` 精确注册和解析。

## 本地开发

### 环境要求

- JDK 21 和 Maven 3.9+
- Node.js 20+ 和 npm
- Docker Desktop（Windows）或 Docker Engine（Linux）
- Git Bash 与 Python 3（仅运行 `scripts/*.sh` 时需要）

### 1. 启动 PostgreSQL

```bash
docker compose -f deploy/docker-compose.yml up -d
docker exec devsim-postgres pg_isready -U devsim -d devsim
```

开发数据库映射到宿主机 `5433`，默认库名、用户和密码均为 `devsim`。

### 2. 构建沙箱镜像

示例任务引用 `simulator/java-dev:21`：

```bash
docker build -t simulator/java-dev:21 deploy/images/java-dev
```

### 3. 启动后端

```bash
cd runtime
mvn spring-boot:run
```

API 默认监听 `http://localhost:18090`。也可以先构建再运行：

```bash
cd runtime
mvn package
java -jar target/devsim-runtime.jar
```

### 4. 启动前端

```bash
cd web
npm ci
npm run dev
```

打开 `http://localhost:5173`。Vite 会把 `/api` 和 `/ws` 代理到后端。

## 开发账号与首次使用

空数据库首次启动时会创建以下开发账号：

| 用户名 | 密码 | 角色 | 用途 |
|---|---|---|---|
| `student` | `student123` | STUDENT | 进入任务目录和实验 |
| `instructor` | `instructor123` | INSTRUCTOR | 观察实验实例 |
| `author` | `author123` | TASK_AUTHOR | 导入和提交任务版本 |
| `reviewer` | `reviewer123` | TASK_REVIEWER | 审核并发布任务 |
| `admin` | `admin123` | PLATFORM_ADMIN | 平台管理与强制回收 |

登录 `author`，在“我的任务”中导入仓库内示例目录的绝对路径，例如 `task-packages/redis-install-and-configure`；提交后切换到 `reviewer` 完成发布；随后使用 `student` 从任务目录开始实验。

这些密码只适用于本地开发。共享环境必须通过 `DEVSIM_SEED_PASSWORD_*` 覆盖，或设置 `DEVSIM_SEED_USERS=false` 禁止播种。

## 任务包校验

CLI 校验不启动 Web 服务，也不连接数据库：

```bash
cd runtime
mvn -q package -DskipTests
java -jar target/devsim-runtime.jar task validate ../task-packages/redis-install-and-configure
```

任务定义的权威约束位于 `schemas/task-v1alpha1.json`。修改 Schema 时，同时更新 `runtime/src/main/resources/schemas/task-v1alpha1.json`。

## 构建与测试

```bash
cd runtime && mvn test       # 后端单元与服务测试
cd web && npm run build      # TypeScript 检查并生成 web/dist
bash scripts/auth-smoke.sh   # 登录、401/403 和角色边界
bash scripts/e2e-m1.sh       # Redis 实验完整闭环
bash scripts/e2e-m2.sh       # 评审、租约、观察和回收闭环
```

端到端脚本要求 PostgreSQL、后端和 Docker 已启动，且沙箱镜像已经构建。其他专项验证见 `scripts/review-flow-smoke.sh` 和 `scripts/ws-auth-smoke.py`。

## 常用配置

| 环境变量 | 默认值 | 说明 |
|---|---|---|
| `DEVSIM_DB_URL` | `jdbc:postgresql://localhost:5433/devsim` | PostgreSQL JDBC 地址 |
| `DEVSIM_PORT` | `18090` | 后端端口 |
| `DOCKER_HOST` | Windows Docker Named Pipe | Docker Engine 地址；Linux 使用 `unix:///var/run/docker.sock` |
| `DEVSIM_TASK_PACKAGE_ROOTS` | 空 | 允许导入任务包的主机目录白名单 |
| `DEVSIM_SESSION_TTL` | `12h` | 登录会话有效期 |
| `DEVSIM_MAX_ACTIVE_INSTANCES_PER_USER` | `3` | 单用户活跃实例上限 |
| `DEVSIM_CHECKS_MAX_TIMEOUT` | `120s` | 单项检查的平台超时上限 |

生产部署、TLS、nginx、systemd、密码和目录白名单配置见 [`deploy/README.md`](deploy/README.md)。

## 进一步阅读

- [`AGENTS.md`](AGENTS.md)：贡献、目录与编码约定
- [`docs/adr/`](docs/adr/)：关键架构决策
- [`task-packages/debug-playground/task.yaml`](task-packages/debug-playground/task.yaml)：覆盖现有检查器的调试任务
- [`schemas/task-v1alpha1.json`](schemas/task-v1alpha1.json)：任务协议定义
