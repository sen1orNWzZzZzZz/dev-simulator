package com.example.devsim.api;

import com.example.devsim.shared.error.ApiException;
import com.example.devsim.shared.error.TaskValidationException;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.validation.FieldError;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import java.util.List;
import java.util.Map;

/** Maps domain/application failures onto the unified error envelope (docs §3.4, §12.2). */
@RestControllerAdvice
public class ApiExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(ApiExceptionHandler.class);

    @ExceptionHandler(ApiException.class)
    public ResponseEntity<ApiResponse.ApiError> api(ApiException e, HttpServletRequest request) {
        return ResponseEntity.status(e.status())
                .body(ApiResponse.ApiError.of(e.code(), e.getMessage(), e.details(), request));
    }

    @ExceptionHandler(TaskValidationException.class)
    public ResponseEntity<ApiResponse.ApiError> validation(TaskValidationException e, HttpServletRequest request) {
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(ApiResponse.ApiError.of("TASK_DEF_VALIDATION_FAILED",
                        e.getMessage(), e.issues(), request));
    }

    /** Bean Validation：字段级错误归入 details.fieldErrors，稳定错误码 VALIDATION_FAILED。 */
    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<ApiResponse.ApiError> beanValidation(MethodArgumentNotValidException e,
                                                               HttpServletRequest request) {
        List<Map<String, String>> fieldErrors = e.getBindingResult().getFieldErrors().stream()
                .map(this::fieldError)
                .toList();
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(ApiResponse.ApiError.of("VALIDATION_FAILED", "请求字段校验失败",
                        Map.of("fieldErrors", fieldErrors), request));
    }

    private Map<String, String> fieldError(FieldError error) {
        return Map.of("field", error.getField(),
                "message", error.getDefaultMessage() == null ? "invalid" : error.getDefaultMessage());
    }

    @ExceptionHandler(jakarta.validation.ConstraintViolationException.class)
    public ResponseEntity<ApiResponse.ApiError> constraintViolation(
            jakarta.validation.ConstraintViolationException e, HttpServletRequest request) {
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(ApiResponse.ApiError.of("VALIDATION_FAILED", "请求参数校验失败", null, request));
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<ApiResponse.ApiError> unreadable(HttpMessageNotReadableException e,
                                                           HttpServletRequest request) {
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(ApiResponse.ApiError.of("BAD_REQUEST", "请求体格式错误", null, request));
    }

    @ExceptionHandler(MissingServletRequestParameterException.class)
    public ResponseEntity<ApiResponse.ApiError> missingParam(MissingServletRequestParameterException e,
                                                             HttpServletRequest request) {
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(ApiResponse.ApiError.of("BAD_REQUEST",
                        "缺少必填参数 " + e.getParameterName(), null, request));
    }

    @ExceptionHandler(org.springframework.web.method.annotation.MethodArgumentTypeMismatchException.class)
    public ResponseEntity<ApiResponse.ApiError> invalidParameter(Exception error, HttpServletRequest request) {
        return ResponseEntity.badRequest().body(ApiResponse.ApiError.of("BAD_REQUEST", "Invalid path or query parameter", null, request));
    }

    /** DB 约束冲突（并发唯一键等）→ 409，不回传 SQL/约束名细节。 */
    @ExceptionHandler(DataIntegrityViolationException.class)
    public ResponseEntity<ApiResponse.ApiError> dataConflict(DataIntegrityViolationException e,
                                                             HttpServletRequest request) {
        log.warn("Data integrity violation at {}: {}", request.getRequestURI(), e.getMessage());
        return ResponseEntity.status(HttpStatus.CONFLICT)
                .body(ApiResponse.ApiError.of("DATA_CONFLICT", "数据与现有记录冲突，请刷新后重试",
                        null, request));
    }

    /** @PreAuthorize failures surface here (filter-chain denials are handled by SecurityConfig). */
    @ExceptionHandler(AccessDeniedException.class)
    public ResponseEntity<ApiResponse.ApiError> denied(AccessDeniedException e, HttpServletRequest request) {
        return ResponseEntity.status(HttpStatus.FORBIDDEN)
                .body(ApiResponse.ApiError.of("AUTH_FORBIDDEN", "Insufficient permissions", null, request));
    }

    /**
     * Epic 0 安全底座：未知异常不得把原始 message（SQL、堆栈、内部路径）返回客户端——
     * 客户端只收到固定 INTERNAL_ERROR + requestId，原始异常带 requestId 落服务端日志。
     */
    @ExceptionHandler(Exception.class)
    public ResponseEntity<ApiResponse.ApiError> unexpected(Exception e, HttpServletRequest request) {
        log.error("Unhandled error at {} (requestId={}): {}", request.getRequestURI(),
                RequestIdFilter.current(request), e.getMessage(), e);
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                .body(ApiResponse.ApiError.of("INTERNAL_ERROR", "Internal server error", null, request));
    }
}
