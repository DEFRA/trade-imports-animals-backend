package uk.gov.defra.trade.imports.animals.exceptions;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static uk.gov.defra.trade.imports.animals.logging.LogFields.TRACE_ID;
import static uk.gov.defra.trade.imports.animals.testsupport.CapturedLogs.asWrittenByEcsEncoder;
import static uk.gov.defra.trade.imports.animals.testsupport.CapturedLogs.assertLogsStandInFor;
import static uk.gov.defra.trade.imports.animals.testsupport.CapturedLogs.assertOneLine;
import static uk.gov.defra.trade.imports.animals.testsupport.CapturedLogs.assertOneLineWithFieldsAndCause;
import static uk.gov.defra.trade.imports.animals.testsupport.CapturedLogs.keyValues;
import static uk.gov.defra.trade.imports.animals.testsupport.CapturedLogs.loggedBy;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;

import java.lang.reflect.Method;
import java.net.URI;
import java.util.List;
import java.util.Map;
import java.util.Set;

import jakarta.validation.ConstraintViolation;
import jakarta.validation.ConstraintViolationException;
import jakarta.validation.Path;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.core.MethodParameter;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.mock.http.MockHttpInputMessage;
import org.springframework.validation.BindingResult;
import org.springframework.validation.FieldError;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

class GlobalExceptionHandlerTest {

    private GlobalExceptionHandler exceptionHandler;

    private static final Logger HANDLER_LOGGER =
        (Logger) LoggerFactory.getLogger(GlobalExceptionHandler.class);

    @BeforeEach
    void setUp() {
        exceptionHandler = new GlobalExceptionHandler();
        MDC.clear();
        HANDLER_LOGGER.setLevel(Level.OFF);
    }

    @AfterEach
    void tearDown() {
        MDC.clear();
        HANDLER_LOGGER.setLevel(null);
    }

    @Test
    void handleValidationException_shouldReturnBadRequestWithFieldErrors() {
        String traceId = "test-trace-123";
        MDC.put(TRACE_ID, traceId);

        MethodArgumentNotValidException exception = createValidationException(
            new FieldError("notification", "origin", "must not be null"),
            new FieldError("notification", "commodity", "must not be blank")
        );

        ResponseEntity<ProblemDetail> response = exceptionHandler.handleValidationException(exception);
        ProblemDetail problemDetail = response.getBody();

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(response.getHeaders().getContentType()).isEqualTo(MediaType.APPLICATION_PROBLEM_JSON);
        assertThat(problemDetail).isNotNull();
        assertThat(problemDetail.getStatus()).isEqualTo(HttpStatus.BAD_REQUEST.value());
        assertThat(problemDetail.getTitle()).isEqualTo("Validation Error");
        assertThat(problemDetail.getDetail()).isEqualTo("Validation failed for one or more fields");
        assertThat(problemDetail.getType()).isEqualTo(URI.create("https://api.cdp.defra.cloud/problems/validation-error"));
        assertThat(problemDetail.getProperties()).containsEntry("traceId", traceId);

        @SuppressWarnings("unchecked")
        Map<String, List<String>> errors = (Map<String, List<String>>) problemDetail.getProperties().get("errors");
        assertThat(errors).hasSize(2);
        assertThat(errors.get("origin")).containsExactly("must not be null");
        assertThat(errors.get("commodity")).containsExactly("must not be blank");
    }

    @Test
    void handleConstraintViolationException_shouldReturnBadRequestWithFieldErrors() {
        String traceId = "test-trace-456";
        MDC.put(TRACE_ID, traceId);

        ConstraintViolationException exception = new ConstraintViolationException(Set.of(
            violationAt("findDashboardPage.referenceNumber",
                "must match \"^GBN-AG-\\d{2}-[0-9A-HJ-KM-NP-TV-Z]{6}$\"")));

        ResponseEntity<ProblemDetail> response =
            exceptionHandler.handleConstraintViolationException(exception);
        ProblemDetail problemDetail = response.getBody();

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(problemDetail).isNotNull();
        assertThat(problemDetail.getTitle()).isEqualTo("Validation Error");

        @SuppressWarnings("unchecked")
        Map<String, List<String>> errors =
            (Map<String, List<String>>) problemDetail.getProperties().get("errors");
        assertThat(errors.get("referenceNumber")).containsExactly(
            "must match \"^GBN-AG-\\d{2}-[0-9A-HJ-KM-NP-TV-Z]{6}$\"");
    }

