package uk.gov.defra.trade.imports.animals.notification;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static uk.gov.defra.trade.imports.animals.filter.AdminSecretFilterRefusal.assertOnlyRefusalLogged;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static uk.gov.defra.trade.imports.animals.filter.RequestTracingFilter.TRACE_ID_HEADER_PROPERTY;
import static uk.gov.defra.trade.imports.animals.notification.NotificationController.HEADER_USER_ID;
import static uk.gov.defra.trade.imports.animals.testsupport.AdminRequests.deleteAllNotifications;
import static uk.gov.defra.trade.imports.animals.testsupport.CapturedLogs.assertOneLineWithFields;
import static uk.gov.defra.trade.imports.animals.testsupport.CapturedLogs.loggedBy;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.spi.ILoggingEvent;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.Collections;
import java.util.List;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import uk.gov.defra.trade.imports.animals.exceptions.NotFoundException;
import uk.gov.defra.trade.imports.animals.filter.AdminSecretFilter;
import uk.gov.defra.trade.imports.animals.filter.TraderOrganisationHeaderFilter;
import uk.gov.defra.trade.imports.animals.outbox.OutboxEvent;
import uk.gov.defra.trade.imports.animals.outbox.OutboxReplayService;
import uk.gov.defra.trade.imports.animals.outbox.OutboxService;

@WebMvcTest(AdminNotificationController.class)
@AutoConfigureMockMvc(addFilters = true)
@Import(TraderOrganisationHeaderFilter.class)
@TestPropertySource(properties = {
    "admin.secret=test-secret",
    "app.base-url=http://localhost:8085",
    "outbox.sns.topic-arn=arn:aws:sns:eu-west-2:000000000000:unit-test-outbox.fifo"
})
class AdminNotificationControllerTest {

    private static final String ADMIN_SECRET = "test-secret";

    private static final String REF_1 = "GBN-AG-26-ABC001";
    private static final String REF_2 = "GBN-AG-26-ABC002";
    private static final String NONEXISTENT_REF = "GBN-AG-00-000000";

    @Autowired
    private MockMvc mockMvc;

    @Value(TRACE_ID_HEADER_PROPERTY)
    private String traceIdHeader;

    @Autowired
    private ObjectMapper objectMapper;

    @MockitoBean
    private NotificationService notificationService;

    @MockitoBean
    private OutboxService outboxService;

    @MockitoBean
    private OutboxReplayService outboxReplayService;

    @Nested
    class FindAllReferenceNumbers {

        @Test
        void findAllReferenceNumbers_shouldReturnEmptyPage() throws Exception {
            when(notificationService.findAllReferenceNumbers(0)).thenReturn(
                new ReferenceNumberPageResponse(Collections.emptyList(), 0, 25, 0, 0, 0));

            mockMvc.perform(get("/notifications/reference-numbers")
                    .contentType(MediaType.APPLICATION_JSON))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content").isArray())
                .andExpect(jsonPath("$.content").isEmpty())
                .andExpect(jsonPath("$.page").value(0))
                .andExpect(jsonPath("$.size").value(25))
                .andExpect(jsonPath("$.numberOfElements").value(0))
                .andExpect(jsonPath("$.totalElements").value(0))
                .andExpect(jsonPath("$.totalPages").value(0));
        }

        @Test
        void findAllReferenceNumbers_shouldReturnPageOfReferenceNumbers() throws Exception {
            when(notificationService.findAllReferenceNumbers(0)).thenReturn(
                new ReferenceNumberPageResponse(List.of(REF_1, REF_2), 0, 25, 2, 2, 1));

            mockMvc.perform(get("/notifications/reference-numbers")
                    .contentType(MediaType.APPLICATION_JSON))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content.length()").value(2))
                .andExpect(jsonPath("$.content[0]").value(REF_1))
                .andExpect(jsonPath("$.content[1]").value(REF_2))
                .andExpect(jsonPath("$.page").value(0))
                .andExpect(jsonPath("$.size").value(25))
                .andExpect(jsonPath("$.totalElements").value(2))
                .andExpect(jsonPath("$.totalPages").value(1));
        }

