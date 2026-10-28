# 教师指南

初态：无 Redis 进程，文件 AOF=no。参考解：修改配置、创建 data 目录并启动。典型错误一：只用命令行启用 AOF，文件仍为 no；典型错误二：先启动 no 配置，再修改文件但不重载。每例独立容器，同 seed 三轮；ERROR/TIMEOUT 不算正确识别错误解。作者 fixture 不进入学员 workspace。