    @Test
    void handleValidationException_shouldHandleNullTraceId() {
        MethodArgumentNotValidException exception = createValidationException(
            new FieldError("notification", "origin", "must not be null")
        );

        ResponseEntity<ProblemDetail> response = exceptionHandler.handleValidationException(exception);
        ProblemDetail problemDetail = response.getBody();

        assertThat(problemDetail).isNotNull();
        assertThat(problemDetail.getStatus()).isEqualTo(HttpStatus.BAD_REQUEST.value());
        Map<String, Object> properties = problemDetail.getProperties();
        assertThat(properties).isNotNull().doesNotContainKey("traceId");
    }

    @Test
    void handleUnreadableRequestBody_shouldReturnBadRequest_withoutEchoingTheParserMessage() {
        String traceId = "test-trace-unreadable-1";
        MDC.put(TRACE_ID, traceId);
        HttpMessageNotReadableException exception = unreadableRequestBodyException();

        ResponseEntity<ProblemDetail> response =
            exceptionHandler.handleUnreadableRequestBody(exception);
        ProblemDetail problemDetail = response.getBody();

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(response.getHeaders().getContentType()).isEqualTo(MediaType.APPLICATION_PROBLEM_JSON);
        assertThat(problemDetail).isNotNull();
        assertThat(problemDetail.getStatus()).isEqualTo(HttpStatus.BAD_REQUEST.value());
        assertThat(problemDetail.getTitle()).isEqualTo("Malformed Request");
        assertThat(problemDetail.getType())
            .isEqualTo(URI.create("https://api.cdp.defra.cloud/problems/malformed-request"));
        assertThat(problemDetail.getProperties()).containsEntry("traceId", traceId);
        assertThat(problemDetail.getDetail())
            .isEqualTo("Request body could not be read. Check the JSON is well-formed, that each "
                + "date-only field is a date, for example 2026-12-12, and that each timestamp is "
                + "an RFC 3339 instant, for example 2026-12-12T00:00:00Z");

        assertThat(problemDetail.getProperties()).doesNotContainKey("errors");

        String[] parserMessageMarkers = {
            "JSON parse error",
            "java.time.LocalDate",
            "DateTimeParseException",
            "1999-07-04T00:00:00Z",
            "NotificationRequest",
            "reference chain"
        };

        assertThat(exception.getMessage()).contains(parserMessageMarkers);

        assertThat(problemDetail.getDetail()).doesNotContain(parserMessageMarkers);
    }

    @Test
    void handleUnreadableRequestBody_shouldLogTheStandInWithoutTheParserMessage() {
        HttpMessageNotReadableException exception = unreadableRequestBodyException();
        List<ILoggingEvent> events = loggedBy(GlobalExceptionHandler.class, Level.WARN,
            () -> exceptionHandler.handleUnreadableRequestBody(exception));

        ILoggingEvent event = assertOneLine(events, Level.WARN, "Unreadable request body");
        assertThat(keyValues(event)).isEmpty();
        assertLogsStandInFor(event, HttpMessageNotReadableException.class);
    }

    @Test
    void handleUnreadableRequestBody_shouldHandleNullTraceId() {
        HttpMessageNotReadableException exception = unreadableRequestBodyException();

        ResponseEntity<ProblemDetail> response =
            exceptionHandler.handleUnreadableRequestBody(exception);
        ProblemDetail problemDetail = response.getBody();

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(problemDetail).isNotNull();
        assertThat(problemDetail.getStatus()).isEqualTo(HttpStatus.BAD_REQUEST.value());
        Map<String, Object> properties = problemDetail.getProperties();
        assertThat(properties).satisfiesAnyOf(
            p -> assertThat(p).isNull(),
            p -> assertThat(p).doesNotContainKey("traceId")
        );
    }

    private static HttpMessageNotReadableException unreadableRequestBodyException() {
        String parserMessage = "JSON parse error: Cannot deserialize value of type "
            + "`java.time.LocalDate` from String \"1999-07-04T00:00:00Z\": Failed to deserialize "
            + "java.time.LocalDate: (java.time.format.DateTimeParseException) Text "
            + "'1999-07-04T00:00:00Z' could not be parsed, unparsed text found at index 10 "
            + "(through reference chain: "
            + "uk.gov.defra.trade.imports.animals.notification.NotificationRequest[\"arrivalDate\"])";
        return new HttpMessageNotReadableException(
            parserMessage,
            new MockHttpInputMessage(
                "{\"arrivalDate\":\"1999-07-04T00:00:00Z\"}".getBytes(UTF_8)));
    }

