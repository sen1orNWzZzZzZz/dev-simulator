# Dev Simulator 平台目录镜像：simulator/java-dev:21
# 学生工作区基础镜像：JDK 21 + bash + curl + 检测器所需的基础工具（pgrep/awk/timeout）。
FROM eclipse-temurin:21-jdk-noble

RUN apt-get update \
    && apt-get install -y --no-install-recommends curl procps gawk coreutils \
    && rm -rf /var/lib/apt/lists/*

# ADR-002 P1：终端操作采集 hook（UNTRUSTED，只供答疑）。
# 双路装载：profile.d 覆盖登录 shell（/bin/bash -l，终端主路径），
# bash.bashrc 覆盖终端内再开的交互子 shell（bash）；hook 内部幂等防双装。
COPY activity-hook.sh /etc/devsim/activity-hook.sh
RUN echo 'source /etc/devsim/activity-hook.sh' > /etc/profile.d/devsim-activity.sh \
    && echo 'source /etc/devsim/activity-hook.sh' >> /etc/bash.bashrc \
    && mkdir -p /var/log/devsim-activity

WORKDIR /workspace
CMD ["sleep", "infinity"]
