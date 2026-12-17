package uk.gov.defra.trade.imports.animals.outbox;

import com.fasterxml.jackson.core.JsonProcessingException;
import io.micrometer.core.annotation.Timed;
import java.time.Instant;
import java.util.List;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import uk.gov.defra.trade.imports.animals.audit.Action;
import uk.gov.defra.trade.imports.animals.audit.Audit;
import uk.gov.defra.trade.imports.animals.audit.AuditRepository;
import uk.gov.defra.trade.imports.animals.audit.Result;
import uk.gov.defra.trade.imports.animals.configuration.OutboxConfig;
import uk.gov.defra.trade.imports.animals.exceptions.NotFoundException;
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
        int publishedCount = 0;
        for (OutboxEvent event : events) {
            try {
                outboxPublishService.publishToSns(event, topicArn);
                publishedCount++;
            } catch (JsonProcessingException e) {
                OutboxEventLog.about(log.atError(), event)
                    .setCause(e)
                    .log("Outbox event payload is not serializable; manual investigation required");
                break;
            }
        }

        Result result = publishedCount == events.size() ? Result.SUCCESS : Result.FAILURE;
        writeAuditRecord(referenceNumber, events.size(), auditContext, result);
        logReplayOutcome(referenceNumber, auditContext, events.size(), publishedCount, result);
        return events.size();
    }

    private void logReplayOutcome(
        String referenceNumber,
        AuditContext auditContext,
        int foundCount,
        int publishedCount,
        Result result) {
        LogFields.withUserId(
                LogFields.withTenantMessage(
                    LogFields.withReference(result == Result.SUCCESS ? log.atInfo() : log.atWarn(), referenceNumber),
                    NamedValuesText.of("foundCount", foundCount, "publishedCount", publishedCount)),
                auditContext.userId())
            .log(result == Result.SUCCESS ? "Outbox events replayed" : "Outbox replay failed");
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
