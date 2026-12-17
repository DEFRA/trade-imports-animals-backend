package uk.gov.defra.trade.imports.animals.outbox;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.annotation.Timed;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import uk.gov.defra.trade.imports.animals.accompanyingdocument.AccompanyingDocument;
import uk.gov.defra.trade.imports.animals.accompanyingdocument.DocumentService;
import uk.gov.defra.trade.imports.animals.configuration.OutboxConfig;
import uk.gov.defra.trade.imports.animals.exceptions.OutboxWriteException;
import uk.gov.defra.trade.imports.animals.notification.NotificationAggregate;
import uk.gov.defra.trade.imports.animals.notification.NotificationStatus;
import uk.gov.defra.trade.imports.animals.outbox.gbnag.GbnAgEventDataMapper;

@Service
@Slf4j
@RequiredArgsConstructor
public class OutboxService {

    private static final TypeReference<Map<String, Object>> MAP_TYPE = new TypeReference<>() {};

    static final String AGGREGATE_TYPE = "Notification";
    static final String SUB_TYPE = "GBN-AG";
    static final String SCHEMA_VERSION = "1.0.0";
    static final String AGGREGATE_ID_PREFIX = "Imports.Notification.GBN-AG.";
    public static final String EVENT_SCHEMA_DIRECTORY = "schemas/profiles/imports/gb/events/";

    private static final Set<String> SUBMISSION_EVENT_WIRE_VALUES = OutboxEventType.SUBMISSION_EVENTS
        .stream().map(OutboxEventType::value).collect(Collectors.toUnmodifiableSet());

    private static final Set<OutboxEventType> NO_VERSION_ID_EVENTS = Set.of(
        OutboxEventType.NOTIFICATION_CREATED,
        OutboxEventType.NOTIFICATION_EDITED,
        OutboxEventType.NOTIFICATION_DELETED);

    private final OutboxEventRepository outboxEventRepository;
    private final ObjectMapper objectMapper;
    private final GbnAgEventDataMapper gbnAgEventDataMapper;
    private final DocumentService documentService;
    private final OutboxConfig outboxConfig;

    @Timed("service.appendEvent.time")
    public void appendEvent(NotificationAggregate notificationAggregate, OutboxEventType eventType, String requestCorrelationId, Actor actor) {
        String effectiveCorrelationId = correlationIdOf(requestCorrelationId);
        String aggregateId = buildAggregateId(notificationAggregate.getReferenceNumber());

        Optional<OutboxEvent> latestEvent = outboxEventRepository
            .findTopByAggregateIdOrderByAggregateVersionDesc(aggregateId);

        long nextVersion = latestEvent.map(e -> e.getAggregateVersion() + 1).orElse(1L);

        Instant now = Instant.now().truncatedTo(ChronoUnit.MILLIS);

        List<StatusChange> priorChanges = latestEvent
            .map(e -> e.getStatusChanges() != null ? e.getStatusChanges() : List.<StatusChange>of())
            .orElseGet(List::of);

        NotificationStatus lastStatus = priorChanges.isEmpty() ? null
            : priorChanges.getLast().getStatus();

        List<StatusChange> statusChanges;
        if (notificationAggregate.getStatus() != lastStatus) {
            StatusChange currentChange = StatusChange.builder()
                .status(notificationAggregate.getStatus())
                .dateChanged(now)
                .actor(actor)
                .build();
            statusChanges = Stream.concat(priorChanges.stream(), Stream.of(currentChange)).toList();
        } else {
            statusChanges = priorChanges;
        }

        Integer versionId = computeVersionId(aggregateId, eventType);

        List<AccompanyingDocument> claimedScannedDocuments = documentService
            .findClaimedScannedCleanByNotificationReferenceNumber(notificationAggregate.getReferenceNumber());

        Map<String, Object> data = objectMapper.convertValue(
            gbnAgEventDataMapper.toGbnAgEventData(notificationAggregate, versionId, claimedScannedDocuments),
            MAP_TYPE);

        OutboxEvent event = OutboxEvent.builder()
            .eventId(UUID.randomUUID().toString())
            .aggregateId(aggregateId)
            .aggregateType(AGGREGATE_TYPE)
            .subType(SUB_TYPE)
            .aggregateVersion(nextVersion)
            .eventType(eventType.value())
            .timestamp(now)
            .organisationId(notificationAggregate.getOrganisationId())
            .data(data)
            .metadata(OutboxEventMetadata.builder()
                .correlationId(effectiveCorrelationId)
                .schemaVersion(SCHEMA_VERSION)
                .schemaUri(schemaUriOf(eventType))
                .build())
            .actor(actor)
            .statusChanges(statusChanges)
            .build();

        try {
            outboxEventRepository.save(event);
        } catch (DuplicateKeyException e) {
            throw new OutboxWriteException(
                "Duplicate aggregateVersion on outbox insert",
                aggregateId, nextVersion, effectiveCorrelationId, e);
        }

        log.info("Outbox event written: aggregateId={} version={} correlationId={}",
            aggregateId, nextVersion, effectiveCorrelationId);
    }

    private static String correlationIdOf(String requestCorrelationId) {
        if (requestCorrelationId != null && !requestCorrelationId.isBlank()) {
            return requestCorrelationId;
        }
        String generated = UUID.randomUUID().toString();
        log.debug("No request correlation id; generated correlationId={}", generated);
        return generated;
    }

    private String schemaUriOf(OutboxEventType eventType) {
        return outboxConfig.schemas()
            .rawContentUrl(EVENT_SCHEMA_DIRECTORY + eventType.schemaFileName());
    }

    private Integer computeVersionId(String aggregateId, OutboxEventType eventType) {
        if (NO_VERSION_ID_EVENTS.contains(eventType)) {
            return null;
        }
        long submissionCount = outboxEventRepository
            .countByAggregateIdAndEventTypeIn(aggregateId, SUBMISSION_EVENT_WIRE_VALUES);
        boolean mintsNewVersion = SUBMISSION_EVENT_WIRE_VALUES.contains(eventType.value());
        return (int) (mintsNewVersion ? submissionCount + 1 : submissionCount);
    }

    @Timed("service.findByReferenceNumber.time")
    public List<OutboxEvent> findByReferenceNumber(String referenceNumber) {
        String aggregateId = buildAggregateId(referenceNumber);
        return outboxEventRepository.findAllByAggregateIdOrderByAggregateVersionAsc(aggregateId);
    }

    public static String buildAggregateId(String referenceNumber) {
        return AGGREGATE_ID_PREFIX + referenceNumber;
    }
}
