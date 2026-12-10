package uk.gov.defra.trade.imports.animals.integration;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.test.web.servlet.MockMvc;
import uk.gov.defra.trade.imports.animals.filter.RequestTracingFilter;
import uk.gov.defra.trade.imports.animals.filter.TraderOrganisationHeaderFilter;
import uk.gov.defra.trade.imports.animals.notification.NotificationRepository;
import uk.gov.defra.trade.imports.animals.testsupport.CapturedConsole;
import uk.gov.defra.trade.imports.animals.testsupport.FailingHealthCheckConfig;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static uk.gov.defra.trade.imports.animals.testsupport.CapturedConsole.captureSystemOut;

@AutoConfigureMockMvc
class EcsLoggingIT extends IntegrationBase {

    private static final String LOGGING_TEST_REF = "LOGGING-TEST";
    private static final String DOCUMENT_UPLOADS_PATH =
        NOTIFICATION_ENDPOINT + "/" + LOGGING_TEST_REF + "/document-uploads";

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private NotificationRepository notificationRepository;

    @BeforeEach
    void setUp() {
        seedDraftNotificationOwnedBy(notificationRepository, LOGGING_TEST_REF);
    }

    @Test
    void requestLogging_shouldProduceEcsJsonFormat() throws Exception {
        CapturedConsole console = captureSystemOut();
        try (console) {
            mockMvc.perform(get(DOCUMENT_UPLOADS_PATH)
                            .header(TraderOrganisationHeaderFilter.ORGANISATION_ID_HEADER, DEFAULT_TRADER_ORG_ID)
                            .header(traceIdHeader, "test-trace-123"))
                    .andExpect(status().isOk());
        }

        JsonNode logJson = requestLogLine(console);

        assertThat(logJson.has("@timestamp")).isTrue();
        assertThat(logJson.has("log.level")).isTrue();
        assertThat(logJson.has("message")).isTrue();

        assertThat(logJson.path("trace").path("id").asText()).isEqualTo("test-trace-123");
        assertThat(logJson.path("http").path("request").path("method").asText()).isEqualTo("GET");
        assertThat(logJson.path("url").path("path").asText()).isEqualTo(DOCUMENT_UPLOADS_PATH);
        assertThat(logJson.path("tenant").path("id").asText()).isEqualTo(DEFAULT_TRADER_ORG_ID);
        assertThat(logJson.path("event").path("reference").asText()).isEqualTo(LOGGING_TEST_REF);
        assertThat(logJson.path("log").path("logger").asText()).isNotBlank();

        assertThat(logJson.has("trace.id")).isFalse();
        assertThat(logJson.has("http.request.method")).isFalse();
        assertThat(logJson.has("url.full")).isFalse();
        assertThat(logJson.has("organisationId")).isFalse();

        assertThat(logJson.has("service.name")).isTrue();
        assertThat(logJson.has("service.version")).isTrue();
    }

    @Test
    void healthEndpoint_shouldBeFilteredFromLogs() throws Exception {
        CapturedConsole console =
                consoleWhileLoggerAtDebug(
                        RequestTracingFilter.class.getName(),
                        () -> {
                            mockMvc.perform(get("/health"))
                                    .andExpect(status().isOk());
                            mockMvc.perform(get("/actuator/info"))
                                    .andExpect(status().isNotFound());
                        });

        assertThat(console.jsonLines())
                .extracting(line -> line.path("url").path("path").asText())
                .contains("/actuator/info");
        assertThat(console.jsonLines())
                .filteredOn(line -> line.path("url").path("path").asText().equals("/health"))
                .isEmpty();
    }

    @Test
    void missingTraceIdHeader_shouldOmitTraceId() throws Exception {
        CapturedConsole console = captureSystemOut();
        try (console) {
            mockMvc.perform(get(DOCUMENT_UPLOADS_PATH)
                            .header(TraderOrganisationHeaderFilter.ORGANISATION_ID_HEADER, DEFAULT_TRADER_ORG_ID))
                    .andExpect(status().isOk());
        }

        assertThat(requestLogLine(console).has("trace")).isFalse();
    }

    @Nested
    @Import(FailingHealthCheckConfig.class)
    class WithAFailingHealthCheck {

        @Autowired
        private MockMvc mockMvcWithFailingHealthCheck;

        @Test
        void healthEndpoint_shouldWriteOnlyTheHealthCheckWarning_whenAHealthCheckFails()
                throws Exception {
            CapturedConsole console =
                    consoleWhileLoggerAtDebug(
                            RequestTracingFilter.class.getName(),
                            () -> {
                                mockMvcWithFailingHealthCheck.perform(get("/health"))
                                        .andExpect(status().isServiceUnavailable());
                                mockMvcWithFailingHealthCheck.perform(get("/actuator/info"))
                                        .andExpect(status().isNotFound());
                            });

            assertThat(console.jsonLines())
                    .extracting(line -> line.path("url").path("path").asText())
                    .contains("/actuator/info");
            assertThat(console.jsonLines())
                    .filteredOn(line -> line.path("url").path("path").asText().equals("/health"))
                    .extracting(
                            line -> line.path("log.level").asText(),
                            line -> line.path("message").asText())
                    .containsExactly(tuple("WARN", "Health check failed"));
        }
    }

    private static CapturedConsole consoleWhileLoggerAtDebug(String loggerName, Requests requests)
            throws Exception {
        Logger logger = (Logger) LoggerFactory.getLogger(loggerName);
        Level configuredLevel = logger.getLevel();
        logger.setLevel(Level.DEBUG);
        CapturedConsole console = captureSystemOut();
        try (console) {
            requests.perform();
        } finally {
            logger.setLevel(configuredLevel);
        }
        return console;
    }

    private static JsonNode requestLogLine(CapturedConsole console) {
        return console.jsonLines().stream()
            .filter(line -> line.path("url").has("path"))
            .findFirst()
            .orElseThrow(() -> new AssertionError("No console line has url.path"));
    }

    @FunctionalInterface
    private interface Requests {
        void perform() throws Exception;
    }
}
