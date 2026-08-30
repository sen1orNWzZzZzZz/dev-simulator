package com.example.devsim.runtime.application.qa;

/**
 * 提示阶梯四级（ADR-002 D1，RFC §4.3）：与任务 YAML 的 Hint.level 对齐，
 * 存/传输用小写。rank 严格递增，级别比较一律走 rank——不允许出现裸字符串比较。
 */
public enum QaHintLevel {

    CONCEPTUAL("conceptual", 1),
    DIAGNOSTIC("diagnostic", 2),
    OPERATIONAL("operational", 3),
    SOLUTION("solution", 4);

    private final String yaml;
    private final int rank;

    QaHintLevel(String yaml, int rank) {
        this.yaml = yaml;
        this.rank = rank;
    }

    public String yaml() {
        return yaml;
    }

    public int rank() {
        return rank;
    }

    /** hint 级别在本级别封顶内（含）。 */
    public boolean covers(QaHintLevel hintLevel) {
        return hintLevel.rank <= rank;
    }

    public static QaHintLevel min(QaHintLevel a, QaHintLevel b) {
        return a.rank <= b.rank ? a : b;
    }

    /** YAML/DB 小写值解析；未知值返回 null（调用方按"无该级别"处理，防脏数据崩轮次）。 */
    public static QaHintLevel parse(String yamlValue) {
        if (yamlValue == null) {
            return null;
        }
        for (QaHintLevel level : values()) {
            if (level.yaml.equals(yamlValue)) {
                return level;
            }
        }
        return null;
    }
}
