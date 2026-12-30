package uk.gov.defra.trade.imports.animals.integration;

import ch.qos.logback.classic.Level;
import com.fasterxml.jackson.databind.JsonNode;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.test.web.servlet.MockMvc;
import uk.gov.defra.trade.imports.animals.accompanyingdocument.DocumentController;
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
import static uk.gov.defra.trade.imports.animals.testsupport.CapturedConsole.captureSystemOutWhileLoggerAt;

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

        JsonNode logJson = console.firstJsonLineWithMessage("Document uploads requested");

        assertThat(logJson.properties())
            .extracting(Map.Entry::getKey)
            .containsExactlyInAnyOrder(
                "@timestamp",
                "log.level",
                "message",
                "ecs.version",
                "service.name",
                "service.version",
                "event",
                "trace",
                "http",
                "url",
                "tenant",
                "log",
                "process");
        assertThat(logJson.path("log.level").asText()).isEqualTo("INFO");
        assertThat(logJson.path("trace").path("id").asText()).isEqualTo("test-trace-123");
        assertThat(logJson.path("http").path("request").path("method").asText()).isEqualTo("GET");
        assertThat(logJson.path("url").path("path").asText()).isEqualTo(DOCUMENT_UPLOADS_PATH);
        assertThat(logJson.path("tenant").path("id").asText()).isEqualTo(DEFAULT_TRADER_ORG_ID);
        assertThat(logJson.path("event").path("reference").asText()).isEqualTo(LOGGING_TEST_REF);
        assertThat(logJson.path("log").path("logger").asText())
            .isEqualTo(DocumentController.class.getName());
    }

    @Test
    void healthEndpoint_shouldBeFilteredFromLogs() throws Exception {
        CapturedConsole console =
                captureSystemOutWhileLoggerAt(
                        RequestTracingFilter.class.getName(),
                        Level.DEBUG,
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

        assertThat(console.firstJsonLineWithMessage("Document uploads requested").has("trace"))
                .isFalse();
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
                    captureSystemOutWhileLoggerAt(
                            RequestTracingFilter.class.getName(),
                            Level.DEBUG,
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
}
