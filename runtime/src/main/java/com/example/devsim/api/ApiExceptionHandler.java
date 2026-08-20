package com.example.devsim.api;

import com.example.devsim.shared.error.ApiException;
import com.example.devsim.shared.error.TaskValidationException;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/** Maps domain/application failures onto the unified error envelope (docs §3.4, §12.2). */
@RestControllerAdvice
public class ApiExceptionHandler {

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

    /** @PreAuthorize failures surface here (filter-chain denials are handled by SecurityConfig). */
    @ExceptionHandler(AccessDeniedException.class)
    public ResponseEntity<ApiResponse.ApiError> denied(AccessDeniedException e, HttpServletRequest request) {
        return ResponseEntity.status(HttpStatus.FORBIDDEN)
                .body(ApiResponse.ApiError.of("AUTH_FORBIDDEN", "Insufficient permissions", null, request));
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<ApiResponse.ApiError> unexpected(Exception e, HttpServletRequest request) {
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                .body(ApiResponse.ApiError.of("INTERNAL_ERROR",
                        e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage(), null, request));
    }
}
