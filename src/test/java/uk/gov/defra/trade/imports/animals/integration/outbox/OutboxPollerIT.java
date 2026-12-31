package uk.gov.defra.trade.imports.animals.integration.outbox;

import static org.assertj.core.api.Assertions.assertThat;
import static uk.gov.defra.trade.imports.animals.testsupport.PublishedEventSchemaUris.publishedEventSchemaUri;

import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.PageRequest;
import software.amazon.awssdk.services.sqs.model.Message;
import tools.jackson.databind.JsonNode;
import uk.gov.defra.trade.imports.animals.configuration.OutboxConfig;
import uk.gov.defra.trade.imports.animals.notification.NotificationAggregate;
import uk.gov.defra.trade.imports.animals.notification.NotificationTestSupport;
import uk.gov.defra.trade.imports.animals.notification.NotificationStatus;
import uk.gov.defra.trade.imports.animals.notification.SaveNotificationDto;
import uk.gov.defra.trade.imports.animals.outbox.OutboxEvent;
import uk.gov.defra.trade.imports.animals.outbox.OutboxPublishService;
import uk.gov.defra.trade.imports.animals.outbox.OutboxAggregateIds;

/**
 * End-to-end integration test for the outbox SNS relay against Floci.
 */
class OutboxPollerIT extends OutboxIntegrationBase {

    private static final String TRACE_PREFIX = "trace-outbox-it-";

    @Autowired
    private OutboxPublishService outboxPublishService;

    @Autowired
    private OutboxConfig outboxConfig;

    @Test
    void publishUnpublishedEvents_shouldDeliverToSnsAndMarkPublishedAt() throws Exception {
        // create → NOTIFICATION_CREATED (v1), submit → NOTIFICATION_SUBMITTED (v2)
        String referenceNumber = createAndSubmitNotification(TRACE_PREFIX + "001");

        int published = outboxPublishService.publishUnpublishedEvents();

        assertThat(published).isEqualTo(2);

        OutboxEvent submittedEvent = outboxEventRepository.findAll().stream()
            .filter(e -> e.getEventType().endsWith("NotificationSubmitted"))
            .findFirst().orElseThrow();
        assertThat(submittedEvent.getPublishedAt()).isNotNull();

        List<Message> messages = awaitSqsMessages(2);
        JsonNode snsEnvelope = snsEnvelopeByAggregateVersion(messages, 2L);
        JsonNode publishedMessage = objectMapper.readTree(snsEnvelope.get("Message").asString());
        assertThat(publishedMessage.get("aggregateVersion").asLong()).isEqualTo(2L);
        assertThat(publishedMessage.get("eventId").asString()).isEqualTo(submittedEvent.getEventId());
        assertThat(publishedMessage.get("aggregateId").asString()).isEqualTo(
            submittedEvent.getAggregateId());
        assertThat(publishedMessage.get("aggregateType").asString()).isEqualTo("Notification");
        assertThat(publishedMessage.get("subType").asString()).isEqualTo("GBN-AG");
        assertThat(publishedMessage.get("eventType").asString())
            .isEqualTo("uk.gov.defra.imports.notification.NotificationSubmitted");
        assertThat(publishedMessage.get("timestamp")).isNotNull();
        assertThat(publishedMessage.get("metadata").get("correlationId").asString())
            .isEqualTo(TRACE_PREFIX + "001");
        assertThat(publishedMessage.get("metadata").get("schemaVersion").asString())
            .isEqualTo("1.0.0");
        String submittedSchemaUri = publishedEventSchemaUri(
            outboxConfig, "gbn-ag-event-notification-submitted-v1.schema.json");
        assertThat(publishedMessage.get("metadata").get("schemaUri").asString())
            .isEqualTo(submittedSchemaUri);
        assertThat(publishedMessage.get("data").get("exchangedDocument").get("identifier")
            .asString()).isEqualTo(referenceNumber);
        assertThat(publishedMessage.get("data").get("exchangedDocument").get("versionId")
            .textValue()).isEqualTo("1");
        assertThat(publishedMessage.has("publishedAt")).isFalse();

        JsonNode attributes = snsEnvelope.get("MessageAttributes");
        assertThat(attributes.get("eventType").get("Value").asString())
            .isEqualTo("uk.gov.defra.imports.notification.NotificationSubmitted");
        assertThat(attributes.get("correlationId").get("Value").asString())
            .isEqualTo(TRACE_PREFIX + "001");
        assertThat(attributes.get("schemaVersion").get("Value").asString()).isEqualTo("1.0.0");
        assertThat(attributes.get("schemaUri").get("Value").asString()).isEqualTo(submittedSchemaUri);
    }

    @Test
    void publishUnpublishedEvents_shouldDeliverStoredEventWithBlankAttributes() throws Exception {
        OutboxEvent seeded = seedUnpublishedEventWithBlankAttributes("GBN-AG-26-BLANK1");

        assertThat(outboxPublishService.publishUnpublishedEvents()).isEqualTo(1);

        assertThat(outboxEventRepository.findById(seeded.getEventId()).orElseThrow().getPublishedAt())
            .isNotNull();
        assertOnlyEventTypeAttributeDelivered(awaitSqsMessage());
    }

