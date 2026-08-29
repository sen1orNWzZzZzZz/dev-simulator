package com.example.devsim.shared.error;

import org.springframework.http.HttpStatus;

import java.util.Map;

/** Uniform API error: code prefix per docs §3.4 (TASK_DEF_* / TASK_STATE_* / SANDBOX_* / CHECK_*). */
public class ApiException extends RuntimeException {

    private final String code;
    private final HttpStatus status;
    private final Map<String, Object> details;

    public ApiException(String code, HttpStatus status, String message, Map<String, Object> details) {
        super(message);
        this.code = code;
        this.status = status;
        this.details = details == null ? Map.of() : Map.copyOf(details);
    }

    public String code() { return code; }
    public HttpStatus status() { return status; }
    public Map<String, Object> details() { return details; }

    public static ApiException notFound(String code, String message) {
        return new ApiException(code, HttpStatus.NOT_FOUND, message, null);
    }

    public static ApiException unauthorized(String code, String message) {
        return new ApiException(code, HttpStatus.UNAUTHORIZED, message, null);
    }

    public static ApiException conflict(String message, Map<String, Object> details) {
        return new ApiException("TASK_STATE_CONFLICT", HttpStatus.CONFLICT, message, details);
    }

    /** 自定义错误码的 409（如 QA_TURN_IN_PROGRESS——默认 conflict 硬编码 TASK_STATE_CONFLICT）。 */
    public static ApiException conflict(String code, String message, Map<String, Object> details) {
        return new ApiException(code, HttpStatus.CONFLICT, message, details);
    }

    public static ApiException badRequest(String code, String message) {
        return new ApiException(code, HttpStatus.BAD_REQUEST, message, null);
    }

    public static ApiException sandbox(String message) {
        return new ApiException("SANDBOX_ERROR", HttpStatus.BAD_GATEWAY, message, null);
    }
}
