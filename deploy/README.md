# Dev Simulator 客户部署操作手册

适用版本：M2（commit b9517c8 及之后）。目标形态：**单机一体化部署**——runtime、
PostgreSQL、沙箱 Docker 引擎、前端静态资源都在同一台 Linux 服务器上，nginx 做
统一入口与 TLS 终止。

> 部署前请通读「7. 已知限制」，确认客户场景在适用边界内。

---

## 1. 组件与拓扑

```
浏览器(学生/讲师/管理员)
        │  HTTPS 443
        ▼
   nginx ── 静态文件 web/dist
        ├── /api/*  → runtime :18090
        └── /ws/*   → runtime :18090 (WebSocket 升级)
                     │
   runtime (Java 21, devsim-runtime.jar)
        ├── JDBC → devsim-postgres :5432（容器，不对外暴露）
        ├── Docker Engine API → 本机 dockerd（每个实验实例 = 一组容器/网络/卷）
        └── HTTP/SSE → qa-agent :18091（受限容器，仅绑回环）   ← ADR-002 P3
                     ▲
                     └── POST /internal/qa-context/tools/*（scoped token 回调，只读）
```

## 2. 服务器要求

| 项 | 要求 |
|---|---|
| OS | Linux（x86_64；Ubuntu 22.04+ / Debian 12+ 验证路径） |
| CPU/内存 | 基线 2C4G；**每个并发实验实例约 1 vCPU + 1Gi**（任务包可配），按预期并发数叠加 |
| 磁盘 | ≥40G（镜像 + 实例工作区 + 数据库） |
| 软件 | Docker Engine 24+、Java 21（JRE 即可） |
| 网络 | 构建期需可访问 apt/镜像仓库；运行期沙箱容器访问外网取决于任务包 network 配置 |

构建可以在交付方本机完成后拷贝制品，客户侧无需 Node/Maven。

## 3. 交付物清单

| 制品 | 产出方式 | 部署位置 |
|---|---|---|
| `runtime/target/devsim-runtime.jar` | `cd runtime && mvn package -DskipTests` | `/opt/devsim/` |
| `web/dist/` | `cd web && npm ci && npm run build` | `/opt/devsim/web/`（nginx 托管） |
| `deploy/docker-compose.yml` | 仓库自带 | `/opt/devsim/` |
| `deploy/images/java-dev/Dockerfile` | 仓库自带 | 构建沙箱镜像用 |
| `task-packages/redis-install-and-configure/` | 仓库自带 | 导入验证用 |

## 4. 部署步骤

### 4.1 安装 Docker 与 Java

```bash
# Ubuntu/Debian 示例
curl -fsSL https://get.docker.com | sh
systemctl enable --now docker
apt-get install -y openjdk-21-jre-headless
java -version   # 应为 21.x
```

### 4.2 启动 PostgreSQL

```bash
mkdir -p /opt/devsim && cd /opt/devsim
# 拷贝 docker-compose.yml 后，先改两处再启动：
#   1. POSTGRES_PASSWORD 改为强密码
#   2. 端口映射改为 "127.0.0.1:5433:5432"（数据库不对公网暴露）
docker compose -f docker-compose.yml up -d
docker exec devsim-postgres pg_isready -U devsim   # 应输出 accepting connections
```

### 4.3 构建沙箱基础镜像

```bash
cd /opt/devsim
docker build -t simulator/java-dev:21 deploy/images/java-dev
docker images | grep simulator/java-dev
```
> 任务包 yaml 里 `environment.sandbox.image` 引用的镜像都必须预先 build/pull 到本机，
> 否则实例会进入 BLOCKED。

### 4.3.1 qa-agent sidecar（答疑 Agent，ADR-002 P3，可选）

答疑功能默认用 runtime 内置 stub（`DEVSIM_QA_HARNESS=stub`，离线兜底/熔断回退）。
启用 sidecar（隔离更强：答疑执行体跑在只读受限容器里）：

```bash
cd /opt/devsim
docker compose -f docker-compose.yml up -d qa-agent
curl -s http://127.0.0.1:18091/health   # {"ok": true, ...}
```

runtime 侧 `devsim.env` 追加：

