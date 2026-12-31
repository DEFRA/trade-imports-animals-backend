package uk.gov.defra.trade.imports.animals.integration;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.json.JsonCompareMode;
import org.springframework.test.web.reactive.server.WebTestClient;
import uk.gov.defra.trade.imports.animals.testsupport.JsonBodies;

class ErrorBodiesIT extends IntegrationBase {

    private static final String UNKNOWN_REFERENCE_NUMBER = "GBN-AG-26-000404";

    @BeforeEach
    void setUp() {
        clearStoredNotificationData();
    }

    @Test
    void listWithoutTheOrganisationHeader_shouldAnswerTheBadRequestProblemCarryingTheTraceId() {
        clientWithoutOrganisationHeader()
            .get().uri(NOTIFICATION_ENDPOINT)
            .header(traceIdHeader, "trace-400-header")
            .exchange()
            .expectStatus().isBadRequest()
            .expectBody().json("""
                {
                  "type": "https://api.cdp.defra.cloud/problems/bad-request",
                  "title": "Bad Request",
                  "status": 400,
                  "detail": "Missing required header Trade-Imports-Organisation-Id",
                  "traceId": "trace-400-header"
                }
                """, JsonCompareMode.STRICT);
    }

    @Test
    void listWithPageZero_shouldAnswerTheValidationProblemNamingThePage() {
        webClient("NoAuth")
            .get().uri(NOTIFICATION_ENDPOINT + "?page=0")
            .header(traceIdHeader, "trace-400-page")
            .exchange()
            .expectStatus().isBadRequest()
            .expectBody().json("""
                {
                  "type": "https://api.cdp.defra.cloud/problems/validation-error",
                  "title": "Validation Error",
                  "status": 400,
                  "detail": "Validation failed for one or more fields",
                  "instance": "/notifications",
                  "traceId": "trace-400-page",
                  "errors": {"page": ["must be greater than or equal to 1"]}
                }
                """, JsonCompareMode.STRICT);
    }

    @Test
    void submitWithoutAConcurrencyToken_shouldAnswerTheValidationProblemNamingTheMissingParameter() {
        String referenceNumber = createDraftReference();

        webClient("NoAuth")
            .post().uri(NOTIFICATION_ENDPOINT + "/{referenceNumber}/submit", referenceNumber)
            .header(traceIdHeader, "trace-400-param")
            .exchange()
            .expectStatus().isBadRequest()
            .expectBody().json("""
                {
                  "type": "https://api.cdp.defra.cloud/problems/validation-error",
                  "title": "Validation Error",
                  "status": 400,
                  "detail": "Validation failed for one or more fields",
                  "instance": "/notifications/%s/submit",
                  "traceId": "trace-400-param",
                  "errors": {"concurrencyToken": ["Required request parameter is missing"]}
                }
                """.formatted(referenceNumber), JsonCompareMode.STRICT);
    }

    @Test
    void saveWithABodyThatIsNotJson_shouldAnswerTheMalformedRequestProblem() {
        webClient("NoAuth")
            .post().uri(NOTIFICATION_ENDPOINT)
            .contentType(MediaType.APPLICATION_JSON)
            .header(traceIdHeader, "trace-400-body")
            .bodyValue("{\"notification\":")
            .exchange()
            .expectStatus().isBadRequest()
            .expectBody().json("""
                {
                  "type": "https://api.cdp.defra.cloud/problems/malformed-request",
                  "title": "Malformed Request",
                  "status": 400,
                  "detail": "Request body could not be read. Check the JSON is well-formed, that each date-only field is a date, for example 2026-12-12, and that each timestamp is an RFC 3339 instant, for example 2026-12-12T00:00:00Z",
                  "instance": "/notifications",
                  "traceId": "trace-400-body"
                }
                """, JsonCompareMode.STRICT);
    }

    @Test
    void fulfilmentsOfAnotherOrganisationsNotification_shouldAnswerTheForbiddenProblem() {
        String referenceNumber = createDraftReference();

        webClient("NoAuth", "5900099")
            .get().uri(NOTIFICATION_ENDPOINT + "/{referenceNumber}/fulfilments", referenceNumber)
            .header(traceIdHeader, "trace-403")
            .exchange()
            .expectStatus().isForbidden()
            .expectBody().json("""
                {
                  "type": "https://api.cdp.defra.cloud/problems/forbidden",
                  "title": "Forbidden",
                  "status": 403,
                  "detail": "Cannot read fulfilments for notification with reference number: %1$s organisationId: 5900099",
                  "instance": "/notifications/%1$s/fulfilments",
                  "traceId": "trace-403"
                }
                """.formatted(referenceNumber), JsonCompareMode.STRICT);
    }

    @Test
    void fulfilmentsOfAnUnknownNotification_shouldAnswerTheNotFoundProblem() {
        webClient("NoAuth")
            .get().uri(NOTIFICATION_ENDPOINT + "/{referenceNumber}/fulfilments", UNKNOWN_REFERENCE_NUMBER)
            .header(traceIdHeader, "trace-404")
            .exchange()
            .expectStatus().isNotFound()
            .expectBody().json("""
                {
                  "type": "https://api.cdp.defra.cloud/problems/not-found",
                  "title": "Resource Not Found",
                  "status": 404,
                  "detail": "Cannot find notification with reference number: GBN-AG-26-000404",
                  "instance": "/notifications/GBN-AG-26-000404/fulfilments",
                  "traceId": "trace-404"
                }
                """, JsonCompareMode.STRICT);
    }

    @Test
    void submitWithAStaleConcurrencyToken_shouldAnswerTheStaleConcurrencyTokenProblem() {
        String referenceNumber = createDraftReference();

        submitRequest(webClient("NoAuth"), referenceNumber, currentConcurrencyToken(referenceNumber) + 1)
            .header(traceIdHeader, "trace-409")
            .exchange()
            .expectStatus().isEqualTo(HttpStatus.CONFLICT)
            .expectBody().json("""
                {
                  "type": "https://api.cdp.defra.cloud/problems/stale-concurrency-token",
                  "title": "Stale Concurrency Token",
                  "status": 409,
                  "detail": "The record was modified by another request; refresh and try again.",
                  "instance": "/notifications/%s/submit",
                  "traceId": "trace-409",
                  "code": "STALE_CONCURRENCY_TOKEN"
                }
                """.formatted(referenceNumber), JsonCompareMode.STRICT);
    }

    @Test
    void unknownPath_shouldAnswerTheNotFoundErrorBody() {
        clientWithoutOrganisationHeader()
            .get().uri("/no-such-path")
            .exchange()
            .expectStatus().isNotFound()
            .expectBody().json("""
                {
                  "timestamp": "2026-01-01T00:00:00.000+00:00",
                  "status": 404,
                  "error": "Not Found",
                  "path": "/no-such-path"
                }
                """, JsonBodies.strictExceptFieldMatching("timestamp", "\\d{4}-\\d{2}-\\d{2}T.+"));
    }

    private WebTestClient clientWithoutOrganisationHeader() {
        return WebTestClient.bindToServer()
            .baseUrl("http://localhost:%d".formatted(port))
            .build();
    }
}
