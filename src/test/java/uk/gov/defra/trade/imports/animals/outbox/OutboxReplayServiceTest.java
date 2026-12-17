package uk.gov.defra.trade.imports.animals.outbox;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static uk.gov.defra.trade.imports.animals.testsupport.CapturedLogs.assertOneLineWithFields;
import static uk.gov.defra.trade.imports.animals.testsupport.CapturedLogs.assertOneLineWithFieldsAndCause;
import static uk.gov.defra.trade.imports.animals.testsupport.CapturedLogs.loggedBy;
import static uk.gov.defra.trade.imports.animals.testsupport.OutboxConfigs.TOPIC_ARN;
import static uk.gov.defra.trade.imports.animals.testsupport.OutboxConfigs.outboxConfig;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.spi.ILoggingEvent;
import com.fasterxml.jackson.core.JsonProcessingException;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import software.amazon.awssdk.services.sns.model.SnsException;
import uk.gov.defra.trade.imports.animals.audit.Action;
import uk.gov.defra.trade.imports.animals.audit.Audit;
import uk.gov.defra.trade.imports.animals.audit.AuditRepository;
import uk.gov.defra.trade.imports.animals.audit.Result;
import uk.gov.defra.trade.imports.animals.configuration.OutboxConfig;
import uk.gov.defra.trade.imports.animals.exceptions.NotFoundException;
import uk.gov.defra.trade.imports.animals.notification.AuditContext;

@ExtendWith(MockitoExtension.class)
class OutboxReplayServiceTest {

    private static final String REF = "GBN-AG-26-ABC123";
    private static final AuditContext AUDIT_CTX = new AuditContext("trace-001", "user-abc");

    @Mock
    private OutboxService outboxService;

    @Mock
    private OutboxPublishService outboxPublishService;

    @Mock
    private AuditRepository auditRepository;

    private OutboxReplayService outboxReplayService;

    @BeforeEach
    void setUp() {
        OutboxConfig config = outboxConfig();
        outboxReplayService = new OutboxReplayService(
            outboxService, outboxPublishService, auditRepository, config);
    }

    private static OutboxEvent eventOf(String eventId, long version) {
        return OutboxEvent.builder()
            .aggregateId(OutboxAggregateIds.aggregateIdOf(REF))
            .eventId(eventId)
            .aggregateVersion(version)
            .build();
    }

    @Nested
    class Replay {

        @Test
        void replay_shouldPublishEventsInOrderAndReturnCount() throws JsonProcessingException {
            OutboxEvent v1 = eventOf("evt-1", 1L);
            OutboxEvent v2 = eventOf("evt-2", 2L);
            when(outboxService.findByReferenceNumber(REF)).thenReturn(List.of(v1, v2));

            int result = outboxReplayService.replay(REF, AUDIT_CTX);

            assertThat(result).isEqualTo(2);
            InOrder order = inOrder(outboxPublishService);
            order.verify(outboxPublishService).publishToSns(v1, TOPIC_ARN);
            order.verify(outboxPublishService).publishToSns(v2, TOPIC_ARN);
        }

