package uk.gov.defra.trade.imports.animals.exceptions;

import java.net.URI;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import jakarta.validation.ConstraintViolation;
import jakarta.validation.ConstraintViolationException;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.validation.FieldError;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

import lombok.extern.slf4j.Slf4j;
import uk.gov.defra.trade.imports.animals.logging.ExceptionWithoutInput;
import uk.gov.defra.trade.imports.animals.logging.LogFields;
import uk.gov.defra.trade.imports.animals.logging.NamedValuesText;
import uk.gov.defra.trade.imports.animals.outbox.OutboxAggregateIds;

/**
 * Global exception handler producing RFC 7807 ProblemDetail responses with trace IDs.
 */
@RestControllerAdvice
@Slf4j
public class GlobalExceptionHandler {

    private static final String PROPERTY_ERRORS = "errors";
    private static final String TITLE_VALIDATION_ERROR = "Validation Error";
    private static final String TITLE_INTERNAL_ERROR = "Internal Server Error";
    private static final String DETAIL_VALIDATION_ERROR = "Validation failed for one or more fields";
    private static final URI TYPE_VALIDATION_ERROR =
        URI.create("https://api.cdp.defra.cloud/problems/validation-error");
    private static final URI TYPE_MALFORMED_REQUEST =
        URI.create("https://api.cdp.defra.cloud/problems/malformed-request");
    private static final URI TYPE_BAD_REQUEST =
        URI.create("https://api.cdp.defra.cloud/problems/bad-request");
    private static final URI TYPE_FORBIDDEN =
        URI.create("https://api.cdp.defra.cloud/problems/forbidden");
    private static final URI TYPE_NOT_FOUND =
        URI.create("https://api.cdp.defra.cloud/problems/not-found");
    private static final URI TYPE_CONFLICT =
        URI.create("https://api.cdp.defra.cloud/problems/conflict");
    private static final URI TYPE_STALE_CONCURRENCY_TOKEN =
        URI.create("https://api.cdp.defra.cloud/problems/stale-concurrency-token");
    private static final URI TYPE_INTERNAL_ERROR =
        URI.create("https://api.cdp.defra.cloud/problems/internal-error");

    /**
     * Handle validation errors (400 Bad Request).
     */
    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<ProblemDetail> handleValidationException(MethodArgumentNotValidException ex) {
        log.warn("Validation error", ExceptionWithoutInput.standingInFor(ex));

        Map<String, List<String>> errors = new LinkedHashMap<>();
        for (FieldError error : ex.getBindingResult().getFieldErrors()) {
            errors.computeIfAbsent(error.getField(), k -> new ArrayList<>()).add(error.getDefaultMessage());
        }
        return validationProblem(errors);
    }

    /**
     * Handle an unparseable request body (400 Bad Request) — malformed JSON, or a value that does
     * not fit the field's type. The parser message is neither logged nor returned.
     */
    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<ProblemDetail> handleUnreadableRequestBody(HttpMessageNotReadableException ex) {
        log.warn("Unreadable request body", ExceptionWithoutInput.standingInFor(ex));

        return problemResponse(
            HttpStatus.BAD_REQUEST,
            TYPE_MALFORMED_REQUEST,
            "Malformed Request",
            "Request body could not be read. Check the JSON is well-formed, that each date-only "
                + "field is a date, for example 2026-12-12, and that each timestamp is an "
                + "RFC 3339 instant, for example 2026-12-12T00:00:00Z");
    }

    /**
     * Handle method-parameter validation errors from {@code @Validated} controllers (400 Bad Request).
     */
    @ExceptionHandler(ConstraintViolationException.class)
    public ResponseEntity<ProblemDetail> handleConstraintViolationException(
        ConstraintViolationException ex) {
        log.warn("Constraint violation", ex);

        Map<String, List<String>> errors = new LinkedHashMap<>();
        for (ConstraintViolation<?> violation : ex.getConstraintViolations()) {
            String propertyPath = violation.getPropertyPath().toString();
            String field = propertyPath.contains(".")
                ? propertyPath.substring(propertyPath.lastIndexOf('.') + 1)
                : propertyPath;
            errors.computeIfAbsent(field, k -> new ArrayList<>()).add(violation.getMessage());
        }
        return validationProblem(errors);
    }

    @ExceptionHandler(MissingServletRequestParameterException.class)
    public ResponseEntity<ProblemDetail> handleMissingRequestParameter(
        MissingServletRequestParameterException ex) {
        log.warn("Missing request parameter", ex);
        return validationProblem(
            Map.of(ex.getParameterName(), List.of("Required request parameter is missing")));
    }

    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    public ResponseEntity<ProblemDetail> handleRequestParameterTypeMismatch(
        MethodArgumentTypeMismatchException ex) {
        log.warn("Request parameter type mismatch", ExceptionWithoutInput.standingInFor(ex));
        return validationProblem(
            Map.of(ex.getName(), List.of("Request parameter has an invalid value")));
    }