    @Test
    void handleMissingRequestParameter_shouldReturnBadRequestNamingTheParameter() {
        String traceId = "test-trace-missing-param-1";
        MDC.put(TRACE_ID, traceId);
        MissingServletRequestParameterException exception =
            new MissingServletRequestParameterException("concurrencyToken", "Long");

        ResponseEntity<ProblemDetail> response = exceptionHandler.handleMissingRequestParameter(exception);
        ProblemDetail problemDetail = response.getBody();

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(response.getHeaders().getContentType()).isEqualTo(MediaType.APPLICATION_PROBLEM_JSON);
        assertThat(problemDetail).isNotNull();
        assertThat(problemDetail.getTitle()).isEqualTo("Validation Error");
        assertThat(problemDetail.getType())
            .isEqualTo(URI.create("https://api.cdp.defra.cloud/problems/validation-error"));
        assertThat(problemDetail.getProperties())
            .containsEntry("traceId", traceId)
            .containsEntry("errors", Map.of("concurrencyToken", List.of("Required request parameter is missing")));
    }

    @Test
    void handleMissingRequestParameter_shouldHandleNullTraceId() {
        MissingServletRequestParameterException exception =
            new MissingServletRequestParameterException("concurrencyToken", "Long");

        ResponseEntity<ProblemDetail> response = exceptionHandler.handleMissingRequestParameter(exception);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(response.getBody()).isNotNull();
        assertThat(response.getBody().getProperties()).doesNotContainKey("traceId");
    }

    @Test
    void handleRequestParameterTypeMismatch_shouldReturnBadRequest_withoutEchoingTheValue() {
        String traceId = "test-trace-type-mismatch-1";
        MDC.put(TRACE_ID, traceId);
        MethodArgumentTypeMismatchException exception = typeMismatchException("not-a-number");

        ResponseEntity<ProblemDetail> response = exceptionHandler.handleRequestParameterTypeMismatch(exception);
        ProblemDetail problemDetail = response.getBody();

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(response.getHeaders().getContentType()).isEqualTo(MediaType.APPLICATION_PROBLEM_JSON);
        assertThat(problemDetail).isNotNull();
        assertThat(problemDetail.getTitle()).isEqualTo("Validation Error");
        assertThat(problemDetail.getType())
            .isEqualTo(URI.create("https://api.cdp.defra.cloud/problems/validation-error"));
        assertThat(problemDetail.getProperties())
            .containsEntry("traceId", traceId)
            .containsEntry("errors", Map.of("concurrencyToken", List.of("Request parameter has an invalid value")));
        assertThat(problemDetail.getDetail()).doesNotContain("not-a-number");
    }

    @Test
    void handleRequestParameterTypeMismatch_shouldHandleNullTraceId() {
        ResponseEntity<ProblemDetail> response =
            exceptionHandler.handleRequestParameterTypeMismatch(typeMismatchException("abc"));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(response.getBody()).isNotNull();
        assertThat(response.getBody().getProperties()).doesNotContainKey("traceId");
    }

    @Test
    void handleValidationException_shouldLogTheStandInAndNoRejectedValue() {
        MethodArgumentNotValidException exception = createValidationException(
            new FieldError(
                "notification", "origin", "rejected-origin-value", false, null, null, "must not be null"));

        ILoggingEvent event = assertOneLine(
            loggedBy(GlobalExceptionHandler.class, Level.WARN,
                () -> exceptionHandler.handleValidationException(exception)),
            Level.WARN,
            "Validation error");

        assertThat(keyValues(event)).isEmpty();
        assertLogsStandInFor(event, MethodArgumentNotValidException.class);
        assertThat(asWrittenByEcsEncoder(event).toString()).doesNotContain("rejected-origin-value");
    }

