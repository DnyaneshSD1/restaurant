package com.platform.common.web;

import java.sql.SQLException;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.transaction.CannotCreateTransactionException;
import org.springframework.web.ErrorResponse;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

@RestControllerAdvice
public class GlobalExceptionHandler {
    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    @ExceptionHandler(ApiException.class)
    ResponseEntity<ApiResponse<Void>> expected(ApiException e) {
        return respond(e.code(), e.getMessage(), e.fields(), e.requiredPlan());
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    ResponseEntity<ApiResponse<Void>> invalid(MethodArgumentNotValidException e) {
        List<ApiResponse.FieldError> fields = e.getBindingResult().getFieldErrors().stream()
                .map(f -> new ApiResponse.FieldError(f.getField(), f.getDefaultMessage())).toList();
        return respond(ErrorCode.VALIDATION_FAILED, "Please check the highlighted fields.", fields, null);
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    ResponseEntity<ApiResponse<Void>> unreadable(HttpMessageNotReadableException e) {
        return respond(ErrorCode.BAD_REQUEST, "The request could not be read.", null, null);
    }

    /** A malformed ID cannot match anything. */
    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    ResponseEntity<ApiResponse<Void>> malformed(MethodArgumentTypeMismatchException e) {
        return respond(ErrorCode.NOT_FOUND, "Not found.", null, null);
    }

    @ExceptionHandler(AccessDeniedException.class)
    ResponseEntity<ApiResponse<Void>> denied(AccessDeniedException e) {
        return respond(ErrorCode.FORBIDDEN, "You do not have permission to do this.", null, null);
    }

    /** JDBC and JPA report a broken rule differently; the database's own code is the same for both. */
    @ExceptionHandler(DataIntegrityViolationException.class)
    ResponseEntity<ApiResponse<Void>> duplicate(DataIntegrityViolationException e) {
        if (e.getMostSpecificCause() instanceof SQLException sql && "23505".equals(sql.getSQLState())) {
            log.info("Refused a duplicate: {}", sql.getMessage());
            return respond(ErrorCode.CONFLICT, "This already exists.", null, null);
        }
        // A database rule the code should have caught first, such as goods arriving on a cancelled order.
        if (e.getMostSpecificCause() instanceof SQLException sql && "23514".equals(sql.getSQLState())) {
            log.warn("A database rule refused a change: {}", sql.getMessage());
            return respond(ErrorCode.ILLEGAL_TRANSITION, "This change is not allowed now. Reload and try again.", null, null);
        }
        return other(e);
    }

    @ExceptionHandler(OptimisticLockingFailureException.class)
    ResponseEntity<ApiResponse<Void>> stale(OptimisticLockingFailureException e) {
        return respond(ErrorCode.CONFLICT, "Someone else changed this. Reload and try again.", null, null);
    }

    @ExceptionHandler({DataAccessResourceFailureException.class, CannotCreateTransactionException.class})
    ResponseEntity<ApiResponse<Void>> down(Exception e) {
        log.error("A required service is unavailable", e);
        return respond(ErrorCode.UNAVAILABLE, "We cannot do this right now. Please try again in a minute.", null, null);
    }

    @ExceptionHandler(Exception.class)
    ResponseEntity<ApiResponse<Void>> other(Exception e) {
        // Spring's own web errors carry their status: unknown address, wrong method, missing header.
        if (e instanceof ErrorResponse web && web.getStatusCode().is4xxClientError()) {
            return switch (web.getStatusCode().value()) {
                case 404 -> respond(ErrorCode.NOT_FOUND, "Not found.", null, null);
                case 405 -> respond(ErrorCode.METHOD_NOT_ALLOWED, "This address does not accept that method.", null, null);
                default -> respond(ErrorCode.BAD_REQUEST, "The request could not be read.", null, null);
            };
        }
        log.error("Unhandled failure", e);
        return respond(ErrorCode.INTERNAL_ERROR, "Something went wrong on our side. Please try again.", null, null);
    }

    private static ResponseEntity<ApiResponse<Void>> respond(
            ErrorCode code, String message, List<ApiResponse.FieldError> fields, String requiredPlan) {
        return ResponseEntity.status(code.status()).body(ApiResponse.problem(code, message, fields, requiredPlan));
    }
}
