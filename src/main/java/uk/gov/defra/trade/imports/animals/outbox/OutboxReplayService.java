package uk.gov.defra.trade.imports.animals.outbox;

import com.fasterxml.jackson.core.JsonProcessingException;
import io.micrometer.core.annotation.Timed;
import java.time.Instant;
import java.util.List;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import software.amazon.awssdk.services.sns.model.SnsException;
import uk.gov.defra.trade.imports.animals.audit.Action;
import uk.gov.defra.trade.imports.animals.audit.Audit;
import uk.gov.defra.trade.imports.animals.audit.AuditRepository;
import uk.gov.defra.trade.imports.animals.audit.Result;
import uk.gov.defra.trade.imports.animals.configuration.OutboxConfig;
import uk.gov.defra.trade.imports.animals.exceptions.NotFoundException;
import uk.gov.defra.trade.imports.animals.exceptions.TradeImportsAnimalsBackendException;
import uk.gov.defra.trade.imports.animals.notification.AuditContext;

@Service
@Slf4j
@RequiredArgsConstructor
public class OutboxReplayService {

    private final OutboxService outboxService;
    private final OutboxPublishService outboxPublishService;
    private final AuditRepository auditRepository;
    private final OutboxConfig outboxConfig;

    @Timed("service.replay.time")
    public int replay(String referenceNumber, AuditContext auditContext) {
        List<OutboxEvent> events = outboxService.findByReferenceNumber(referenceNumber);
        if (events.isEmpty()) {
            throw new NotFoundException("No outbox events found for: " + referenceNumber);
        }

        String topicArn = outboxConfig.sns().topicArn();
        RuntimeException failure = null;
        for (OutboxEvent event : events) {
            try {
                outboxPublishService.publishToSns(event, topicArn);
            } catch (JsonProcessingException e) {
                logReplayFailure("Outbox event payload is not serializable", referenceNumber, event, e);
                failure = new TradeImportsAnimalsBackendException(
                    "Outbox event payload is not serializable: " + event.getEventId(), e);
                break;
            } catch (SnsException e) {
                logReplayFailure("Failed to publish outbox event to SNS", referenceNumber, event, e);
                failure = e;
                break;
            }
        }

        writeAuditRecord(referenceNumber, events.size(), auditContext,
            failure == null ? Result.SUCCESS : Result.FAILURE);
        if (failure != null) {
            throw failure;
        }
        log.info("Replayed {} event(s) for referenceNumber={} by userId={}",
            events.size(), referenceNumber, auditContext.userId());
        return events.size();
    }

    private void logReplayFailure(
        String reason, String referenceNumber, OutboxEvent event, Throwable cause) {
        log.error("{}: referenceNumber={} eventId={} aggregateId={} version={}",
            reason, referenceNumber, event.getEventId(), event.getAggregateId(),
            event.getAggregateVersion(), cause);
    }

    private void writeAuditRecord(String referenceNumber, int count, AuditContext auditContext, Result result) {
        auditRepository.save(Audit.builder()
            .action(Action.REPLAY_EVENTS)
            .result(result)
            .notificationReferenceNumbers(List.of(referenceNumber))
            .numberOfNotifications(1)
            .numberOfEvents(count)
            .traceId(auditContext.traceId())
            .userId(auditContext.userId())
            .timestamp(Instant.now())
            .build());
    }
}