    @Test
    void publishUnpublishedEvents_shouldDeliverEventWithGeneratedCorrelationId_whenRequestHasNoTracingHeader()
        throws Exception {
        webClient("NoAuth")
            .post().uri(NOTIFICATION_ENDPOINT)
            .bodyValue(SaveNotificationDto.of(minimalNotificationDto()))
            .exchange().expectStatus().isOk();

        OutboxEvent stored = outboxEventRepository.findAll().getFirst();
        assertThat(stored.getMetadata().getCorrelationId()).isNotBlank();

        assertThat(outboxPublishService.publishUnpublishedEvents()).isEqualTo(1);

        JsonNode attributes = objectMapper.readTree(awaitSqsMessage().body()).get("MessageAttributes");
        assertThat(attributes.get("correlationId").get("Value").asString())
            .isEqualTo(stored.getMetadata().getCorrelationId());
    }

    @Test
    void publishUnpublishedEvents_shouldNotRepublishAlreadyPublishedEvents() {
        // create → NOTIFICATION_CREATED (v1), submit → NOTIFICATION_SUBMITTED (v2)
        createAndSubmitNotification(TRACE_PREFIX + "002");
        assertThat(outboxPublishService.publishUnpublishedEvents()).isEqualTo(2);

        purgeQueue();
        assertThat(outboxEventRepository.findAll()).allMatch(e -> e.getPublishedAt() != null);

        assertThat(outboxPublishService.publishUnpublishedEvents()).isZero();
        assertThat(receiveMessages()).isEmpty();
    }

    @Test
    void publishUnpublishedEvents_shouldPublishAggregateVersionsInOrder() throws Exception {
        // create → NOTIFICATION_CREATED (v1), submit → NOTIFICATION_SUBMITTED (v2)
        String referenceNumber = createAndSubmitNotification("trace-v1");
        NotificationAggregate notificationAggregate = NotificationTestSupport.findByReferenceNumber(mongoTemplate, 
                referenceNumber)
            .orElseThrow();
        notificationAggregate.setStatus(NotificationStatus.DRAFT);
        notificationRepository.save(notificationAggregate);

        // direct status reset adds no outbox event; second submit → NOTIFICATION_SUBMITTED (v3)
        submitNotification(referenceNumber, "trace-v2");

        List<OutboxEvent> unpublished = outboxEventRepository.findAll().stream()
            .filter(e -> e.getPublishedAt() == null)
            .toList();
        assertThat(unpublished).hasSize(3);

        assertThat(outboxPublishService.publishUnpublishedEvents()).isEqualTo(3);

        List<OutboxEvent> publishedEvents = outboxEventRepository.findAll().stream()
            .sorted(Comparator.comparingLong(OutboxEvent::getAggregateVersion))
            .toList();
        assertThat(publishedEvents.get(0).getAggregateVersion()).isEqualTo(1L);
        assertThat(publishedEvents.get(1).getAggregateVersion()).isEqualTo(2L);
        assertThat(publishedEvents.get(2).getAggregateVersion()).isEqualTo(3L);
        assertThat(publishedEvents).allMatch(e -> e.getPublishedAt() != null);

        // v2 carries trace-v1 (first submit), v3 carries trace-v2 (second submit)
        List<Message> messages = awaitSqsMessages(3);
        JsonNode firstSubmitEnvelope = snsEnvelopeByAggregateVersion(messages, 2L);
        JsonNode secondSubmitEnvelope = snsEnvelopeByAggregateVersion(messages, 3L);
        assertThat(
            firstSubmitEnvelope.get("MessageAttributes").get("correlationId").get("Value").asString())
            .isEqualTo("trace-v1");
        assertThat(secondSubmitEnvelope.get("MessageAttributes").get("correlationId").get("Value")
            .asString())
            .isEqualTo("trace-v2");

        JsonNode firstPayload = objectMapper.readTree(firstSubmitEnvelope.get("Message").asString());
        JsonNode secondPayload = objectMapper.readTree(
            secondSubmitEnvelope.get("Message").asString());
        assertThat(firstPayload.get("aggregateVersion").asLong()).isEqualTo(2L);
        assertThat(secondPayload.get("aggregateVersion").asLong()).isEqualTo(3L);
        assertThat(
            firstPayload.get("data").get("exchangedDocument").get("identifier").asString()).isEqualTo(
            referenceNumber);
        assertThat(secondPayload.get("data").get("exchangedDocument").get("identifier")
            .asString()).isEqualTo(referenceNumber);
        assertThat(firstPayload.has("publishedAt")).isFalse();
        assertThat(secondPayload.has("publishedAt")).isFalse();
    }

