package uk.gov.defra.trade.imports.animals.filter;

import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static uk.gov.defra.trade.imports.animals.filter.AdminSecretFilterRefusal.assertOnlyRefusalLogged;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static uk.gov.defra.trade.imports.animals.filter.RequestTracingFilter.TRACE_ID_HEADER_PROPERTY;
import static uk.gov.defra.trade.imports.animals.testsupport.AdminRequests.deleteAllNotifications;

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
        assertOnlyRefusalLogged(AdminSecretFilter.class, () ->
            mockMvc.perform(delete("/notifications/all")
                    .header(traceIdHeader, "trace-abc")
                    .header(HEADER_USER_ID, "user-123"))
                .andExpect(status().isUnauthorized()),
            "admin-secret-not-configured");
    }
}
