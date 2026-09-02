package com.example.devsim.runtime.application.qa;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.Set;
import java.util.TreeMap;

/**
 * worker 一致性哈希路由（ADR-002 P5，RFC §6.2）：固定 worker 列表 + 每 worker
 * 128 虚拟节点构成哈希环。按 harnessSessionId 选主节点——会话亲和：环不变时
 * 同 session 恒落同 worker。主节点不健康 → 顺环取下一健康 worker（迁移；跨
 * worker 恢复只能经共享卷 JSONL 回放，不复制内存对象）；全不健康 → 回落主节点
 * （交给熔断器裁决）。纯类无 Spring 依赖，单测直接覆盖。
 */
class QaWorkerRouter {

    private static final int VIRTUAL_NODES = 128;

    private final List<String> workers;
    private final NavigableMap<Long, String> ring = new TreeMap<>();

    QaWorkerRouter(List<String> workerUrls) {
        if (workerUrls == null || workerUrls.isEmpty()) {
            throw new IllegalArgumentException("at least one qa worker required");
        }
        this.workers = List.copyOf(workerUrls);
        for (String worker : workers) {
            for (int i = 0; i < VIRTUAL_NODES; i++) {
                ring.put(hash(worker + "#" + i), worker);
            }
        }
    }

    List<String> workers() {
        return workers;
    }

    /** 会话亲和主节点（不看健康状态）。 */
    String primaryOf(String harnessSessionId) {
        return at(hash(harnessSessionId));
    }

    /**
     * 路由：主节点健康 → 主节点；否则顺环取下一健康 worker（迁移）；全不健康 →
     * 主节点（调用方的熔断器会接住）。
     */
    String route(String harnessSessionId, Set<String> unhealthy) {
        long h = hash(harnessSessionId);
        String primary = at(h);
        if (!unhealthy.contains(primary)) {
            return primary;
        }
        for (String candidate : ringOrderFrom(h)) {
            if (!candidate.equals(primary) && !unhealthy.contains(candidate)) {
                return candidate;
            }
        }
        return primary;
    }

    private String at(long hash) {
        Map.Entry<Long, String> entry = ring.ceilingEntry(hash);
        return (entry != null ? entry : ring.firstEntry()).getValue();
    }

    /** 从 hash 位置顺环（含回绕）的 worker 去重序列——迁移顺序的确定性来源。 */
    private List<String> ringOrderFrom(long hash) {
        List<String> order = new ArrayList<>(workers.size());
        collect(ring.tailMap(hash, false), order);
        collect(ring.headMap(hash, false), order);
        return order;
    }

    private void collect(NavigableMap<Long, String> segment, List<String> order) {
        for (Map.Entry<Long, String> entry : segment.entrySet()) {
            if (!order.contains(entry.getValue())) {
                order.add(entry.getValue());
            }
        }
    }

    /** 稳定散列：SHA-256 前 8 字节（跨进程/重启确定，不依赖 JVM String.hashCode）。 */
    private static long hash(String key) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(key.getBytes(StandardCharsets.UTF_8));
            return ByteBuffer.wrap(digest).getLong();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
