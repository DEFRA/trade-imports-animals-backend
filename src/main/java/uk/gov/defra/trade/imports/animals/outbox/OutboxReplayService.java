package uk.gov.defra.trade.imports.animals.outbox;

import com.fasterxml.jackson.core.JsonProcessingException;
import io.micrometer.core.annotation.Timed;
import java.time.Instant;
import java.util.List;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.slf4j.spi.LoggingEventBuilder;
import org.springframework.stereotype.Service;
import software.amazon.awssdk.services.sns.model.SnsException;
import uk.gov.defra.trade.imports.animals.audit.Action;
import uk.gov.defra.trade.imports.animals.audit.Audit;
import uk.gov.defra.trade.imports.animals.audit.AuditRepository;
import uk.gov.defra.trade.imports.animals.audit.Result;
import uk.gov.defra.trade.imports.animals.configuration.OutboxConfig;
import uk.gov.defra.trade.imports.animals.exceptions.NotFoundException;
import uk.gov.defra.trade.imports.animals.exceptions.TradeImportsAnimalsBackendException;
import uk.gov.defra.trade.imports.animals.logging.LogFields;
import uk.gov.defra.trade.imports.animals.logging.NamedValuesText;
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
            LogFields.withUserId(LogFields.withReference(log.atWarn(), referenceNumber), auditContext.userId())
                .addKeyValue(LogFields.EVENT_REASON, "outbox-events-not-found")
                .log("Outbox events to replay not found");
            throw new NotFoundException("No outbox events found for: " + referenceNumber);
        }

        String topicArn = outboxConfig.sns().topicArn();
        RuntimeException failure = null;
        for (OutboxEvent event : events) {
            try {
                outboxPublishService.publishToSns(event, topicArn);
            } catch (JsonProcessingException e) {
                logReplayFailure("Outbox event payload is not serializable", event, e);
                failure = new TradeImportsAnimalsBackendException(
                    "Outbox event payload is not serializable: " + event.getEventId(), e);
                break;
            } catch (SnsException e) {
                logReplayFailure("Failed to publish outbox event to SNS", event, e);
                failure = e;
                break;
            }
        }

        writeAuditRecord(referenceNumber, events.size(), auditContext,
            failure == null ? Result.SUCCESS : Result.FAILURE);
        if (failure != null) {
            throw failure;
        }
        LogFields.withUserId(
                LogFields.withTenantMessage(
                    LogFields.withReference(log.atInfo(), referenceNumber),
                    NamedValuesText.of("publishedCount", events.size())),
                auditContext.userId())
            .log("Outbox events replayed");
        return events.size();
    }

    private static void logReplayFailure(String message, OutboxEvent event, Throwable cause) {
        LoggingEventBuilder line = OutboxEventLog.about(log.atError(), event)
            .addKeyValue(LogFields.ERROR_TYPE, cause.getClass().getName());
        if (cause.getMessage() != null) {
            line.addKeyValue(LogFields.ERROR_MESSAGE, cause.getMessage());
        }
        line.log(message);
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