    @Test
    void handleRequestParameterTypeMismatch_shouldLogTheStandInAndNoValue() {
        MethodArgumentTypeMismatchException exception = typeMismatchException("rejected-token-value");

        ILoggingEvent event = assertOneLine(
            loggedBy(GlobalExceptionHandler.class, Level.WARN,
                () -> exceptionHandler.handleRequestParameterTypeMismatch(exception)),
            Level.WARN,
            "Request parameter type mismatch");

        assertThat(keyValues(event)).isEmpty();
        assertLogsStandInFor(event, MethodArgumentTypeMismatchException.class);
        assertThat(asWrittenByEcsEncoder(event).toString()).doesNotContain("rejected-token-value");
    }

    private MethodArgumentTypeMismatchException typeMismatchException(String value) {
        try {
            MethodParameter methodParameter = new MethodParameter(this.getClass().getDeclaredMethod("setUp"), -1);
            return new MethodArgumentTypeMismatchException(
                value, Long.class, "concurrencyToken", methodParameter, new NumberFormatException(value));
        } catch (NoSuchMethodException e) {
            throw new RuntimeException("Failed to create test MethodParameter", e);
        }
    }

    @Test
    void handleNotFoundException_shouldReturnNotFound() {
        String traceId = "test-trace-456";
        MDC.put(TRACE_ID, traceId);
        NotFoundException exception = new NotFoundException("NotificationAggregate with id 12345 not found");

        ResponseEntity<ProblemDetail> response = exceptionHandler.handleNotFoundException(exception);
        ProblemDetail problemDetail = response.getBody();

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(response.getHeaders().getContentType()).isEqualTo(MediaType.APPLICATION_PROBLEM_JSON);
        assertThat(problemDetail).isNotNull();
        assertThat(problemDetail.getStatus()).isEqualTo(HttpStatus.NOT_FOUND.value());
        assertThat(problemDetail.getTitle()).isEqualTo("Resource Not Found");
        assertThat(problemDetail.getDetail()).isEqualTo("NotificationAggregate with id 12345 not found");
        assertThat(problemDetail.getType()).isEqualTo(URI.create("https://api.cdp.defra.cloud/problems/not-found"));
        assertThat(problemDetail.getProperties()).containsEntry("traceId", traceId);
    }

    @Test
    void handleNotFoundException_shouldHandleNullTraceId() {
        NotFoundException exception = new NotFoundException("Resource not found");

        ResponseEntity<ProblemDetail> response = exceptionHandler.handleNotFoundException(exception);
        ProblemDetail problemDetail = response.getBody();

        assertThat(problemDetail).isNotNull();
        assertThat(problemDetail.getStatus()).isEqualTo(HttpStatus.NOT_FOUND.value());
        Map<String, Object> properties = problemDetail.getProperties();
        assertThat(properties).satisfiesAnyOf(
            p -> assertThat(p).isNull(),
            p -> assertThat(p).doesNotContainKey("traceId")
        );
    }

    @Test
    void handleConflictException_shouldReturnConflict() {
        String traceId = "test-trace-789";
        MDC.put(TRACE_ID, traceId);
        ConflictException exception = new ConflictException("NotificationAggregate with reference GBN-AG-26-000001 already exists");

        ResponseEntity<ProblemDetail> response = exceptionHandler.handleConflictException(exception);
        ProblemDetail problemDetail = response.getBody();

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(response.getHeaders().getContentType()).isEqualTo(MediaType.APPLICATION_PROBLEM_JSON);
        assertThat(problemDetail).isNotNull();
        assertThat(problemDetail.getStatus()).isEqualTo(HttpStatus.CONFLICT.value());
        assertThat(problemDetail.getTitle()).isEqualTo("Resource Conflict");
        assertThat(problemDetail.getDetail()).isEqualTo("NotificationAggregate with reference GBN-AG-26-000001 already exists");
        assertThat(problemDetail.getType()).isEqualTo(URI.create("https://api.cdp.defra.cloud/problems/conflict"));
        assertThat(problemDetail.getProperties()).containsEntry("traceId", traceId);
    }

    @Test
    void handleConflictException_shouldHandleNullTraceId() {
        ConflictException exception = new ConflictException("Resource conflict");

        ResponseEntity<ProblemDetail> response = exceptionHandler.handleConflictException(exception);
        ProblemDetail problemDetail = response.getBody();

        assertThat(problemDetail).isNotNull();
        assertThat(problemDetail.getStatus()).isEqualTo(HttpStatus.CONFLICT.value());
        Map<String, Object> properties = problemDetail.getProperties();
        assertThat(properties).satisfiesAnyOf(
            p -> assertThat(p).isNull(),
            p -> assertThat(p).doesNotContainKey("traceId")
        );
    }