```bash
DEVSIM_QA_HARNESS=http
DEVSIM_QA_HARNESS_URL=http://127.0.0.1:18091
# sidecar 容器回调 runtime 的地址（容器视角；compose 已配 host-gateway）
DEVSIM_QA_GATEWAY_BASE_URL=http://host.docker.internal:18090
```

sidecar 会话数据在独立卷 `devsim-qa-sessions`（与实验实例卷/网络完全隔离）；
`/internal/qa-context/**` 只接受 runtime 签发的 scoped token，nginx 层直接 404。

### 4.4 配置并启动 runtime

`/opt/devsim/devsim.env`（权限 600）：

```bash
# 数据库（与 4.2 的 compose 配置对应）
DEVSIM_DB_URL=jdbc:postgresql://localhost:5433/devsim
DEVSIM_DB_USER=devsim
DEVSIM_DB_PASSWORD=<上一步设置的强密码>

# Docker Engine API（Linux 默认走 unix socket，覆盖 Windows 开发的 npipe 默认值）
DOCKER_HOST=unix:///var/run/docker.sock

# 服务端口与前端来源（WS Origin 校验，多个用英文逗号分隔）
DEVSIM_PORT=18090
DEVSIM_ALLOWED_ORIGINS=https://<客户域名>

# 首次启动播种五个角色账号——生产必须覆盖默认密码
DEVSIM_SEED_USERS=true
DEVSIM_SEED_PASSWORD_STUDENT=<强密码>
DEVSIM_SEED_PASSWORD_INSTRUCTOR=<强密码>
DEVSIM_SEED_PASSWORD_AUTHOR=<强密码>
DEVSIM_SEED_PASSWORD_REVIEWER=<强密码>
DEVSIM_SEED_PASSWORD_ADMIN=<强密码>

# 可选：会话与租约策略（默认值见下，通常无需改）
# DEVSIM_SESSION_TTL=12h
# DEVSIM_LEASE_WARN_BEFORE=5m
# DEVSIM_LEASE_SWEEP_INTERVAL_MS=30000
# DEVSIM_LEASE_MAX_RENEW_MINUTES=60
# DEVSIM_LEASE_MAX_TOTAL_HOURS=8
# DEVSIM_LEASE_PROVISION_TIMEOUT=10m   # PROVISIONING 卡死兜底（超时置 BLOCKED + 回收沙箱）

# 可选：资源与检测护栏
# DEVSIM_MAX_ACTIVE_INSTANCES_PER_USER=3   # 每用户活跃实例上限（超出 409）
# DEVSIM_CHECKS_MAX_TIMEOUT=120s           # 单 check 超时平台上限（防止占死 HTTP 工作线程）

# 生产必须：任务包导入的主机目录白名单（逗号分隔；不配置 = 不限制路径，仅限开发）
DEVSIM_TASK_PACKAGE_ROOTS=/opt/devsim/task-packages
```

systemd 单元 `/etc/systemd/system/devsim-runtime.service`：

```ini
[Unit]
Description=Dev Simulator Runtime
After=docker.service
Requires=docker.service

[Service]
Type=simple
User=root                # 需要访问 docker.sock；如用非 root 请加入 docker 组
EnvironmentFile=/opt/devsim/devsim.env
WorkingDirectory=/opt/devsim
ExecStart=/usr/bin/java -jar /opt/devsim/devsim-runtime.jar
Restart=on-failure
RestartSec=5

[Install]
WantedBy=multi-user.target
```

```bash
systemctl daemon-reload
systemctl enable --now devsim-runtime
journalctl -u devsim-runtime -f    # 观察启动日志，出现 Flyway V1..V3 迁移即正常
curl -s http://127.0.0.1:18090/api/tasks | head -c 100   # 应返回 {"data":...
```

数据库结构由 Flyway 自动迁移（V1→V3），无需手工建表。

### 4.5 nginx 入口（静态资源 + 反代 + TLS）

