package uk.gov.defra.trade.imports.animals.outbox;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.annotation.Timed;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import software.amazon.awssdk.services.sns.SnsClient;
import software.amazon.awssdk.services.sns.model.MessageAttributeValue;
import software.amazon.awssdk.services.sns.model.PublishRequest;
import software.amazon.awssdk.services.sns.model.SnsException;
import uk.gov.defra.trade.imports.animals.configuration.OutboxConfig;
import uk.gov.defra.trade.imports.animals.logging.LogFields;
import uk.gov.defra.trade.imports.animals.logging.NamedValuesText;
import uk.gov.defra.trade.imports.animals.logging.TraceContext;

@Service
@Slf4j
@RequiredArgsConstructor
public class OutboxPublishService {

    static final String ATTR_EVENT_TYPE = "eventType";
    static final String ATTR_CORRELATION_ID = "correlationId";
    static final String ATTR_SCHEMA_VERSION = "schemaVersion";
    static final String ATTR_SCHEMA_URI = "schemaUri";

    private final OutboxEventRepository outboxEventRepository;
    private final SnsClient snsClient;
    private final ObjectMapper objectMapper;
    private final OutboxConfig outboxConfig;

    @Timed("service.publishUnpublishedEvents.time")
    public int publishUnpublishedEvents() {
        String topicArn = outboxConfig.sns().topicArn();
        if (topicArn == null || topicArn.isBlank()) {
            log.debug("Outbox SNS topic ARN not configured; skipping publish");
            return 0;
        }

        int batchSize = outboxConfig.poller().batchSize();
        int maxEventsPerRun = outboxConfig.poller().maxEventsPerRun();

        int published = 0;
        int handled = 0;
        while (handled < maxEventsPerRun) {
            int pageSize = Math.min(batchSize, maxEventsPerRun - handled);
            List<OutboxEvent> events = outboxEventRepository
                .findByPublishedAtIsNullOrderByTimestampAscAggregateVersionAsc(
                    PageRequest.of(0, pageSize));
            if (events.isEmpty()) {
                break;
            }
            BatchOutcome outcome = publishBatch(events, topicArn);
            published += outcome.published();
            handled += outcome.published() + outcome.skipped();
            if (outcome.stoppedOnError() || events.size() < pageSize) {
                break;
            }
        }
        return published;
    }

    private BatchOutcome publishBatch(List<OutboxEvent> events, String topicArn) {
        int published = 0;
        int skipped = 0;
        for (OutboxEvent event : events) {
            EventOutcome outcome =
                TraceContext.runWithTraceId(correlationIdOf(event), () -> publishOne(event, topicArn));
            if (outcome == EventOutcome.FAILED) {
                return new BatchOutcome(published, skipped, true);
            }
            if (outcome == EventOutcome.PUBLISHED) {
                published++;
            } else {
                skipped++;
            }
        }
        return new BatchOutcome(published, skipped, false);
    }

    private EventOutcome publishOne(OutboxEvent event, String topicArn) {
        if (event.getData() == null) {
            OutboxEventLog.about(log.atError(), event).log("Skipping outbox event with null payload");
            return EventOutcome.SKIPPED;
        }
        try {
            Instant publishedAt = Instant.now().truncatedTo(ChronoUnit.MILLIS);
            event.setPublishedAt(publishedAt);
            publishToSns(event, topicArn);
            outboxEventRepository.save(event);
            return EventOutcome.PUBLISHED;
        } catch (JsonProcessingException e) {
            event.setPublishedAt(null);
            OutboxEventLog.about(log.atError(), event)
                .setCause(e)
                .log("Outbox event payload is not serializable; manual investigation required");
            return EventOutcome.FAILED;
        } catch (SnsException e) {
            event.setPublishedAt(null);
            OutboxEventLog.about(log.atError(), event)
                .setCause(e)
                .log("Failed to publish outbox event");
            return EventOutcome.FAILED;
        }
    }

    private static String correlationIdOf(OutboxEvent event) {
        return event.getMetadata() != null ? event.getMetadata().getCorrelationId() : null;
    }

    private enum EventOutcome { PUBLISHED, SKIPPED, FAILED }

    private record BatchOutcome(int published, int skipped, boolean stoppedOnError) {}

    void publishToSns(OutboxEvent event, String topicArn) throws JsonProcessingException {
        String messageBody = objectMapper.writeValueAsString(event);
        snsClient.publish(PublishRequest.builder()
            .topicArn(topicArn)
            .message(messageBody)
            .messageAttributes(buildMessageAttributes(event))
            .messageGroupId(event.getAggregateId())
            .messageDeduplicationId(event.getEventId())
            .build());
        OutboxEventLog.about(log.atInfo(), event).log("Published outbox event");
    }

    static Map<String, MessageAttributeValue> buildMessageAttributes(OutboxEvent event) {
        OutboxEventMetadata metadata = event.getMetadata();
        Map<String, String> values = new LinkedHashMap<>();
        values.put(ATTR_EVENT_TYPE, event.getEventType());
        values.put(ATTR_CORRELATION_ID, metadata != null ? metadata.getCorrelationId() : null);
        values.put(ATTR_SCHEMA_VERSION, metadata != null ? metadata.getSchemaVersion() : null);
        values.put(ATTR_SCHEMA_URI, metadata != null ? metadata.getSchemaUri() : null);

        Map<String, String> nonBlankValues = nonBlankEntries(values);
        logOmittedAttributes(event, values.keySet(), nonBlankValues.keySet());
        return stringAttributes(nonBlankValues);
    }

    private static Map<String, String> nonBlankEntries(Map<String, String> values) {
        Map<String, String> nonBlank = new LinkedHashMap<>();
        for (Map.Entry<String, String> entry : values.entrySet()) {
            if (entry.getValue() != null && !entry.getValue().isBlank()) {
                nonBlank.put(entry.getKey(), entry.getValue());
            }
        }
        return nonBlank;
    }

    private static void logOmittedAttributes(
        OutboxEvent event, Collection<String> allNames, Collection<String> keptNames) {
        List<String> omitted = allNames.stream().filter(name -> !keptNames.contains(name)).toList();
        if (!omitted.isEmpty()) {
            LogFields.withTenantMessage(
                    LogFields.withReference(
                        log.atWarn(), OutboxAggregateIds.referenceNumberOf(event.getAggregateId())),
                    NamedValuesText.of(
                        "eventId", event.getEventId(),
                        "version", event.getAggregateVersion(),
                        "omittedAttributes", String.join(",", omitted)))
                .log("Omitting blank SNS message attributes");
        }
    }

    private static Map<String, MessageAttributeValue> stringAttributes(Map<String, String> values) {
        Map<String, MessageAttributeValue> attributes = new LinkedHashMap<>();
        values.forEach((name, value) -> attributes.put(name, stringAttribute(value)));
        return attributes;
    }

    private static MessageAttributeValue stringAttribute(String value) {
        return MessageAttributeValue.builder()
            .dataType("String")
            .stringValue(value)
            .build();
    }
}