    @Test
    void handleOptimisticLockingFailure_shouldReturn409_withStaleConcurrencyTokenCode() {
        String traceId = "test-trace-stale-1";
        MDC.put(TRACE_ID, traceId);
        OptimisticLockingFailureException exception =
            new OptimisticLockingFailureException(
                "Cannot save entity with id 1; version does not match: expected 3, actual 5");

        ResponseEntity<ProblemDetail> response =
            exceptionHandler.handleOptimisticLockingFailure(exception);
        ProblemDetail problemDetail = response.getBody();

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(response.getHeaders().getContentType()).isEqualTo(MediaType.APPLICATION_PROBLEM_JSON);
        assertThat(problemDetail).isNotNull();
        assertThat(problemDetail.getStatus()).isEqualTo(HttpStatus.CONFLICT.value());
        assertThat(problemDetail.getTitle()).isEqualTo("Stale Concurrency Token");
        assertThat(problemDetail.getType())
            .isEqualTo(URI.create("https://api.cdp.defra.cloud/problems/stale-concurrency-token"));
        assertThat(problemDetail.getProperties())
            .containsEntry("traceId", traceId)
            .containsEntry("code", "STALE_CONCURRENCY_TOKEN");
    }

    @Test
    void handleOptimisticLockingFailure_shouldHandleNullTraceId_andStillCarryTheCode() {
        OptimisticLockingFailureException exception = new OptimisticLockingFailureException("stale");

        ResponseEntity<ProblemDetail> response =
            exceptionHandler.handleOptimisticLockingFailure(exception);
        ProblemDetail problemDetail = response.getBody();

        assertThat(problemDetail).isNotNull();
        assertThat(problemDetail.getStatus()).isEqualTo(HttpStatus.CONFLICT.value());
        assertThat(problemDetail.getProperties())
            .containsEntry("code", "STALE_CONCURRENCY_TOKEN")
            .doesNotContainKey("traceId");
    }

    @Test
    void handleBadRequestException_shouldReturnBadRequestWithDetail() {
        String traceId = "test-trace-bad-1";
        MDC.put(TRACE_ID, traceId);
        BadRequestException exception =
            new BadRequestException("Scan callback missing required correlationId in metadata");

        ResponseEntity<ProblemDetail> response = exceptionHandler.handleBadRequestException(exception);
        ProblemDetail problemDetail = response.getBody();

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(response.getHeaders().getContentType()).isEqualTo(MediaType.APPLICATION_PROBLEM_JSON);
        assertThat(problemDetail).isNotNull();
        assertThat(problemDetail.getStatus()).isEqualTo(HttpStatus.BAD_REQUEST.value());
        assertThat(problemDetail.getTitle()).isEqualTo("Bad Request");
        assertThat(problemDetail.getDetail())
            .isEqualTo("Scan callback missing required correlationId in metadata");
        assertThat(problemDetail.getType())
            .isEqualTo(URI.create("https://api.cdp.defra.cloud/problems/bad-request"));
        assertThat(problemDetail.getProperties()).containsEntry("traceId", traceId);
    }

    @Test
    void handleBadRequestException_shouldHandleNullTraceId() {
        BadRequestException exception = new BadRequestException("Bad request");

        ResponseEntity<ProblemDetail> response = exceptionHandler.handleBadRequestException(exception);
        ProblemDetail problemDetail = response.getBody();

        assertThat(problemDetail).isNotNull();
        assertThat(problemDetail.getStatus()).isEqualTo(HttpStatus.BAD_REQUEST.value());
        Map<String, Object> properties = problemDetail.getProperties();
        assertThat(properties).satisfiesAnyOf(
            p -> assertThat(p).isNull(),
            p -> assertThat(p).doesNotContainKey("traceId")
        );
    }

