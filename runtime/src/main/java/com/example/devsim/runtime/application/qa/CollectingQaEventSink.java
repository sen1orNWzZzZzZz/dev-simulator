package com.example.devsim.runtime.application.qa;

import java.util.ArrayList;
import java.util.List;

/**
 * 收集型事件汇：同步 harness（stub）与单测使用——把流式事件攒成
 * 最终结果。异步路径（QaTurnEventRegistry）落地后，本类仍服务 stub
 * 降级链路与单测。
 */
public class CollectingQaEventSink implements QaEventSink {

    private final List<String> tokens = new ArrayList<>();
    private QaAgentHarness.QaTurnResult result;
    private String failedCode;
    private String failedMessage;
    private boolean started;
    private boolean cancelled;

    @Override
    public void onStarted() {
        this.started = true;
    }

    @Override
    public void onToken(String text) {
        tokens.add(text);
    }

    @Override
    public void onCompleted(QaAgentHarness.QaTurnResult result) {
        this.result = result;
    }

    @Override
    public void onFailed(String errorCode, String message) {
        this.failedCode = errorCode;
        this.failedMessage = message;
    }

    @Override
    public void onCancelled() {
        this.cancelled = true;
    }

    public boolean isStarted() { return started; }
    public boolean isCancelled() { return cancelled; }
    public List<String> tokens() { return List.copyOf(tokens); }
    public String failedCode() { return failedCode; }
    public String failedMessage() { return failedMessage; }

    /** 成功结果；失败/取消/未完结返回 null（调用方按事件状态分支）。 */
    public QaAgentHarness.QaTurnResult result() {
        return result;
    }
}
