# qa-agent sidecar（ADR-002 P3）：离线确定性规则模型 + 自有 HTTP/SSE 协议。
# 供应链姿态（D3）：零 pip 安装，纯 stdlib；构建期跑 unittest 冒烟。
FROM python:3.12-slim

# 构建期冒烟：协议/规则模型单测不过则镜像构建失败
WORKDIR /app
COPY app.py rule_model.py model_client.py session_store.py test_qa_agent.py ./
RUN python -m unittest -v && rm test_qa_agent.py

# 非 root 运行；会话 JSONL 落命名卷（compose 挂载 devsim-qa-sessions）
RUN groupadd -r qaagent && useradd -r -g qaagent qaagent \
    && mkdir -p /var/lib/qa-agent && chown -R qaagent:qaagent /var/lib/qa-agent
USER qaagent

EXPOSE 8091
HEALTHCHECK --interval=10s --timeout=3s --retries=3 \
    CMD ["python", "-c", "import urllib.request,sys; sys.exit(0 if urllib.request.urlopen('http://127.0.0.1:8091/health', timeout=2).status == 200 else 1)"]

CMD ["python", "app.py"]