    @Test
    void handleException_shouldReturnInternalServerError_forRuntimeException() {
        String traceId = "test-trace-999";
        MDC.put(TRACE_ID, traceId);
        RuntimeException exception = new RuntimeException("Unexpected database error");

        ResponseEntity<ProblemDetail> response = exceptionHandler.handleException(exception);
        ProblemDetail problemDetail = response.getBody();

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.INTERNAL_SERVER_ERROR);
        assertThat(problemDetail).isNotNull();
        assertThat(problemDetail.getStatus()).isEqualTo(HttpStatus.INTERNAL_SERVER_ERROR.value());
        assertThat(problemDetail.getTitle()).isEqualTo("Internal Server Error");
        assertThat(problemDetail.getDetail()).isEqualTo("An unexpected error occurred. Please try again later.");
        assertThat(problemDetail.getType()).isEqualTo(URI.create("https://api.cdp.defra.cloud/problems/internal-error"));
        assertThat(problemDetail.getProperties()).containsEntry("traceId", traceId);
    }

    @Test
    void handleException_shouldReturnInternalServerError_forIllegalStateException() {
        IllegalStateException exception = new IllegalStateException("Invalid state");

        ResponseEntity<ProblemDetail> response = exceptionHandler.handleException(exception);
        ProblemDetail problemDetail = response.getBody();

        assertThat(problemDetail).isNotNull();
        assertThat(problemDetail.getStatus()).isEqualTo(HttpStatus.INTERNAL_SERVER_ERROR.value());
    }

    @Test
    void handleException_shouldReturnInternalServerError_forIllegalArgumentException() {
        IllegalArgumentException exception = new IllegalArgumentException("Invalid argument");

        ResponseEntity<ProblemDetail> response = exceptionHandler.handleException(exception);
        ProblemDetail problemDetail = response.getBody();

        assertThat(problemDetail).isNotNull();
        assertThat(problemDetail.getStatus()).isEqualTo(HttpStatus.INTERNAL_SERVER_ERROR.value());
    }

    @Test
    void handleException_shouldHandleNullTraceId() {
        RuntimeException exception = new RuntimeException("Error");

        ResponseEntity<ProblemDetail> response = exceptionHandler.handleException(exception);
        ProblemDetail problemDetail = response.getBody();

        assertThat(problemDetail).isNotNull();
        assertThat(problemDetail.getStatus()).isEqualTo(HttpStatus.INTERNAL_SERVER_ERROR.value());
        Map<String, Object> properties = problemDetail.getProperties();
        assertThat(properties).satisfiesAnyOf(
            p -> assertThat(p).isNull(),
            p -> assertThat(p).doesNotContainKey("traceId")
        );
    }

    @Test
    void handleOutboxWriteException_shouldReturn500_withGenericMessage_andNoInternalDetailsLeaked() {
        String traceId = "test-trace-outbox-1";
        MDC.put(TRACE_ID, traceId);
        OutboxWriteException exception = new OutboxWriteException(
            "Duplicate aggregateVersion on outbox insert",
            "Imports.Notification.GBN-AG.GBN-AG-26-ABC123",
            1L,
            "correlation-abc");

        ResponseEntity<ProblemDetail> response = exceptionHandler.handleOutboxWriteException(exception);
        ProblemDetail problemDetail = response.getBody();

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.INTERNAL_SERVER_ERROR);
        assertThat(response.getHeaders().getContentType()).isEqualTo(MediaType.APPLICATION_PROBLEM_JSON);
        assertThat(problemDetail).isNotNull();
        assertThat(problemDetail.getStatus()).isEqualTo(HttpStatus.INTERNAL_SERVER_ERROR.value());
        assertThat(problemDetail.getTitle()).isEqualTo("Internal Server Error");
        assertThat(problemDetail.getType())
            .isEqualTo(URI.create("https://api.cdp.defra.cloud/problems/internal-error"));
        assertThat(problemDetail.getProperties()).containsEntry("traceId", traceId);

        String detail = problemDetail.getDetail();
        assertThat(detail).doesNotContain("aggregateId", "aggregateVersion", "correlationId",
            "Duplicate", "outbox", "GBN-AG-26-ABC123");
    }

    @Test
    void handleOutboxWriteException_shouldHandleNullTraceId() {
        OutboxWriteException exception = new OutboxWriteException(
            "Could not acquire outbox lock",
            "Imports.Notification.GBN-AG.GBN-AG-26-ABC123",
            null,
            "correlation-xyz");

        ResponseEntity<ProblemDetail> response = exceptionHandler.handleOutboxWriteException(exception);
        ProblemDetail problemDetail = response.getBody();

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.INTERNAL_SERVER_ERROR);
        assertThat(problemDetail).isNotNull();
        assertThat(problemDetail.getStatus()).isEqualTo(HttpStatus.INTERNAL_SERVER_ERROR.value());
        Map<String, Object> properties = problemDetail.getProperties();
        assertThat(properties).satisfiesAnyOf(
            p -> assertThat(p).isNull(),
            p -> assertThat(p).doesNotContainKey("traceId")
        );
    }

    @Test
    void handleForbiddenException_shouldReturnForbiddenWithDetail() {
        String traceId = "test-trace-forbidden-1";
        MDC.put(TRACE_ID, traceId);
        String detail = "Fulfilment read denied for referenceNumber=GBN-AG-26-ABC001 organisationId=5900002";

        ResponseEntity<ProblemDetail> response =
            exceptionHandler.handleForbiddenException(new ForbiddenException(detail));
        ProblemDetail problemDetail = response.getBody();

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(response.getHeaders().getContentType()).isEqualTo(MediaType.APPLICATION_PROBLEM_JSON);
        assertThat(problemDetail).isNotNull();
        assertThat(problemDetail.getStatus()).isEqualTo(HttpStatus.FORBIDDEN.value());
        assertThat(problemDetail.getTitle()).isEqualTo("Forbidden");
        assertThat(problemDetail.getDetail()).isEqualTo(detail);
        assertThat(problemDetail.getType())
            .isEqualTo(URI.create("https://api.cdp.defra.cloud/problems/forbidden"));
        assertThat(problemDetail.getProperties()).containsEntry("traceId", traceId);
    }

    @Test
    void handleOutboxWriteException_shouldLogTheReferenceNumberAndTheVersionAndCorrelationIdUnderAFixedMessage() {
        OutboxWriteException exception = new OutboxWriteException(
            "Duplicate aggregateVersion on outbox insert",
            "Imports.Notification.GBN-AG.GBN-AG-26-ABC123",
            4L,
            "correlation-abc",
            new IllegalStateException("duplicate key"));

        List<ILoggingEvent> events = loggedBy(GlobalExceptionHandler.class, Level.ERROR,
            () -> exceptionHandler.handleOutboxWriteException(exception));

        assertOneLineWithFieldsAndCause(
            events,
            Level.ERROR,
            "Outbox write failed",
            Map.of(
                "event.reference", "GBN-AG-26-ABC123",
                "tenant.message", "version 4, correlationId correlation-abc"),
            OutboxWriteException.class,
            "Duplicate aggregateVersion on outbox insert");
    }

    @Test
    void handleException_shouldLogOneErrorWithAFixedMessageAndTheThrowable() {
        RuntimeException exception = new RuntimeException("boom");

        List<ILoggingEvent> events = loggedBy(GlobalExceptionHandler.class, Level.ERROR,
            () -> exceptionHandler.handleException(exception));

        assertOneLineWithFieldsAndCause(
            events, Level.ERROR, "Unexpected error", Map.of(), RuntimeException.class, "boom");
    }

    @Test
    void handleForbiddenException_shouldLogOnceUnderAFixedMessageWithTheThrowable() {
        String detail =
            "Cannot read fulfilments for notification with reference number: "
                + "GBN-AG-26-ABC001 organisationId: 5900002";

        List<ILoggingEvent> events = loggedBy(GlobalExceptionHandler.class, Level.WARN,
            () -> exceptionHandler.handleForbiddenException(new ForbiddenException(detail)));

        assertOneLineWithFieldsAndCause(
            events, Level.WARN, "Forbidden", Map.of(), ForbiddenException.class, detail);
    }

    @Test
    void handleForbiddenException_shouldHandleNullTraceId() {
        ForbiddenException exception = new ForbiddenException("Organisation may not access this resource");

        ResponseEntity<ProblemDetail> response =
            exceptionHandler.handleForbiddenException(exception);
        ProblemDetail problemDetail = response.getBody();

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(problemDetail).isNotNull();
        assertThat(problemDetail.getStatus()).isEqualTo(HttpStatus.FORBIDDEN.value());
        Map<String, Object> properties = problemDetail.getProperties();
        assertThat(properties).satisfiesAnyOf(
            p -> assertThat(p).isNull(),
            p -> assertThat(p).doesNotContainKey("traceId")
        );
    }

    @Test
    void handleConstraintViolationException_shouldLogOneWarningWithTheReasonTheInvalidParametersAndTheThrowable() {
        ConstraintViolationException exception = new ConstraintViolationException(
            "getFulfilments.referenceNumber: must match the reference format",
            Set.of(violationAt("getFulfilments.referenceNumber", "must match the reference format")));

        List<ILoggingEvent> events = loggedBy(GlobalExceptionHandler.class, Level.WARN,
            () -> exceptionHandler.handleConstraintViolationException(exception));

        assertOneLineWithFieldsAndCause(
            events,
            Level.WARN,
            "Constraint violation",
            Map.of(
                "event.reason", "constraint-violation",
                "tenant.message", "invalidParameters referenceNumber"),
            ConstraintViolationException.class,
            exception.getMessage());
    }

    @Test
    void handleMissingRequestParameter_shouldLogOneWarningWithAFixedMessageAndTheThrowable() {
        MissingServletRequestParameterException exception =
            new MissingServletRequestParameterException("concurrencyToken", "Long");

        List<ILoggingEvent> events = loggedBy(GlobalExceptionHandler.class, Level.WARN,
            () -> exceptionHandler.handleMissingRequestParameter(exception));

        assertOneLineWithFieldsAndCause(
            events,
            Level.WARN,
            "Missing request parameter",
            Map.of(),
            MissingServletRequestParameterException.class,
            exception.getMessage());
    }

    @Test
    void handleBadRequestException_shouldLogOneWarningWithAFixedMessageAndTheThrowable() {
        BadRequestException exception =
            new BadRequestException("Scan callback missing required correlationId in metadata");

        List<ILoggingEvent> events = loggedBy(GlobalExceptionHandler.class, Level.WARN,
            () -> exceptionHandler.handleBadRequestException(exception));

        assertOneLineWithFieldsAndCause(
            events,
            Level.WARN,
            "Bad request",
            Map.of(),
            BadRequestException.class,
            "Scan callback missing required correlationId in metadata");
    }

    @Test
    void handleNotFoundException_shouldWriteNoLogLine() {
        NotFoundException exception = new NotFoundException("Notification with id 12345 not found");

        List<ILoggingEvent> events = loggedBy(GlobalExceptionHandler.class, Level.TRACE,
            () -> exceptionHandler.handleNotFoundException(exception));

        assertThat(events).isEmpty();
    }

    @Test
    void handleConflictException_shouldLogOneWarningWithAFixedMessageAndTheThrowable() {
        ConflictException exception = new ConflictException("Notification already exists");

        List<ILoggingEvent> events = loggedBy(GlobalExceptionHandler.class, Level.WARN,
            () -> exceptionHandler.handleConflictException(exception));

        assertOneLineWithFieldsAndCause(
            events,
            Level.WARN,
            "Resource conflict",
            Map.of(),
            ConflictException.class,
            "Notification already exists");
    }

    @Test
    void handleOptimisticLockingFailure_shouldLogOneWarningWithAFixedMessageAndTheThrowable() {
        OptimisticLockingFailureException exception = new OptimisticLockingFailureException("stale");

        List<ILoggingEvent> events = loggedBy(GlobalExceptionHandler.class, Level.WARN,
            () -> exceptionHandler.handleOptimisticLockingFailure(exception));

        assertOneLineWithFieldsAndCause(
            events,
            Level.WARN,
            "Stale-concurrencyToken conflict",
            Map.of(),
            OptimisticLockingFailureException.class,
            "stale");
    }

    private static ConstraintViolation<Object> violationAt(String propertyPath, String message) {
        @SuppressWarnings("unchecked")
        ConstraintViolation<Object> violation = mock(ConstraintViolation.class);
        Path path = mock(Path.class);
        when(path.toString()).thenReturn(propertyPath);
        when(violation.getPropertyPath()).thenReturn(path);
        when(violation.getMessage()).thenReturn(message);
        return violation;
    }

    private MethodArgumentNotValidException createValidationException(FieldError... fieldErrors) {
        try {
            Method testMethod = this.getClass().getDeclaredMethod("setUp");
            MethodParameter methodParameter = new MethodParameter(testMethod, -1);

            BindingResult bindingResult = mock(BindingResult.class);
            when(bindingResult.getFieldErrors()).thenReturn(List.of(fieldErrors));

            return new MethodArgumentNotValidException(methodParameter, bindingResult);
        } catch (NoSuchMethodException e) {
            throw new RuntimeException("Failed to create test MethodParameter", e);
        }
    }
}
