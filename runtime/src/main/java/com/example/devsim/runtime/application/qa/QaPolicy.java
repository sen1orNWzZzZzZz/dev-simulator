package com.example.devsim.runtime.application.qa;

/**
 * 答疑策略常量（ADR-002 D1/D2）。policy 版本是 qa_session 业务键之一：
 * 策略升级即新会话（旧会话封存只读）。P4 起每轮生效上限由 QaPolicyService
 * 按阶梯解析（平台默认封顶 diagnostic），本常量仅为平台默认封顶。
 */
public final class QaPolicy {

    public static final String VERSION = "qa-policy-v1";
    public static final String MODE = "guided";
    /** 平台默认封顶（课程白名单/solution 三重门的基线，见 QaPolicyService）。 */
    public static final String MAX_HINT_LEVEL = "diagnostic";

    private QaPolicy() {
    }
}