        @Test
        void replay_shouldWriteAuditRecordAfterSuccessfulPublish() throws JsonProcessingException {
            OutboxEvent v1 = eventOf("evt-1", 1L);
            when(outboxService.findByReferenceNumber(REF)).thenReturn(List.of(v1));
            when(auditRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

            outboxReplayService.replay(REF, AUDIT_CTX);

            ArgumentCaptor<Audit> captor = ArgumentCaptor.forClass(Audit.class);
            verify(auditRepository).save(captor.capture());
            Audit audit = captor.getValue();
            assertThat(audit.getAction()).isEqualTo(Action.REPLAY_EVENTS);
            assertThat(audit.getResult()).isEqualTo(Result.SUCCESS);
            assertThat(audit.getNotificationReferenceNumbers()).containsExactly(REF);
            assertThat(audit.getNumberOfNotifications()).isEqualTo(1);
            assertThat(audit.getNumberOfEvents()).isEqualTo(1);
            assertThat(audit.getTraceId()).isEqualTo("trace-001");
            assertThat(audit.getUserId()).isEqualTo("user-abc");
            assertThat(audit.getTimestamp()).isNotNull();
        }

        @Test
        void replay_shouldThrowNotFoundException_whenNoEventsExist() throws JsonProcessingException {
            when(outboxService.findByReferenceNumber(REF)).thenReturn(List.of());

            assertThatThrownBy(() -> outboxReplayService.replay(REF, AUDIT_CTX))
                .isInstanceOf(NotFoundException.class)
                .hasMessageContaining(REF);

            verify(outboxPublishService, never()).publishToSns(any(), any());
            verify(auditRepository, never()).save(any());
        }

        @Test
        void replay_shouldLogTheReferenceAndTheUser_whenNoEventsExist() {
            when(outboxService.findByReferenceNumber(REF)).thenReturn(List.of());

            List<ILoggingEvent> lines = loggedBy(OutboxReplayService.class, () ->
                assertThatThrownBy(() -> outboxReplayService.replay(REF, AUDIT_CTX))
                    .isInstanceOf(NotFoundException.class));

            assertOneLineWithFields(
                lines,
                Level.WARN,
                "Outbox events to replay not found",
                Map.of(
                    "event.reference", REF,
                    "user.id", "user-abc",
                    "event.reason", "outbox-events-not-found"));
        }

        @Test
        void replay_shouldStopPublishingAndStillWriteAuditRecord_whenFirstEventIsNotSerializable()
            throws JsonProcessingException {
            // Given — two events; the first throws JsonProcessingException
            OutboxEvent v1 = eventOf("evt-1", 1L);
            OutboxEvent v2 = eventOf("evt-2", 2L);
            when(outboxService.findByReferenceNumber(REF)).thenReturn(List.of(v1, v2));
            doThrow(new JsonProcessingException("bad payload") {})
                .when(outboxPublishService).publishToSns(v1, TOPIC_ARN);

            // When
            int result = outboxReplayService.replay(REF, AUDIT_CTX);

            // Then — loop breaks after the failed event; v2 is never attempted
            verify(outboxPublishService).publishToSns(v1, TOPIC_ARN);
            verify(outboxPublishService, never()).publishToSns(eq(v2), any());

            // Audit record is written with FAILURE result and full event count
            ArgumentCaptor<Audit> captor = ArgumentCaptor.forClass(Audit.class);
            verify(auditRepository).save(captor.capture());
            assertThat(captor.getValue().getResult()).isEqualTo(Result.FAILURE);
            assertThat(captor.getValue().getNumberOfEvents()).isEqualTo(2);

            // Return value reflects the total number of events found, not just those published
            assertThat(result).isEqualTo(2);
        }

        @Test
        void replay_shouldStopPublishingAndWriteFailureAuditRecord_whenLaterEventIsNotSerializable()
            throws JsonProcessingException {
            // Given — two events; the second throws JsonProcessingException
            OutboxEvent v1 = eventOf("evt-1", 1L);
            OutboxEvent v2 = eventOf("evt-2", 2L);
            when(outboxService.findByReferenceNumber(REF)).thenReturn(List.of(v1, v2));
            // lenient: strict stubbing would complain that v1 is called without a matching stub
            lenient().doThrow(new JsonProcessingException("bad payload") {})
                .when(outboxPublishService).publishToSns(v2, TOPIC_ARN);

            // When
            outboxReplayService.replay(REF, AUDIT_CTX);

            // Then — v1 published successfully; v2 fails and breaks the loop
            InOrder order = inOrder(outboxPublishService);
            order.verify(outboxPublishService).publishToSns(v1, TOPIC_ARN);
            order.verify(outboxPublishService).publishToSns(v2, TOPIC_ARN);

            // Audit record is written with FAILURE result
            ArgumentCaptor<Audit> captor = ArgumentCaptor.forClass(Audit.class);
            verify(auditRepository).save(captor.capture());
            assertThat(captor.getValue().getResult()).isEqualTo(Result.FAILURE);
        }

        @Test
        void replay_shouldLogTheReplayWithTheUserTheReferenceAndTheFoundAndPublishedCounts() {
            OutboxEvent v1 = eventOf("evt-1", 1L);
            OutboxEvent v2 = eventOf("evt-2", 2L);
            when(outboxService.findByReferenceNumber(REF)).thenReturn(List.of(v1, v2));

            List<ILoggingEvent> lines =
                loggedBy(OutboxReplayService.class, () -> outboxReplayService.replay(REF, AUDIT_CTX));

            assertOneLineWithFields(
                lines,
                Level.INFO,
                "Outbox events replayed",
                Map.of(
                    "event.reference", REF,
                    "user.id", "user-abc",
                    "tenant.message", "foundCount 2, publishedCount 2"));
        }

        @Test
        void replay_shouldLogTheFailedReplayWithTheFoundAndPublishedCounts()
            throws JsonProcessingException {
            OutboxEvent v1 = eventOf("evt-1", 1L);
            OutboxEvent v2 = eventOf("evt-2", 2L);
            when(outboxService.findByReferenceNumber(REF)).thenReturn(List.of(v1, v2));
            lenient().doThrow(new JsonProcessingException("bad payload") {})
                .when(outboxPublishService).publishToSns(v2, TOPIC_ARN);

            List<ILoggingEvent> lines =
                loggedBy(OutboxReplayService.class, () -> outboxReplayService.replay(REF, AUDIT_CTX));

            assertOneLineWithFields(
                lines.stream().filter(event -> event.getLevel() != Level.ERROR).toList(),
                Level.WARN,
                "Outbox replay failed",
                Map.of(
                    "event.reference", REF,
                    "user.id", "user-abc",
                    "tenant.message", "foundCount 2, publishedCount 1"));
        }

        @Test
        void replay_shouldLogTheNotSerializableEventWithTheCauseAndTheReferenceNumber()
            throws JsonProcessingException {
            OutboxEvent v1 = eventOf("evt-1", 1L);
            when(outboxService.findByReferenceNumber(REF)).thenReturn(List.of(v1));
            JsonProcessingException failure = new JsonProcessingException("bad payload") {};
            doThrow(failure).when(outboxPublishService).publishToSns(v1, TOPIC_ARN);

            List<ILoggingEvent> lines =
                loggedBy(OutboxReplayService.class, () -> outboxReplayService.replay(REF, AUDIT_CTX));

            assertOneLineWithFieldsAndCause(
                lines.stream().filter(event -> event.getLevel() == Level.ERROR).toList(),
                Level.ERROR,
                "Outbox event payload is not serializable; manual investigation required",
                Map.of(
                    "event.reference", REF,
                    "tenant.message", "eventId evt-1, version 1"),
                failure.getClass(),
                "bad payload");
        }

        @Test
        void replay_shouldPropagateException_whenSnsPublishFails() throws JsonProcessingException {
            OutboxEvent v1 = eventOf("evt-1", 1L);
            when(outboxService.findByReferenceNumber(REF)).thenReturn(List.of(v1));
            doThrow(SnsException.builder().message("SNS unavailable").build())
                .when(outboxPublishService).publishToSns(v1, TOPIC_ARN);

            assertThatThrownBy(() -> outboxReplayService.replay(REF, AUDIT_CTX))
                .isInstanceOf(SnsException.class);

            verify(auditRepository, never()).save(any());
        }
    }
}