```nginx
server {
    listen 443 ssl;
    server_name <客户域名>;
    ssl_certificate     /etc/nginx/certs/devsim.crt;
    ssl_certificate_key /etc/nginx/certs/devsim.key;

    root /opt/devsim/web;
    index index.html;

    location /api/ {
        proxy_pass http://127.0.0.1:18090;
        proxy_set_header Host $host;
        proxy_set_header X-Forwarded-Proto https;
    }

    # WebSocket（终端 + 事件推送）：必须带 Upgrade 头，读超时拉长避免空闲断线
    location /ws/ {
        proxy_pass http://127.0.0.1:18090;
        proxy_http_version 1.1;
        proxy_set_header Upgrade $http_upgrade;
        proxy_set_header Connection "upgrade";
        proxy_read_timeout 3600s;
    }

    # 答疑 SSE（ADR-002 P3）：关代理缓冲，读超时覆盖单轮预算（10min）
    location /api/task-instances/ {
        proxy_pass http://127.0.0.1:18090;
        proxy_set_header Host $host;
        proxy_buffering off;
        proxy_read_timeout 700s;
    }

    # 安全边界：Context Gateway 仅供 qa-agent 容器回调（scoped token），
    # 绝不暴露到入口
    location /internal/ { return 404; }

    # SPA 路由回退
    location / { try_files $uri /index.html; }
}
```

防火墙仅需放行 80/443；18090 与 5433 都绑定本机回环即可。

## 5. 首次初始化与验收

1. 浏览器打开 `https://<客户域名>`，用 4.4 播种的账号登录（五角色：
   student/instructor/author/reviewer/admin）。
2. **立即修改/确认种子密码**（当前版本无改密 UI，密码在首次启动播种时由
   `DEVSIM_SEED_PASSWORD_*` 决定；播种后改环境变量不会覆盖已存在的账号）。
3. 导入示例任务包验证全链路（author 登录 → 我的任务 → 导入
   `/opt/devsim/task-packages/redis-install-and-configure` → 提交评审；
   reviewer 通过发布；student 启动实验 → 终端可用 → 检测推进）。
4. 有 shell 权限时可跑脚本级验收（需要 bash/curl/python3/docker）：
   ```bash
   API=http://127.0.0.1:18090 bash scripts/e2e-m1.sh   # M1 实验闭环
   API=http://127.0.0.1:18090 bash scripts/e2e-m2.sh   # M2 评审/租约/观察全链路
   ```

## 6. 日常运维

| 操作 | 命令 |
|---|---|
| 看日志 | `journalctl -u devsim-runtime -f`；数据库 `docker logs devsim-postgres` |
| 备份 | `docker exec devsim-postgres pg_dump -U devsim devsim \| gzip > devsim-$(date +%F).sql.gz` |
| 升级 | 备份数据库 → 替换 jar/前端 dist → `systemctl restart devsim-runtime`（Flyway 自动补迁移）→ 冒烟验证 |
| 容量巡检 | `docker ps` 看实验容器数；`docker system df` 看镜像/卷占用（平台按清单精确回收，**不要**用 `docker system prune` 兜底） |
| 完全卸载 | `systemctl disable --now devsim-runtime`；`docker compose down -v`（-v 会删数据）；`docker rmi simulator/java-dev:21` |

## 7. 已知限制（部署前与客户对齐）

- **单机形态**：沙箱容器与 runtime 同机，实例隔离为容器级（cap-drop、no-new-privileges、
  CPU/内存/PID 限额、按需网络隔离）；多机横向扩展（sandbox-manager 拆进程）在后续里程碑。
- **租约**：单实例默认 45min（任务包可配 `sandbox.timeout`），续租单次 ≤60min、
  总时长 ≤8h，到期自动回收。多副本部署时回收调度器需要选主（ShedLock，未实现）——
  **生产只跑 1 个 runtime 副本**。
- **WebSocket token 在 URL query 中**（浏览器限制），务必启用 HTTPS，避免明文泄露；
  后续版本会迁移到 subprotocol/cookie。答疑 SSE 事件流（`/api/task-instances/*/qa/turns/*/events`）
  因 EventSource 不能设 header，同样仅此单路径放行 `?token=`（ADR-002 P3，沿用 WS 先例）。
- 会话为 12h 不透明 token，无 refresh；用户管理 UI/登录限流未实现（账号由播种
  环境变量管理）。
- 任务包的 `network.outbound: restricted` 当前按开放处理（白名单与 sandbox-manager
  拆进程耦合，后续里程碑）。
