package uk.gov.defra.trade.imports.animals.filter;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static uk.gov.defra.trade.imports.animals.filter.RequestTracingFilter.TRACE_ID_HEADER_PROPERTY;
import static uk.gov.defra.trade.imports.animals.notification.NotificationController.HEADER_USER_ID;
import static uk.gov.defra.trade.imports.animals.testsupport.CapturedLogs.*;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.spi.ILoggingEvent;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import uk.gov.defra.trade.imports.animals.notification.AdminNotificationController;
import uk.gov.defra.trade.imports.animals.notification.NotificationService;
import uk.gov.defra.trade.imports.animals.outbox.OutboxReplayService;
import uk.gov.defra.trade.imports.animals.outbox.OutboxService;

@WebMvcTest(AdminNotificationController.class)
@TestPropertySource(properties = {
    "admin.secret=",
    "app.base-url=http://localhost:8085",
    "outbox.sns.topic-arn=arn:aws:sns:eu-west-2:000000000000:unit-test-outbox.fifo"
})
class AdminSecretFilterUnconfiguredTest {

    @Autowired
    private MockMvc mockMvc;

    @Value(TRACE_ID_HEADER_PROPERTY)
    private String traceIdHeader;

    @MockitoBean
    private NotificationService notificationService;

    @MockitoBean
    private OutboxService outboxService;

    @MockitoBean
    private OutboxReplayService outboxReplayService;

    @Test
    void deleteAll_shouldReturn401_whenTheServiceHasNoAdminSecretConfigured() throws Exception {
        mockMvc.perform(delete("/notifications/all")
                .header(AdminSecretFilter.HEADER_NAME, "any-secret-at-all")
                .header(traceIdHeader, "trace-abc")
                .header(HEADER_USER_ID, "user-123"))
            .andExpect(status().isUnauthorized());

        verifyNoInteractions(notificationService);
    }

    @Test
    void deleteAll_shouldReturn401_whenTheServiceHasNoAdminSecretAndNoneIsOffered() throws Exception {
        mockMvc.perform(delete("/notifications/all")
                .header(traceIdHeader, "trace-abc")
                .header(HEADER_USER_ID, "user-123"))
            .andExpect(status().isUnauthorized());

        verifyNoInteractions(notificationService);
    }

    @Test
    void deleteAll_shouldLogTheRefusalUnderAFixedMessageWithItsReasonInEventReason() {
        List<ILoggingEvent> lines = loggedBy(AdminSecretFilter.class, () ->
            mockMvc.perform(delete("/notifications/all")
                    .header(traceIdHeader, "trace-abc")
                    .header(HEADER_USER_ID, "user-123"))
                .andExpect(status().isUnauthorized()));

        ILoggingEvent line = assertOneLine(lines, Level.WARN, "Refused privileged request");
        assertThat(keyValues(line))
            .containsEntry("event.reason", "admin-secret-not-configured");
    }
}
