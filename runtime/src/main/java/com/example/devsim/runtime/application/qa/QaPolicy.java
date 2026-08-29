package com.example.devsim.runtime.application.qa;

/**
 * 答疑策略常量（ADR-002 D1/D2）。policy 版本是 qa_session 业务键之一：
 * 策略升级即新会话（旧会话封存只读）。P2 封顶 diagnostic（只诊断不给方案，
 * solution 级内容需任务作者提供，P4 策略闭环再开放）。
 */
public final class QaPolicy {

    public static final String VERSION = "qa-policy-v1";
    public static final String MODE = "guided";
    public static final String MAX_HINT_LEVEL = "diagnostic";

    private QaPolicy() {
    }
}