    private ResponseEntity<ProblemDetail> validationProblem(Map<String, List<String>> errors) {
        ProblemDetail problemDetail = ProblemDetailsFactory.problemDetail(
            HttpStatus.BAD_REQUEST,
            TYPE_VALIDATION_ERROR,
            TITLE_VALIDATION_ERROR,
            DETAIL_VALIDATION_ERROR);
        problemDetail.setProperty(PROPERTY_ERRORS, errors);
        return problemEntity(HttpStatus.BAD_REQUEST, problemDetail);
    }

    /**
     * Handle application-level bad-request errors (400 Bad Request).
     */
    @ExceptionHandler(BadRequestException.class)
    public ResponseEntity<ProblemDetail> handleBadRequestException(BadRequestException ex) {
        log.warn("Bad request", ex);
        return problemResponse(
            HttpStatus.BAD_REQUEST, TYPE_BAD_REQUEST, "Bad Request", ex.getMessage());
    }

    @ExceptionHandler(ForbiddenException.class)
    public ResponseEntity<ProblemDetail> handleForbiddenException(ForbiddenException ex) {
        log.warn("Forbidden", ex);
        return problemResponse(HttpStatus.FORBIDDEN, TYPE_FORBIDDEN, "Forbidden", ex.getMessage());
    }

    /**
     * Handle not found errors (404 Not Found).
     */
    @ExceptionHandler(NotFoundException.class)
    public ResponseEntity<ProblemDetail> handleNotFoundException(NotFoundException ex) {
        log.warn("Resource not found", ex);
        return problemResponse(
            HttpStatus.NOT_FOUND, TYPE_NOT_FOUND, "Resource Not Found", ex.getMessage());
    }

    /**
     * Handle conflict errors (409 Conflict).
     */
    @ExceptionHandler(ConflictException.class)
    public ResponseEntity<ProblemDetail> handleConflictException(ConflictException ex) {
        log.warn("Resource conflict", ex);
        return problemResponse(
            HttpStatus.CONFLICT, TYPE_CONFLICT, "Resource Conflict", ex.getMessage());
    }

    private ResponseEntity<ProblemDetail> problemResponse(
        HttpStatus status, URI type, String title, String detail) {
        return problemEntity(
            status, ProblemDetailsFactory.problemDetail(status, type, title, detail));
    }

    private ResponseEntity<ProblemDetail> problemEntity(HttpStatus status, ProblemDetail problem) {
        return ResponseEntity.status(status)
            .contentType(MediaType.APPLICATION_PROBLEM_JSON)
            .body(problem);
    }

    /**
     * Handle optimistic-locking failures from Spring Data (409 Conflict, code {@code STALE_CONCURRENCY_TOKEN}).
     */
    @ExceptionHandler(OptimisticLockingFailureException.class)
    public ResponseEntity<ProblemDetail> handleOptimisticLockingFailure(
        OptimisticLockingFailureException ex) {
        log.warn("Stale-concurrencyToken conflict", ex);

        ProblemDetail problemDetail = ProblemDetailsFactory.problemDetail(
            HttpStatus.CONFLICT,
            TYPE_STALE_CONCURRENCY_TOKEN,
            "Stale Concurrency Token",
            "The record was modified by another request; refresh and try again.");
        problemDetail.setProperty("code", "STALE_CONCURRENCY_TOKEN");
        return problemEntity(HttpStatus.CONFLICT, problemDetail);
    }

    /**
     * Handle outbox write failures (500 Internal Server Error) with a generic message.
     */
    @ExceptionHandler(OutboxWriteException.class)
    public ResponseEntity<ProblemDetail> handleOutboxWriteException(OutboxWriteException ex) {
        LogFields.withTenantMessage(
                LogFields.withReference(log.atError(), OutboxAggregateIds.referenceNumberOf(ex.getAggregateId())),
                NamedValuesText.of(
                    "version", ex.getAggregateVersion(), "correlationId", ex.getCorrelationId()))
            .setCause(ex)
            .log("Outbox write failed");

        return problemResponse(
            HttpStatus.INTERNAL_SERVER_ERROR,
            TYPE_INTERNAL_ERROR,
            TITLE_INTERNAL_ERROR,
            "An error occurred during submission. Please try again.");
    }

    /**
     * Handle any other {@link RuntimeException} (500 Internal Server Error).
     */
    @ExceptionHandler(RuntimeException.class)
    public ResponseEntity<ProblemDetail> handleException(RuntimeException ex) {
        log.error("Unexpected error", ex);

        return problemResponse(
            HttpStatus.INTERNAL_SERVER_ERROR,
            TYPE_INTERNAL_ERROR,
            TITLE_INTERNAL_ERROR,
            "An unexpected error occurred. Please try again later.");
    }
}
