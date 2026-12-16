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

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.classic.spi.ThrowableProxy;
import com.fasterxml.jackson.core.JsonProcessingException;
import java.util.List;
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
import uk.gov.defra.trade.imports.animals.exceptions.TradeImportsAnimalsBackendException;
import uk.gov.defra.trade.imports.animals.notification.AuditContext;
import uk.gov.defra.trade.imports.animals.testsupport.CapturedLogs;

@ExtendWith(MockitoExtension.class)
class OutboxReplayServiceTest {

    private static final String REF = "GBN-AG-26-ABC123";
    private static final String TOPIC_ARN = "arn:aws:sns:eu-west-2:000000000000:test-topic.fifo";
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
        OutboxConfig config = new OutboxConfig(
            new OutboxConfig.Poller(2000, 10, 500, null, null, true),
            new OutboxConfig.Sns(TOPIC_ARN));
        outboxReplayService = new OutboxReplayService(
            outboxService, outboxPublishService, auditRepository, config);
    }

    @Nested
    class Replay {

        @Test
        void replay_shouldPublishEventsInOrderAndReturnCount() throws JsonProcessingException {
            List<OutboxEvent> events = givenTwoStoredEvents();
            OutboxEvent v1 = events.get(0);
            OutboxEvent v2 = events.get(1);

            int result = outboxReplayService.replay(REF, AUDIT_CTX);

            assertThat(result).isEqualTo(2);
            InOrder order = inOrder(outboxPublishService);
            order.verify(outboxPublishService).publishToSns(v1, TOPIC_ARN);
            order.verify(outboxPublishService).publishToSns(v2, TOPIC_ARN);
        }

        @Test
        void replay_shouldWriteAuditRecordAfterSuccessfulPublish() throws JsonProcessingException {
            OutboxEvent v1 = OutboxEvent.builder().eventId("evt-1").aggregateVersion(1L).build();
            when(outboxService.findByReferenceNumber(REF)).thenReturn(List.of(v1));
            when(auditRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

            outboxReplayService.replay(REF, AUDIT_CTX);

            Audit audit = auditSaved();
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
        void replay_shouldStopPublishingAndStillWriteAuditRecord_whenFirstEventIsNotSerializable()
            throws JsonProcessingException {
            List<OutboxEvent> events = givenTwoStoredEvents();
            OutboxEvent v1 = events.get(0);
            OutboxEvent v2 = events.get(1);
            JsonProcessingException badPayload = new JsonProcessingException("bad payload") {};
            doThrow(badPayload).when(outboxPublishService).publishToSns(eq(v1), eq(TOPIC_ARN));

            assertThatThrownBy(() -> outboxReplayService.replay(REF, AUDIT_CTX))
                .isInstanceOf(TradeImportsAnimalsBackendException.class)
                .hasCause(badPayload);

            verify(outboxPublishService).publishToSns(v1, TOPIC_ARN);
            verify(outboxPublishService, never()).publishToSns(eq(v2), any());
            assertAuditedAs(Result.FAILURE, 2);
        }

        @Test
        void replay_shouldStopPublishingAndWriteFailureAuditRecord_whenLaterEventIsNotSerializable()
            throws JsonProcessingException {
            List<OutboxEvent> events = givenTwoStoredEvents();
            OutboxEvent v1 = events.get(0);
            OutboxEvent v2 = events.get(1);
            lenient().doThrow(new JsonProcessingException("bad payload") {})
                .when(outboxPublishService).publishToSns(eq(v2), eq(TOPIC_ARN));

            assertThatThrownBy(() -> outboxReplayService.replay(REF, AUDIT_CTX))
                .isInstanceOf(TradeImportsAnimalsBackendException.class);

            InOrder order = inOrder(outboxPublishService);
            order.verify(outboxPublishService).publishToSns(v1, TOPIC_ARN);
            order.verify(outboxPublishService).publishToSns(v2, TOPIC_ARN);
            assertAuditedAs(Result.FAILURE, 2);
        }

        @Test
        void replay_shouldRethrowTheSnsException_whenSnsPublishFails() throws JsonProcessingException {
            OutboxEvent v1 = givenTwoStoredEvents().get(0);
            SnsException refused = snsRefusal();
            doThrow(refused).when(outboxPublishService).publishToSns(eq(v1), eq(TOPIC_ARN));

            assertThatThrownBy(() -> outboxReplayService.replay(REF, AUDIT_CTX)).isSameAs(refused);
        }

        @Test
        void replay_shouldNotPublishLaterEvents_whenAnEventFails() throws JsonProcessingException {
            List<OutboxEvent> events = givenTwoStoredEvents();
            OutboxEvent v1 = events.get(0);
            OutboxEvent v2 = events.get(1);
            doThrow(snsRefusal()).when(outboxPublishService).publishToSns(eq(v1), eq(TOPIC_ARN));

            assertThatThrownBy(() -> outboxReplayService.replay(REF, AUDIT_CTX))
                .isInstanceOf(SnsException.class);

            verify(outboxPublishService, never()).publishToSns(eq(v2), any());
        }

        @Test
        void replay_shouldAuditFailure_whenSnsPublishFails() throws JsonProcessingException {
            OutboxEvent v1 = givenTwoStoredEvents().get(0);
            doThrow(snsRefusal()).when(outboxPublishService).publishToSns(eq(v1), eq(TOPIC_ARN));

            assertThatThrownBy(() -> outboxReplayService.replay(REF, AUDIT_CTX))
                .isInstanceOf(SnsException.class);

            assertAuditedAs(Result.FAILURE, 2);
        }

        @Test
        void replay_shouldAuditTraceId_whenSnsPublishFails() throws JsonProcessingException {
            OutboxEvent v1 = givenTwoStoredEvents().get(0);
            doThrow(snsRefusal()).when(outboxPublishService).publishToSns(eq(v1), eq(TOPIC_ARN));

            assertThatThrownBy(() -> outboxReplayService.replay(REF, AUDIT_CTX))
                .isInstanceOf(SnsException.class);

            assertThat(auditSaved().getTraceId()).isEqualTo("trace-001");
        }

        @Test
        void replay_shouldLogEventIdsAndSnsException_whenSnsPublishFails()
            throws JsonProcessingException {
            OutboxEvent v1 = OutboxEvent.builder()
                .eventId("evt-1").aggregateId("agg-1").aggregateVersion(7L).build();
            when(outboxService.findByReferenceNumber(REF)).thenReturn(List.of(v1));
            SnsException refused = snsRefusal();
            doThrow(refused).when(outboxPublishService).publishToSns(eq(v1), eq(TOPIC_ARN));

            List<ILoggingEvent> lines = CapturedLogs.loggedBy(OutboxReplayService.class,
                () -> assertThatThrownBy(() -> outboxReplayService.replay(REF, AUDIT_CTX))
                    .isInstanceOf(SnsException.class));

            assertThat(CapturedLogs.messagesAt(Level.ERROR, lines)).containsExactly(
                "Failed to publish outbox event to SNS: referenceNumber=" + REF
                    + " eventId=evt-1 aggregateId=agg-1 version=7");
            assertThat(loggedThrowable(lines)).isSameAs(refused);
        }

        @Test
        void replay_shouldLogEventIdsAndJsonException_whenPayloadIsNotSerializable()
            throws JsonProcessingException {
            OutboxEvent v1 = OutboxEvent.builder()
                .eventId("evt-1").aggregateId("agg-1").aggregateVersion(7L).build();
            when(outboxService.findByReferenceNumber(REF)).thenReturn(List.of(v1));
            JsonProcessingException badPayload = new JsonProcessingException("bad payload") {};
            doThrow(badPayload).when(outboxPublishService).publishToSns(eq(v1), eq(TOPIC_ARN));

            List<ILoggingEvent> lines = CapturedLogs.loggedBy(OutboxReplayService.class,
                () -> assertThatThrownBy(() -> outboxReplayService.replay(REF, AUDIT_CTX))
                    .isInstanceOf(TradeImportsAnimalsBackendException.class));

            assertThat(CapturedLogs.messagesAt(Level.ERROR, lines)).containsExactly(
                "Outbox event payload is not serializable: referenceNumber=" + REF
                    + " eventId=evt-1 aggregateId=agg-1 version=7");
            assertThat(loggedThrowable(lines)).isSameAs(badPayload);
        }

        @Test
        void replay_shouldLogNoError_whenEveryEventIsPublished() {
            OutboxEvent v1 = OutboxEvent.builder().eventId("evt-1").aggregateVersion(1L).build();
            when(outboxService.findByReferenceNumber(REF)).thenReturn(List.of(v1));

            List<ILoggingEvent> lines = CapturedLogs.loggedBy(OutboxReplayService.class,
                () -> outboxReplayService.replay(REF, AUDIT_CTX));

            assertThat(CapturedLogs.messagesAt(Level.ERROR, lines)).isEmpty();
        }
    }

    private List<OutboxEvent> givenTwoStoredEvents() {
        OutboxEvent v1 = OutboxEvent.builder().eventId("evt-1").aggregateVersion(1L).build();
        OutboxEvent v2 = OutboxEvent.builder().eventId("evt-2").aggregateVersion(2L).build();
        when(outboxService.findByReferenceNumber(REF)).thenReturn(List.of(v1, v2));
        return List.of(v1, v2);
    }

    private static SnsException snsRefusal() {
        return (SnsException) SnsException.builder().message("SNS unavailable").build();
    }

    private Audit auditSaved() {
        ArgumentCaptor<Audit> captor = ArgumentCaptor.forClass(Audit.class);
        verify(auditRepository).save(captor.capture());
        return captor.getValue();
    }

    private void assertAuditedAs(Result result, int numberOfEvents) {
        Audit audit = auditSaved();
        assertThat(audit.getResult()).isEqualTo(result);
        assertThat(audit.getNumberOfEvents()).isEqualTo(numberOfEvents);
    }

    private static Throwable loggedThrowable(List<ILoggingEvent> lines) {
        ILoggingEvent errorLine = lines.stream()
            .filter(line -> line.getLevel() == Level.ERROR)
            .findFirst()
            .orElseThrow();
        return ((ThrowableProxy) errorLine.getThrowableProxy()).getThrowable();
    }
}
