# Dev Simulator 平台目录镜像：simulator/java-dev:21
# 学生工作区基础镜像：JDK 21 + bash + curl + 检测器所需的基础工具（pgrep/awk/timeout）。
FROM eclipse-temurin:21-jdk-noble

RUN apt-get update \
    && apt-get install -y --no-install-recommends curl procps gawk coreutils \
    && rm -rf /var/lib/apt/lists/*

WORKDIR /workspace
CMD ["sleep", "infinity"]
