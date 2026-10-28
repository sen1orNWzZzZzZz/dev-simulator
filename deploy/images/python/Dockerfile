FROM python:3.12-slim
RUN pip install --no-cache-dir jedi==0.19.2 \
    && groupadd --gid 10001 learner \
    && useradd --uid 10001 --gid 10001 --no-create-home learner \
    && mkdir -p /workspace /opt/devsim/course /devsim/author \
    && chown learner:learner /workspace /devsim/author
COPY runtime/src/main/resources/python/ /opt/devsim/
RUN chmod -R a-w /opt/devsim
ENV PYTHONDONTWRITEBYTECODE=1 PYTHONIOENCODING=utf-8
WORKDIR /workspace
USER 10001:10001
CMD ["sleep", "infinity"]
