package com.example.devsim.api;

import jakarta.servlet.http.HttpServletRequest;

import java.time.Instant;

/** Unified success envelope per docs §12.2: {data, requestId, timestamp}. */
public record ApiResponse<T>(T data, String requestId, Instant timestamp) {

    public static <T> ApiResponse<T> of(T data, HttpServletRequest request) {
        return new ApiResponse<>(data, RequestIdFilter.current(request), Instant.now());
    }

    /** Unified error envelope: {error: {code, message, details}, requestId}. */
    public record ApiError(ErrorBody error, String requestId, Instant timestamp) {

        public static ApiError of(String code, String message, Object details, HttpServletRequest request) {
            return new ApiError(new ErrorBody(code, message, details),
                    RequestIdFilter.current(request), Instant.now());
        }
    }

    public record ErrorBody(String code, String message, Object details) {
    }
}