    @Test
    void unpublishedEvents_shouldQueueOldestFirst_whenAggregateIdsSortAgainstWriteOrder() {
        // Given — the older event belongs to the higher-sorting aggregate id
        outboxEventRepository.save(
            unpublishedEvent("zzz-aggregate", "event-older", Instant.parse("2026-01-15T10:00:00Z")));
        outboxEventRepository.save(
            unpublishedEvent("aaa-aggregate", "event-newer", Instant.parse("2026-01-15T10:00:05Z")));

        // When
        List<OutboxEvent> queued = outboxEventRepository
            .findByPublishedAtIsNullOrderByTimestampAscAggregateVersionAsc(PageRequest.of(0, 10));

        // Then
        assertThat(queued).extracting(OutboxEvent::getEventId)
            .containsExactly("event-older", "event-newer");
    }

    @Test
    void publishUnpublishedEvents_shouldDeliverNotificationEditedToSns() throws Exception {
        // create → NOTIFICATION_CREATED (v1), page save → NOTIFICATION_EDITED (v2)
        String referenceNumber = createAndSaveNotification(TRACE_PREFIX + "edited-001");

        int published = outboxPublishService.publishUnpublishedEvents();
        assertThat(published).isEqualTo(2);

        OutboxEvent editedEvent = outboxEventRepository.findAll().stream()
            .filter(e -> e.getEventType().endsWith("NotificationEdited"))
            .findFirst().orElseThrow();
        assertThat(editedEvent.getPublishedAt()).isNotNull();

        List<Message> messages = awaitSqsMessages(2);
        JsonNode snsEnvelope = snsEnvelopeByAggregateVersion(messages, 2L);
        JsonNode publishedMessage = objectMapper.readTree(snsEnvelope.get("Message").asString());
        assertThat(publishedMessage.get("aggregateVersion").asLong()).isEqualTo(2L);
        assertThat(publishedMessage.get("eventType").asString())
            .isEqualTo("uk.gov.defra.imports.notification.NotificationEdited");
        assertThat(publishedMessage.get("metadata").get("correlationId").asString())
            .isEqualTo(TRACE_PREFIX + "edited-001");
        assertThat(publishedMessage.get("data").get("exchangedDocument").get("identifier").asString())
            .isEqualTo(referenceNumber);
        assertThat(publishedMessage.has("publishedAt")).isFalse();

        JsonNode attributes = snsEnvelope.get("MessageAttributes");
        assertThat(attributes.get("eventType").get("Value").asString())
            .isEqualTo("uk.gov.defra.imports.notification.NotificationEdited");
        assertThat(attributes.get("correlationId").get("Value").asString())
            .isEqualTo(TRACE_PREFIX + "edited-001");
    }

    @Test
    void publishUnpublishedEvents_shouldIncrementAggregateVersion_acrossPageSaveAndSubmit()
        throws Exception {
        // create → NOTIFICATION_CREATED (v1), page save → NOTIFICATION_EDITED (v2),
        // submit → NOTIFICATION_SUBMITTED (v3)
        String referenceNumber = createAndSaveNotification("trace-page-save");

        submitNotification(referenceNumber, "trace-submit");

        assertThat(outboxPublishService.publishUnpublishedEvents()).isEqualTo(3);

        List<OutboxEvent> events = outboxEventRepository.findAll().stream()
            .sorted(Comparator.comparingLong(OutboxEvent::getAggregateVersion))
            .toList();
        assertThat(events).hasSize(3);
        assertThat(events.get(0).getEventType())
            .isEqualTo("uk.gov.defra.imports.notification.NotificationCreated");
        assertThat(events.get(0).getAggregateVersion()).isEqualTo(1L);
        assertThat(events.get(1).getEventType())
            .isEqualTo("uk.gov.defra.imports.notification.NotificationEdited");
        assertThat(events.get(1).getAggregateVersion()).isEqualTo(2L);
        assertThat(events.get(2).getEventType())
            .isEqualTo("uk.gov.defra.imports.notification.NotificationSubmitted");
        assertThat(events.get(2).getAggregateVersion()).isEqualTo(3L);
        assertThat(events).allMatch(e -> e.getPublishedAt() != null);
    }

    @Test
    void publishUnpublishedEvents_shouldNotSerialiseEventsForDifferentNotifications()
        throws Exception {
        // Given — two notifications, so two distinct aggregateIds and two message groups
        String firstReference = createNewNotification("trace-group-a").getReferenceNumber();
        String secondReference = createNewNotification("trace-group-b").getReferenceNumber();
        assertThat(firstReference).isNotEqualTo(secondReference);

        // When
        assertThat(outboxPublishService.publishUnpublishedEvents()).isEqualTo(2);

        // Then — both are in flight at once, which one message group could never be
        List<Message> inFlight = awaitInFlightMessages(2);
        try {
            assertThat(List.of(aggregateIdOf(inFlight.get(0)),
                aggregateIdOf(inFlight.get(1))))
                .containsExactlyInAnyOrder(
                    OutboxAggregateIds.aggregateIdOf(firstReference),
                    OutboxAggregateIds.aggregateIdOf(secondReference));
        } finally {
            inFlight.forEach(this::deleteMessage);
        }
    }

    private String aggregateIdOf(Message message) throws Exception {
        return objectMapper.readTree(objectMapper.readTree(message.body()).get("Message").asString())
            .get("aggregateId").asString();
    }
}
