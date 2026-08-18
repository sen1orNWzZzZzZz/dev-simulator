# Dev Simulator

面向开发实训的运行平台：平台依据版本化 TaskDefinition 创建学习任务实例，调用沙箱管理平台建立
Linux/Docker 环境，将网页终端连接到该环境，持续或按需执行确定性检测，并把步骤状态、证据、
监控指标和 Agent 答疑统一返回给 React 前端。

## 仓库结构

```
runtime/            Runtime 后端（Java 21 / Spring Boot 3 / 模块化单体）
sandbox-manager/    沙箱管理平台（Docker Desktop 执行后端，M1 起）
web/                学生/教师/作者前端（React 18 + TS + Vite，M1 起）
schemas/            Task YAML JSON Schema（v1alpha1，前后端共用）
task-packages/      示例与内置课程任务包
deploy/             本地部署编排（docker-compose，M1 起）
docs/               设计文档（原始 docx）
```

## 交付路线

| 阶段 | 范围 | 状态 |
|---|---|---|
| M0 协议 | Task Schema、Checker SPI、状态机、CLI validate | 进行中 |
| M1 单任务闭环 | Docker 沙箱、终端、手动检测、步骤推进 | 未开始 |
| M2 管理平台 | 导入、测试、发布、版本、实例观察 | 未开始 |
| M3 Agent | 受控上下文、渐进提示、降级 | 未开始 |
| M4 可观测实验 | OTel Collector、结构化日志、Trace 瀑布、指标面板 | 未开始 |

## M0 快速开始

```bash
cd runtime
mvn -q package -DskipTests
java -jar target/devsim-runtime.jar task validate ../task-packages/redis-install-and-configure
```

设计依据见 `docs/` 下四份详细设计文档（Runtime、沙箱平台前后端、前端交互 v1.1）。
