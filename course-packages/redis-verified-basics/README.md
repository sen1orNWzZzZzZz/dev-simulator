# Redis 工程化验证课程

先构建 simulator/java-service-ops:1，再用 course build 冻结镜像。整包导入后，对课时请求作者验证任务，全部 12 轮通过并清理完成，再提交课时评审、独立审核及发布课程。

```bash
java -jar runtime/target/devsim-runtime.jar course validate course-packages/redis-verified-basics
java -jar runtime/target/devsim-runtime.jar course build course-packages/redis-verified-basics runtime/target/redis-verified
python scripts/e2e_verification.py
```

API 的固定流程：导入编译包 → `POST /api/authoring/releases/{id}/verifications`（commandId）→ 查询任务直到 PASSED → 提交课时 → 独立审核批准 → `POST /api/authoring/courses/{id}:publish`。执行需要空间能力 AUTHOR_TEST_EXECUTION、作者权限及已存在的锁定镜像；默认开发种子账号仅供隔离验收环境。

本课两项目标分别绑定配置文件检查与真实运行行为检查。初态及两类错误解预期 FAILED，参考解预期 PASSED；它们按各自预期匹配后，用例结果才是 PASSED。准备脚本保持 UTF-8/LF，不在学员 workspace 中发布。复杂缓存三穿与性能阈值不属于本样板的验证范围。
