package com.urlshortener.api;

import com.urlshortener.api.dto.ApiError;
import com.urlshortener.domain.RateLimitExceededException;
import com.urlshortener.domain.UrlShortenerException;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Instant;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.servlet.resource.NoResourceFoundException;

@RestControllerAdvice
public class GlobalExceptionHandler {

        private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

        @ExceptionHandler(RateLimitExceededException.class)
        public ResponseEntity<ApiError> handleRateLimit(
                        RateLimitExceededException ex,
                        HttpServletRequest request) {
                return ResponseEntity.status(ex.status())
                                .header("Retry-After", String.valueOf(ex.retryAfterSeconds()))
                                .body(new ApiError(
                                                Instant.now(),
                                                ex.status().value(),
                                                ex.errorCode(),
                                                ex.getMessage(),
                                                request.getRequestURI()));
        }

        @ExceptionHandler(UrlShortenerException.class)
        public ResponseEntity<ApiError> handleDomain(UrlShortenerException ex, HttpServletRequest request) {
                return error(ex.status(), ex.errorCode(), ex.getMessage(), request);
        }

        @ExceptionHandler(DataIntegrityViolationException.class)
        public ResponseEntity<ApiError> handleConflict(
                        DataIntegrityViolationException ex,
                        HttpServletRequest request) {
                log.info("Database uniqueness rejected request on {}", request.getRequestURI());
                return error(HttpStatus.CONFLICT, "CONFLICT", "Resource already exists", request);
        }

        @ExceptionHandler(MethodArgumentNotValidException.class)
        public ResponseEntity<ApiError> handleValidation(
                        MethodArgumentNotValidException ex,
                        HttpServletRequest request) {
                String message = ex.getBindingResult().getFieldErrors().stream()
                                .findFirst()
                                .map(error -> error.getField() + " " + error.getDefaultMessage())
                                .orElse("Request is invalid");
                return error(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", message, request);
        }

        @ExceptionHandler(NoResourceFoundException.class)
        public ResponseEntity<ApiError> handleNotFound(
                        NoResourceFoundException ex,
                        HttpServletRequest request) {
                return error(
                                HttpStatus.NOT_FOUND,
                                "NOT_FOUND",
                                "Resource not found",
                                request);
        }

        @ExceptionHandler(Exception.class)
        public ResponseEntity<ApiError> handleUnknown(Exception ex, HttpServletRequest request) {
                log.error("Unhandled error on {}", request.getRequestURI(), ex);
                return error(
                                HttpStatus.INTERNAL_SERVER_ERROR,
                                "INTERNAL_ERROR",
                                "An unexpected error occurred",
                                request);
        }

        private static ResponseEntity<ApiError> error(
                        HttpStatus status,
                        String code,
                        String message,
                        HttpServletRequest request) {
                ApiError body = new ApiError(Instant.now(), status.value(), code, message, request.getRequestURI());
                return ResponseEntity.status(status).body(body);
        }
}