        @Test
        void findAllReferenceNumbers_shouldPassPageParam() throws Exception {
            when(notificationService.findAllReferenceNumbers(2)).thenReturn(
                new ReferenceNumberPageResponse(Collections.emptyList(), 2, 25, 0, 120, 5));

            mockMvc.perform(get("/notifications/reference-numbers")
                    .param("page", "2")
                    .contentType(MediaType.APPLICATION_JSON))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.page").value(2))
                .andExpect(jsonPath("$.size").value(25))
                .andExpect(jsonPath("$.totalElements").value(120))
                .andExpect(jsonPath("$.totalPages").value(5));
        }

        @Test
        void findAllReferenceNumbers_shouldNotRequireTheAdminSecret() throws Exception {
            when(notificationService.findAllReferenceNumbers(0)).thenReturn(
                new ReferenceNumberPageResponse(Collections.emptyList(), 0, 25, 0, 0, 0));

            mockMvc.perform(get("/notifications/reference-numbers"))
                .andExpect(status().isOk());

            verify(notificationService).findAllReferenceNumbers(0);
        }
    }

    @Nested
    class GetOutboxEvents {

        @Test
        void getOutboxEvents_shouldReturnEventsForReferenceNumber() throws Exception {
            List<OutboxEvent> events = List.of(
                OutboxEvent.builder().aggregateVersion(1L)
                    .eventType("uk.gov.defra.imports.notification.NotificationSubmitted").build(),
                OutboxEvent.builder().aggregateVersion(2L)
                    .eventType("uk.gov.defra.imports.notification.NotificationSubmitted").build()
            );
            when(outboxService.findByReferenceNumber(REF_1)).thenReturn(events);

            mockMvc.perform(get("/notifications/{referenceNumber}/outbox-events", REF_1)
                    .contentType(MediaType.APPLICATION_JSON))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$").isArray())
                .andExpect(jsonPath("$.length()").value(2))
                .andExpect(jsonPath("$[0].aggregateVersion").value(1))
                .andExpect(jsonPath("$[1].aggregateVersion").value(2));
        }

        @Test
        void getOutboxEvents_shouldReturnEmptyList_whenNoEventsExist() throws Exception {
            when(outboxService.findByReferenceNumber(NONEXISTENT_REF)).thenReturn(List.of());

            mockMvc.perform(get("/notifications/{referenceNumber}/outbox-events", NONEXISTENT_REF)
                    .contentType(MediaType.APPLICATION_JSON))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$").isArray())
                .andExpect(jsonPath("$").isEmpty());
        }
    }

    @Nested
    class ReplayOutboxEvents {

        @Test
        void replay_shouldReturn200WithEventCount_whenEventsExist() throws Exception {
            when(outboxReplayService.replay(eq(REF_1), any(AuditContext.class))).thenReturn(2);

            mockMvc.perform(post("/notifications/{referenceNumber}/replay", REF_1)
                    .header(AdminSecretFilter.HEADER_NAME, ADMIN_SECRET)
                    .header(traceIdHeader, "trace-abc")
                    .header(HEADER_USER_ID, "user-123"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.eventsReplayed").value(2));

            verify(outboxReplayService).replay(REF_1, new AuditContext("trace-abc", "user-123"));
        }

        @Test
        void replay_shouldLogTheReferenceAndTheUserWhoAskedUnderAFixedMessage() {
            when(outboxReplayService.replay(eq(REF_1), any(AuditContext.class))).thenReturn(2);

            List<ILoggingEvent> lines = loggedBy(AdminNotificationController.class, () ->
                mockMvc.perform(post("/notifications/{referenceNumber}/replay", REF_1)
                        .header(AdminSecretFilter.HEADER_NAME, ADMIN_SECRET)
                        .header(traceIdHeader, "trace-abc")
                        .header(HEADER_USER_ID, "user-123"))
                    .andExpect(status().isOk()));

            ILoggingEvent line = assertOneLine(lines, Level.INFO, "Outbox replay requested");
            assertThat(keyValues(line))
                .containsOnlyKeys("event.reference", "user.id")
                .containsEntry("event.reference", REF_1)
                .containsEntry("user.id", "user-123");
        }

        @Test
        void replay_shouldReturn404_whenNoEventsFound() throws Exception {
            when(outboxReplayService.replay(eq(REF_1), any(AuditContext.class)))
                .thenThrow(new NotFoundException("No outbox events found for: " + REF_1));

            mockMvc.perform(post("/notifications/{referenceNumber}/replay", REF_1)
                    .header(AdminSecretFilter.HEADER_NAME, ADMIN_SECRET)
                    .header(traceIdHeader, "trace-abc")
                    .header(HEADER_USER_ID, "user-123"))
                .andExpect(status().isNotFound());
        }

        @Test
        void replay_shouldReturn401_whenAdminSecretIsMissing() throws Exception {
            mockMvc.perform(post("/notifications/{referenceNumber}/replay", REF_1)
                    .header(traceIdHeader, "trace-abc")
                    .header(HEADER_USER_ID, "user-123"))
                .andExpect(status().isUnauthorized());

            verify(outboxReplayService, never()).replay(any(), any());
        }

        @Test
        void replay_shouldReturn400_whenUserIdHeaderIsMissing() throws Exception {
            mockMvc.perform(post("/notifications/{referenceNumber}/replay", REF_1)
                    .header(AdminSecretFilter.HEADER_NAME, ADMIN_SECRET)
                    .header(traceIdHeader, "trace-abc"))
                .andExpect(status().isBadRequest());

            verify(outboxReplayService, never()).replay(any(), any());
        }
    }

    @Nested
    class Delete {

        @Test
        void delete_shouldReturn204_whenAllReferenceNumbersExist() throws Exception {
            List<String> referenceNumbers = List.of(REF_1, REF_2);
            doNothing().when(notificationService).deleteByReferenceNumbers(eq(referenceNumbers), any(AuditContext.class));

            mockMvc.perform(delete("/notifications")
                    .contentType(MediaType.APPLICATION_JSON)
                    .header(AdminSecretFilter.HEADER_NAME, ADMIN_SECRET)
                    .header(traceIdHeader, "trace-abc")
                    .header(HEADER_USER_ID, "user-123")
                    .content(objectMapper.writeValueAsString(referenceNumbers)))
                .andExpect(status().isNoContent());

            verify(notificationService).deleteByReferenceNumbers(referenceNumbers, new AuditContext("trace-abc", "user-123"));
        }

        @Test
        void delete_shouldLogTheReferenceNumbersAndTheUserWhoAskedUnderAFixedMessage() {
            List<String> referenceNumbers = List.of(REF_1, REF_2);

            List<ILoggingEvent> lines = loggedBy(AdminNotificationController.class, () ->
                mockMvc.perform(delete("/notifications")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header(AdminSecretFilter.HEADER_NAME, ADMIN_SECRET)
                        .header(traceIdHeader, "trace-abc")
                        .header(HEADER_USER_ID, "user-123")
                        .content(objectMapper.writeValueAsString(referenceNumbers)))
                    .andExpect(status().isNoContent()));

            ILoggingEvent line = assertOneLine(lines, Level.INFO, "Delete of notifications requested");
            assertThat(keyValues(line))
                .containsOnlyKeys("tenant.message", "user.id")
                .containsEntry("tenant.message", "referenceNumbers " + REF_1 + "," + REF_2)
                .containsEntry("user.id", "user-123");
        }

        @Test
        void delete_shouldReturn404_whenReferenceNumberNotFound() throws Exception {
            List<String> referenceNumbers = List.of(NONEXISTENT_REF);
            doThrow(new NotFoundException(
                "Cannot find notifications with reference numbers: " + NONEXISTENT_REF))
                .when(notificationService).deleteByReferenceNumbers(eq(referenceNumbers), any(AuditContext.class));

            mockMvc.perform(delete("/notifications")
                    .contentType(MediaType.APPLICATION_JSON)
                    .header(AdminSecretFilter.HEADER_NAME, ADMIN_SECRET)
                    .header(traceIdHeader, "trace-abc")
                    .header(HEADER_USER_ID, "user-123")
                    .content(objectMapper.writeValueAsString(referenceNumbers)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.detail").value(
                    "Cannot find notifications with reference numbers: " + NONEXISTENT_REF));
        }

        @Test
        void delete_shouldReturn400_whenListIsEmpty() throws Exception {
            mockMvc.perform(delete("/notifications")
                    .contentType(MediaType.APPLICATION_JSON)
                    .header(AdminSecretFilter.HEADER_NAME, ADMIN_SECRET)
                    .header(traceIdHeader, "trace-abc")
                    .header(HEADER_USER_ID, "user-123")
                    .content("[]"))
                .andExpect(status().isBadRequest());

            verify(notificationService, never()).deleteByReferenceNumbers(any(), any());
        }

        @Test
        void delete_shouldReturn400_whenTraceIdHeaderIsMissing() throws Exception {
            mockMvc.perform(delete("/notifications")
                    .contentType(MediaType.APPLICATION_JSON)
                    .header(AdminSecretFilter.HEADER_NAME, ADMIN_SECRET)
                    .header(HEADER_USER_ID, "user-123")
                    .content(objectMapper.writeValueAsString(List.of(REF_1))))
                .andExpect(status().isBadRequest());

            verify(notificationService, never()).deleteByReferenceNumbers(any(), any());
        }

        @Test
        void delete_shouldReturn400_whenUserIdHeaderIsMissing() throws Exception {
            mockMvc.perform(delete("/notifications")
                    .contentType(MediaType.APPLICATION_JSON)
                    .header(AdminSecretFilter.HEADER_NAME, ADMIN_SECRET)
                    .header(traceIdHeader, "trace-abc")
                    .content(objectMapper.writeValueAsString(List.of(REF_1))))
                .andExpect(status().isBadRequest());

            verify(notificationService, never()).deleteByReferenceNumbers(any(), any());
        }

        @Test
        void delete_shouldReturn401_whenAdminSecretIsMissing() throws Exception {
            mockMvc.perform(delete("/notifications")
                    .contentType(MediaType.APPLICATION_JSON)
                    .header(traceIdHeader, "trace-abc")
                    .header(HEADER_USER_ID, "user-123")
                    .content(objectMapper.writeValueAsString(List.of(REF_1))))
                .andExpect(status().isUnauthorized());

            verifyNoInteractions(notificationService);
        }
    }

    @Nested
    class DeleteAll {

        @Test
        void deleteAll_shouldAnswerWithHowManyWereDeleted() throws Exception {
            when(notificationService.deleteAll(new AuditContext("trace-abc", "user-123"))).thenReturn(4231);

            mockMvc.perform(delete("/notifications/all")
                    .header(AdminSecretFilter.HEADER_NAME, ADMIN_SECRET)
                    .header(traceIdHeader, "trace-abc")
                    .header(HEADER_USER_ID, "user-123"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.notificationsDeleted").value(4231));

            verify(notificationService).deleteAll(new AuditContext("trace-abc", "user-123"));
        }

        @Test
        void deleteAll_shouldAnswerWithZero_whenThereWasNothingToDelete() throws Exception {
            when(notificationService.deleteAll(any(AuditContext.class))).thenReturn(0);

            mockMvc.perform(delete("/notifications/all")
                    .header(AdminSecretFilter.HEADER_NAME, ADMIN_SECRET)
                    .header(traceIdHeader, "trace-abc")
                    .header(HEADER_USER_ID, "user-123"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.notificationsDeleted").value(0));
        }

        @Test
        void deleteAll_shouldNotRequireTheOrganisationHeader() throws Exception {
            when(notificationService.deleteAll(any(AuditContext.class))).thenReturn(1);

            mockMvc.perform(delete("/notifications/all")
                    .header(AdminSecretFilter.HEADER_NAME, ADMIN_SECRET)
                    .header(traceIdHeader, "trace-abc")
                    .header(HEADER_USER_ID, "user-123"))
                .andExpect(status().isOk());
        }

        @Test
        void deleteAll_shouldReturn401_whenAdminSecretIsMissing() throws Exception {
            mockMvc.perform(delete("/notifications/all")
                    .header(traceIdHeader, "trace-abc")
                    .header(HEADER_USER_ID, "user-123"))
                .andExpect(status().isUnauthorized());

            verifyNoInteractions(notificationService);
        }

        @Test
        void deleteAll_shouldReturn401_whenAdminSecretDoesNotMatch() {
            List<ILoggingEvent> lines = loggedBy(AdminSecretFilter.class, () ->
                mockMvc.perform(delete("/notifications/all")
                        .header(AdminSecretFilter.HEADER_NAME, "not-the-secret")
                        .header(traceIdHeader, "trace-abc")
                        .header(HEADER_USER_ID, "user-123"))
                    .andExpect(status().isUnauthorized()));

            ILoggingEvent line = assertOneLine(lines, Level.WARN, "Refused privileged request");
            assertThat(keyValues(line))
                .containsEntry("event.reason", "admin-secret-mismatch")
                .hasSize(1);
            verifyNoInteractions(notificationService);
        }

        @Test
        void deleteAll_shouldLogOneRefusal_whenAdminSecretHeaderIsAbsent() {
            assertOnlyRefusalLogged(
                AdminSecretFilter.class,
                () -> mockMvc.perform(delete("/notifications/all")
                        .header(traceIdHeader, "trace-abc")
                        .header(HEADER_USER_ID, "user-123"))
                    .andExpect(status().isUnauthorized()),
                "admin-secret-header-absent");
            verifyNoInteractions(notificationService);
        }

        @Test
        void deleteAll_shouldLogTheUserWhoAskedUnderAFixedMessage() {
            when(notificationService.deleteAll(any(AuditContext.class))).thenReturn(1);

            List<ILoggingEvent> lines = loggedBy(AdminNotificationController.class, () ->
                mockMvc.perform(delete("/notifications/all")
                        .header(AdminSecretFilter.HEADER_NAME, ADMIN_SECRET)
                        .header(traceIdHeader, "trace-abc")
                        .header(HEADER_USER_ID, "user-123"))
                    .andExpect(status().isOk()));

            ILoggingEvent line =
                assertOneLine(lines, Level.INFO, "Delete of all notifications requested");
            assertThat(keyValues(line)).containsOnlyKeys("user.id").containsEntry("user.id", "user-123");
        }

        @Test
        void deleteAll_shouldReturn400_whenTraceIdHeaderIsMissing() throws Exception {
            mockMvc.perform(delete("/notifications/all")
                    .header(AdminSecretFilter.HEADER_NAME, ADMIN_SECRET)
                    .header(HEADER_USER_ID, "user-123"))
                .andExpect(status().isBadRequest());

            verifyNoInteractions(notificationService);
        }

        @Test
        void deleteAll_shouldReturn400_whenUserIdHeaderIsMissing() throws Exception {
            mockMvc.perform(delete("/notifications/all")
                    .header(AdminSecretFilter.HEADER_NAME, ADMIN_SECRET)
                    .header(traceIdHeader, "trace-abc"))
                .andExpect(status().isBadRequest());

            verifyNoInteractions(notificationService);
        }
    }
}
