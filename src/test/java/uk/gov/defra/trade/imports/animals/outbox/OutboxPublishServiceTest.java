package uk.gov.defra.trade.imports.animals.outbox;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static uk.gov.defra.trade.imports.animals.testsupport.CapturedLogs.assertOneLineWithFields;
import static uk.gov.defra.trade.imports.animals.testsupport.CapturedLogs.assertOneLineWithFieldsAndCause;
import static uk.gov.defra.trade.imports.animals.logging.LogFields.TRACE_ID;
import static uk.gov.defra.trade.imports.animals.testsupport.CapturedLogs.eventsWithMessage;
import static uk.gov.defra.trade.imports.animals.testsupport.CapturedLogs.loggedBy;
import static uk.gov.defra.trade.imports.animals.testsupport.OutboxConfigs.TOPIC_ARN;
import static uk.gov.defra.trade.imports.animals.testsupport.OutboxConfigs.outboxConfig;
import static uk.gov.defra.trade.imports.animals.testsupport.OutboxConfigs.outboxConfigWithMaxEventsPerRun;
import static uk.gov.defra.trade.imports.animals.testsupport.OutboxConfigs.outboxConfigWithTopicArn;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.spi.ILoggingEvent;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.slf4j.MDC;
import org.springframework.data.domain.Pageable;
import software.amazon.awssdk.services.sns.SnsClient;
import software.amazon.awssdk.services.sns.model.MessageAttributeValue;
import software.amazon.awssdk.services.sns.model.PublishRequest;
import software.amazon.awssdk.services.sns.model.PublishResponse;
import software.amazon.awssdk.services.sns.model.SnsException;

@ExtendWith(MockitoExtension.class)
class OutboxPublishServiceTest {

    private static final String REFERENCE_NUMBER = "GBN-AG-26-ABC123";
    private static final String AGGREGATE_ID = OutboxAggregateIds.aggregateIdOf(REFERENCE_NUMBER);
    private static final String HIGHER_SORTING_REFERENCE_NUMBER = "GBN-AG-26-ZZZ999";
    private static final String HIGHER_SORTING_AGGREGATE_ID =
        OutboxAggregateIds.aggregateIdOf(HIGHER_SORTING_REFERENCE_NUMBER);
    private static final String STORED_SCHEMA_URI = "https://schemas.test/event-schema.json";

    @Mock
    private OutboxEventRepository outboxEventRepository;

    @Mock
    private SnsClient snsClient;

    private OutboxPublishService outboxPublishService;

    @BeforeEach
    void setUp() {
        ObjectMapper objectMapper = createObjectMapper();
        outboxPublishService = new OutboxPublishService(
            outboxEventRepository, snsClient, objectMapper, outboxConfig());
    }

    @Nested
    class PublishUnpublishedEvents {

        @Test
        void shouldPublishFullEnvelopeWithMessageAttributes_andSetPublishedAt() throws Exception {
            OutboxEvent event = unpublishedEvent(REFERENCE_NUMBER, 1L, "trace-001");
            when(outboxEventRepository
                .findByPublishedAtIsNullOrderByTimestampAscAggregateVersionAsc(any(Pageable.class)))
                .thenReturn(List.of(event));
            when(outboxEventRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

            int published = outboxPublishService.publishUnpublishedEvents();

            assertThat(published).isEqualTo(1);
            assertThat(event.getPublishedAt()).isNotNull();

            ArgumentCaptor<PublishRequest> captor = ArgumentCaptor.forClass(PublishRequest.class);
            verify(snsClient).publish(captor.capture());
            PublishRequest request = captor.getValue();
            assertThat(request.topicArn()).isEqualTo(TOPIC_ARN);
            assertThat(request.messageGroupId()).isEqualTo(AGGREGATE_ID);
            assertThat(request.messageDeduplicationId()).isEqualTo("event-1");
            assertPublishedEnvelope(request.message(), event);
            assertThat(request.messageAttributes().get(OutboxPublishService.ATTR_EVENT_TYPE).stringValue())
                .isEqualTo(OutboxEventType.NOTIFICATION_SUBMITTED.value());
            assertThat(request.messageAttributes().get(OutboxPublishService.ATTR_CORRELATION_ID).stringValue())
                .isEqualTo("trace-001");
            assertThat(request.messageAttributes().get(OutboxPublishService.ATTR_SCHEMA_VERSION).stringValue())
                .isEqualTo("1.0.0");
            assertThat(request.messageAttributes().get(OutboxPublishService.ATTR_SCHEMA_URI).stringValue())
                .isEqualTo(STORED_SCHEMA_URI);
        }

        @Test
        void shouldSetPublishedAtForSavedEventButIgnoredForSentEvent() throws Exception {
            OutboxEvent event = unpublishedEvent(REFERENCE_NUMBER, 1L, "trace-001");
            when(outboxEventRepository
                .findByPublishedAtIsNullOrderByTimestampAscAggregateVersionAsc(any(Pageable.class)))
                .thenReturn(List.of(event));
            when(outboxEventRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

            ArgumentCaptor<PublishRequest> publishCaptor = ArgumentCaptor.forClass(PublishRequest.class);

            outboxPublishService.publishUnpublishedEvents();

            verify(snsClient).publish(publishCaptor.capture());
            assertThat(event.getPublishedAt()).isNotNull();
            JsonNode envelope = createObjectMapper().readTree(publishCaptor.getValue().message());
            assertThat(envelope.get("publishedAt")).isNull();
        }

        @Test
        void shouldUseMillisecondPrecisionForPublishedAt() {
            OutboxEvent event = unpublishedEvent(REFERENCE_NUMBER, 1L, "trace-001");
            when(outboxEventRepository
                .findByPublishedAtIsNullOrderByTimestampAscAggregateVersionAsc(any(Pageable.class)))
                .thenReturn(List.of(event));
            when(outboxEventRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

            outboxPublishService.publishUnpublishedEvents();

            assertThat(event.getPublishedAt().getNano() % 1_000_000).isZero();
        }

        @Test
        void shouldPublishBeforePersistingPublishedAt() {
            OutboxEvent event = unpublishedEvent(REFERENCE_NUMBER, 1L, "trace-001");
            when(outboxEventRepository
                .findByPublishedAtIsNullOrderByTimestampAscAggregateVersionAsc(any(Pageable.class)))
                .thenReturn(List.of(event));
            when(outboxEventRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

            outboxPublishService.publishUnpublishedEvents();

            var order = inOrder(snsClient, outboxEventRepository);
            order.verify(snsClient).publish(any(PublishRequest.class));
            order.verify(outboxEventRepository).save(event);
        }

        @Test
        void shouldNotRepublish_whenAlreadyPublished() {
            when(outboxEventRepository
                .findByPublishedAtIsNullOrderByTimestampAscAggregateVersionAsc(any(Pageable.class)))
                .thenReturn(List.of());

            int count = outboxPublishService.publishUnpublishedEvents();

            assertThat(count).isZero();
            verify(snsClient, never()).publish(any(PublishRequest.class));
        }

        @Test
        void shouldPublishInRepositoryOrder_andStopOnFirstFailure() {
            OutboxEvent v1 = unpublishedEvent(REFERENCE_NUMBER, 1L, "trace-a");
            OutboxEvent v2 = unpublishedEvent(REFERENCE_NUMBER, 2L, "trace-b");
            when(outboxEventRepository
                .findByPublishedAtIsNullOrderByTimestampAscAggregateVersionAsc(any(Pageable.class)))
                .thenReturn(List.of(v1, v2));
            when(snsClient.publish(any(PublishRequest.class)))
                .thenThrow(SnsException.builder().message("SNS unavailable").build());

            int published = outboxPublishService.publishUnpublishedEvents();

            assertThat(published).isZero();
            assertThat(v1.getPublishedAt()).isNull();
            assertThat(v2.getPublishedAt()).isNull();
            verify(snsClient).publish(any(PublishRequest.class));
            verify(outboxEventRepository, never()).save(any());
        }

        @Test
        void shouldPublishEventsInAggregateVersionOrder_whenAllSucceed() {
            OutboxEvent v1 = unpublishedEvent(REFERENCE_NUMBER, 1L, "trace-a");
            OutboxEvent v2 = unpublishedEvent(REFERENCE_NUMBER, 2L, "trace-b");
            when(outboxEventRepository
                .findByPublishedAtIsNullOrderByTimestampAscAggregateVersionAsc(any(Pageable.class)))
                .thenReturn(List.of(v1, v2));
            when(outboxEventRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

            int published = outboxPublishService.publishUnpublishedEvents();

            assertThat(published).isEqualTo(2);
            ArgumentCaptor<PublishRequest> captor = ArgumentCaptor.forClass(PublishRequest.class);
            verify(snsClient, times(2)).publish(captor.capture());
            assertThat(captor.getAllValues()).hasSize(2);
            assertThat(v1.getPublishedAt()).isNotNull();
            assertThat(v2.getPublishedAt()).isNotNull();
        }

        @Test
        void shouldSkipWhenTopicArnNotConfigured() {
            ObjectMapper objectMapper = createObjectMapper();
            OutboxPublishService service = new OutboxPublishService(
                outboxEventRepository, snsClient, objectMapper, outboxConfigWithTopicArn(" "));

            int published = service.publishUnpublishedEvents();

            assertThat(published).isZero();
            verify(outboxEventRepository, never())
                .findByPublishedAtIsNullOrderByTimestampAscAggregateVersionAsc(any(Pageable.class));
        }

        @Test
        void shouldSkipEventWithNullData() {
            OutboxEvent event = unpublishedEvent(REFERENCE_NUMBER, 1L, "trace-001");
            event.setData(null);
            when(outboxEventRepository
                .findByPublishedAtIsNullOrderByTimestampAscAggregateVersionAsc(any(Pageable.class)))
                .thenReturn(List.of(event));

            int published = outboxPublishService.publishUnpublishedEvents();

            assertThat(published).isZero();
            assertThat(event.getPublishedAt()).isNull();
            verify(snsClient, never()).publish(any(PublishRequest.class));
        }

        @Test
        void shouldLogTheSkipUnderAFixedMessageWithTheReferenceNumberAndTheEventIdAndVersion() {
            OutboxEvent event = unpublishedEvent(REFERENCE_NUMBER, 1L, "trace-001");
            event.setData(null);
            stubPendingEvents(List.of(event));

            assertOneLineWithFields(
                loggedBy(OutboxPublishService.class, outboxPublishService::publishUnpublishedEvents),
                Level.ERROR,
                "Skipping outbox event with null payload",
                Map.of(
                    "event.reference", REFERENCE_NUMBER,
                    "tenant.message", "eventId event-1, version 1"));
        }

        @Test
        void shouldLogThePublishUnderAFixedMessageWithTheReferenceNumberAndTheEventIdAndVersion() {
            OutboxEvent event = unpublishedEvent(REFERENCE_NUMBER, 1L, "trace-001");
            stubRepositoryServing(List.of(event));

            assertOneLineWithFields(
                loggedBy(OutboxPublishService.class, outboxPublishService::publishUnpublishedEvents),
                Level.INFO,
                "Published outbox event",
                Map.of(
                    "event.reference", REFERENCE_NUMBER,
                    "tenant.message", "eventId event-1, version 1"));
        }

        @Test
        void shouldLogThePublishUnderTheEventsCorrelationIdAsTraceId() {
            OutboxEvent event = unpublishedEvent(REFERENCE_NUMBER, 1L, "trace-001");
            stubRepositoryServing(List.of(event));

            List<ILoggingEvent> publishLines = eventsWithMessage(
                loggedBy(OutboxPublishService.class, outboxPublishService::publishUnpublishedEvents),
                "Published outbox event");

            assertThat(publishLines).singleElement()
                .extracting(line -> line.getMDCPropertyMap().get(TRACE_ID))
                .isEqualTo("trace-001");
        }

        @Test
        void shouldCallSnsUnderEachEventsCorrelationIdAsTraceId_andLeaveNoTraceIdAfterwards() {
            stubRepositoryServing(List.of(
                unpublishedEvent(REFERENCE_NUMBER, 1L, "trace-001"),
                unpublishedEvent(REFERENCE_NUMBER, 2L, "trace-002")));
            List<String> traceIdsSeenBySns = new ArrayList<>();
            when(snsClient.publish(any(PublishRequest.class))).thenAnswer(invocation -> {
                traceIdsSeenBySns.add(MDC.get(TRACE_ID));
                return PublishResponse.builder().build();
            });

            outboxPublishService.publishUnpublishedEvents();

            assertThat(traceIdsSeenBySns).containsExactly("trace-001", "trace-002");
            assertThat(MDC.get(TRACE_ID)).isNull();
        }

        @Test
        void shouldLogTheSnsFailureWithTheCauseTheReferenceNumberAndTheEventIdAndVersion() {
            OutboxEvent event = unpublishedEvent(REFERENCE_NUMBER, 1L, "trace-001");
            stubPendingEvents(List.of(event));
            SnsException failure = (SnsException) SnsException.builder().message("SNS unavailable").build();
            when(snsClient.publish(any(PublishRequest.class))).thenThrow(failure);

            assertOneLineWithFieldsAndCause(
                loggedBy(OutboxPublishService.class, outboxPublishService::publishUnpublishedEvents),
                Level.ERROR,
                "Failed to publish outbox event",
                Map.of(
                    "event.reference", REFERENCE_NUMBER,
                    "tenant.message", "eventId event-1, version 1"),
                SnsException.class,
                failure.getMessage());
        }

        @Test
        void shouldLogTheSerializationFailureWithTheCauseTheReferenceNumberAndTheEventIdAndVersion()
            throws Exception {
            OutboxEvent event = unpublishedEvent(REFERENCE_NUMBER, 1L, "trace-001");
            stubPendingEvents(List.of(event));
            JsonProcessingException failure = new JsonProcessingException("not serializable") {};
            OutboxPublishService service = serviceWhoseMapperFailsWith(failure);

            assertOneLineWithFieldsAndCause(
                loggedBy(OutboxPublishService.class, service::publishUnpublishedEvents),
                Level.ERROR,
                "Outbox event payload is not serializable; manual investigation required",
                Map.of(
                    "event.reference", REFERENCE_NUMBER,
                    "tenant.message", "eventId event-1, version 1"),
                failure.getClass(),
                "not serializable");
        }

        @Test
        void shouldPublishWithOnlyEventTypeAttribute_whenMetadataIsNull() {
            OutboxEvent event = eventWithoutMetadata();
            when(outboxEventRepository
                .findByPublishedAtIsNullOrderByTimestampAscAggregateVersionAsc(any(Pageable.class)))
                .thenReturn(List.of(event));
            when(outboxEventRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

            int published = outboxPublishService.publishUnpublishedEvents();

            assertThat(published).isEqualTo(1);
            ArgumentCaptor<PublishRequest> captor = ArgumentCaptor.forClass(PublishRequest.class);
            verify(snsClient).publish(captor.capture());
            assertThat(stringValuesOf(captor.getValue().messageAttributes())).containsOnly(
                Map.entry(OutboxPublishService.ATTR_EVENT_TYPE,
                    OutboxEventType.NOTIFICATION_SUBMITTED.value()));
        }

        @Test
        void shouldOmitCorrelationIdAttribute_whenCorrelationIdIsEmpty() {
            OutboxEvent event = unpublishedEvent(REFERENCE_NUMBER, 1L, "");

            Map<String, String> attributes =
                stringValuesOf(OutboxPublishService.buildMessageAttributes(event));

            assertThat(attributes).containsOnly(
                Map.entry(OutboxPublishService.ATTR_EVENT_TYPE,
                    OutboxEventType.NOTIFICATION_SUBMITTED.value()),
                Map.entry(OutboxPublishService.ATTR_SCHEMA_VERSION, "1.0.0"),
                Map.entry(OutboxPublishService.ATTR_SCHEMA_URI, STORED_SCHEMA_URI));
        }

        @Test
        void shouldOmitSchemaAttributes_whenSchemaVersionAndUriAreBlank() {
            OutboxEvent event = OutboxEvent.builder()
                .aggregateId(AGGREGATE_ID)
                .eventType(OutboxEventType.NOTIFICATION_SUBMITTED.value())
                .metadata(OutboxEventMetadata.builder()
                    .correlationId("trace-001")
                    .schemaVersion(" ")
                    .schemaUri(null)
                    .build())
                .build();

            Map<String, String> attributes =
                stringValuesOf(OutboxPublishService.buildMessageAttributes(event));

            assertThat(attributes).containsOnly(
                Map.entry(OutboxPublishService.ATTR_EVENT_TYPE,
                    OutboxEventType.NOTIFICATION_SUBMITTED.value()),
                Map.entry(OutboxPublishService.ATTR_CORRELATION_ID, "trace-001"));
        }

        @Test
        void shouldLogOneWarningNamingTheOmittedAttributes_whenAttributesAreBlank() {
            OutboxEvent event = unpublishedEvent(REFERENCE_NUMBER, 3L, "");

            List<ILoggingEvent> lines = loggedBy(OutboxPublishService.class,
                () -> OutboxPublishService.buildMessageAttributes(event));

            assertOneLineWithFields(
                lines,
                Level.WARN,
                "Omitting blank SNS message attributes",
                Map.of(
                    "event.reference", REFERENCE_NUMBER,
                    "tenant.message", "eventId event-3, version 3, omittedAttributes correlationId"));
        }

        @Test
        void shouldStopBatchOnSerializationFailure_withoutCallingSns() throws Exception {
            OutboxEvent event = unpublishedEvent(REFERENCE_NUMBER, 1L, "trace-001");
            when(outboxEventRepository
                .findByPublishedAtIsNullOrderByTimestampAscAggregateVersionAsc(any(Pageable.class)))
                .thenReturn(List.of(event));
            OutboxPublishService service =
                serviceWhoseMapperFailsWith(new JsonProcessingException("not serializable") {});

            int published = service.publishUnpublishedEvents();

            assertThat(published).isZero();
            assertThat(event.getPublishedAt()).isNull();
            verify(snsClient, never()).publish(any(PublishRequest.class));
            verify(outboxEventRepository, never()).save(any());
        }

        @Test
        void shouldSetFifoFields_evenWhenTopicArnHasNoFifoSuffix() {
            OutboxPublishService fifoService = new OutboxPublishService(
                outboxEventRepository, snsClient, createObjectMapper(),
                outboxConfigWithTopicArn("arn:aws:sns:eu-west-2:000000000000:no-suffix"));
            OutboxEvent event = unpublishedEvent(REFERENCE_NUMBER, 1L, "trace-001");
            when(outboxEventRepository
                .findByPublishedAtIsNullOrderByTimestampAscAggregateVersionAsc(any(Pageable.class)))
                .thenReturn(List.of(event));
            when(outboxEventRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

            fifoService.publishUnpublishedEvents();

            ArgumentCaptor<PublishRequest> captor = ArgumentCaptor.forClass(PublishRequest.class);
            verify(snsClient).publish(captor.capture());
            PublishRequest request = captor.getValue();
            assertThat(request.messageGroupId()).isEqualTo(AGGREGATE_ID);
            assertThat(request.messageDeduplicationId()).isEqualTo("event-1");
        }

        @Test
        void shouldDrainBacklogAcrossBatches_inASingleInvocation() {
            List<OutboxEvent> backlog = backlogOf(25);
            stubRepositoryServing(backlog);

            int published = outboxPublishService.publishUnpublishedEvents();

            assertThat(published).isEqualTo(25);
            assertThat(backlog).allMatch(event -> event.getPublishedAt() != null);
            verify(snsClient, times(25)).publish(any(PublishRequest.class));
        }

        @Test
        void shouldStopAtMaxEventsPerRun_leavingRemainderUnpublished() {
            OutboxPublishService boundedService = new OutboxPublishService(
                outboxEventRepository, snsClient, createObjectMapper(),
                outboxConfigWithMaxEventsPerRun(15));
            List<OutboxEvent> backlog = backlogOf(25);
            stubRepositoryServing(backlog);

            int published = boundedService.publishUnpublishedEvents();

            assertThat(published).isEqualTo(15);
            assertThat(backlog.subList(0, 15)).allMatch(event -> event.getPublishedAt() != null);
            assertThat(backlog.subList(15, 25)).allMatch(event -> event.getPublishedAt() == null);
            verify(snsClient, times(15)).publish(any(PublishRequest.class));
        }

        @Test
        void shouldStopDraining_whenPublishFailsPartWayThroughABatch() {
            List<OutboxEvent> backlog = backlogOf(25);
            stubRepositoryServing(backlog);
            when(snsClient.publish(any(PublishRequest.class)))
                .thenReturn(PublishResponse.builder().build())
                .thenReturn(PublishResponse.builder().build())
                .thenThrow(SnsException.builder().message("SNS unavailable").build());

            int published = outboxPublishService.publishUnpublishedEvents();

            assertThat(published).isEqualTo(2);
            assertThat(backlog.subList(2, 25)).allMatch(event -> event.getPublishedAt() == null);
            verify(snsClient, times(3)).publish(any(PublishRequest.class));
            verify(outboxEventRepository, times(2)).save(any());
        }

        @Test
        void shouldPublishOldestFirst_whenAggregateIdsSortAgainstWriteOrder() {
            OutboxEvent older = unpublishedEvent(HIGHER_SORTING_REFERENCE_NUMBER, 1L, "trace-z");
            older.setEventId("event-older");
            older.setTimestamp(Instant.parse("2026-01-15T10:00:00Z"));
            OutboxEvent newer = unpublishedEvent(REFERENCE_NUMBER, 1L, "trace-a");
            newer.setEventId("event-newer");
            newer.setTimestamp(Instant.parse("2026-01-15T10:00:05Z"));
            when(outboxEventRepository
                .findByPublishedAtIsNullOrderByTimestampAscAggregateVersionAsc(any(Pageable.class)))
                .thenReturn(List.of(older, newer));
            when(outboxEventRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

            int published = outboxPublishService.publishUnpublishedEvents();

            assertThat(published).isEqualTo(2);
            ArgumentCaptor<PublishRequest> captor = ArgumentCaptor.forClass(PublishRequest.class);
            verify(snsClient, times(2)).publish(captor.capture());
            assertThat(captor.getAllValues())
                .extracting(PublishRequest::messageDeduplicationId)
                .containsExactly("event-older", "event-newer");
            assertThat(captor.getAllValues())
                .extracting(PublishRequest::messageGroupId)
                .containsExactly(HIGHER_SORTING_AGGREGATE_ID, AGGREGATE_ID);
        }

        @Test
        void shouldKeepDrainingPastANullPayload_leavingOnlyThatEventUnpublished() {
            List<OutboxEvent> backlog = backlogOf(25);
            backlog.getFirst().setData(null);
            stubRepositoryServing(backlog);

            int published = outboxPublishService.publishUnpublishedEvents();

            assertThat(published).isEqualTo(24);
            assertThat(backlog.getFirst().getPublishedAt()).isNull();
            assertThat(backlog.subList(1, 25)).allMatch(event -> event.getPublishedAt() != null);
            verify(snsClient, times(24)).publish(any(PublishRequest.class));
        }
    }

    private OutboxPublishService serviceWhoseMapperFailsWith(JsonProcessingException failure)
        throws JsonProcessingException {
        ObjectMapper failingMapper = mock(ObjectMapper.class);
        when(failingMapper.writeValueAsString(any())).thenThrow(failure);
        return new OutboxPublishService(
            outboxEventRepository, snsClient, failingMapper, outboxConfig());
    }

    private void stubRepositoryServing(List<OutboxEvent> backlog) {
        stubPendingEvents(backlog);
        when(outboxEventRepository.save(any())).thenAnswer(invocation -> invocation.getArgument(0));
    }

    private void stubPendingEvents(List<OutboxEvent> events) {
        when(outboxEventRepository
            .findByPublishedAtIsNullOrderByTimestampAscAggregateVersionAsc(any(Pageable.class)))
            .thenAnswer(invocation -> events.stream()
                .filter(event -> event.getPublishedAt() == null)
                .limit(invocation.<Pageable>getArgument(0).getPageSize())
                .toList());
    }

    private static List<OutboxEvent> backlogOf(int size) {
        return IntStream.rangeClosed(1, size)
            .mapToObj(version -> unpublishedEvent(REFERENCE_NUMBER, version, "trace-" + version))
            .toList();
    }

    private static OutboxEvent unpublishedEvent(
        String referenceNumber, long version, String correlationId) {
        return OutboxEvent.builder()
            .eventId("event-" + version)
            .aggregateId(OutboxAggregateIds.aggregateIdOf(referenceNumber))
            .aggregateType(OutboxService.AGGREGATE_TYPE)
            .subType(OutboxService.SUB_TYPE)
            .aggregateVersion(version)
            .eventType(OutboxEventType.NOTIFICATION_SUBMITTED.value())
            .timestamp(Instant.parse("2026-01-15T10:00:00Z"))
            .data(Map.of("referenceNumber", referenceNumber))
            .metadata(OutboxEventMetadata.builder()
                .correlationId(correlationId)
                .schemaVersion("1.0.0")
                .schemaUri(STORED_SCHEMA_URI)
                .build())
            .build();
    }

    private static OutboxEvent eventWithoutMetadata() {
        return OutboxEvent.builder()
            .eventId("event-1")
            .aggregateId(AGGREGATE_ID)
            .aggregateVersion(1L)
            .eventType(OutboxEventType.NOTIFICATION_SUBMITTED.value())
            .data(Map.of("referenceNumber", REFERENCE_NUMBER))
            .metadata(null)
            .build();
    }

    private static Map<String, String> stringValuesOf(Map<String, MessageAttributeValue> attributes) {
        return attributes.entrySet().stream().collect(
            Collectors.toMap(Map.Entry::getKey, entry -> entry.getValue().stringValue()));
    }

    private static ObjectMapper createObjectMapper() {
        return new ObjectMapper()
            .registerModule(new JavaTimeModule())
            .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);
    }

    private static void assertPublishedEnvelope(String messageJson, OutboxEvent event) throws Exception {
        ObjectMapper mapper = createObjectMapper();
        JsonNode body = mapper.readTree(messageJson);
        assertThat(body.get("eventId").asText()).isEqualTo(event.getEventId());
        assertThat(body.get("aggregateId").asText()).isEqualTo(event.getAggregateId());
        assertThat(body.get("aggregateType").asText()).isEqualTo(event.getAggregateType());
        assertThat(body.get("subType").asText()).isEqualTo(event.getSubType());
        assertThat(body.get("aggregateVersion").asLong()).isEqualTo(event.getAggregateVersion());
        assertThat(body.get("eventType").asText()).isEqualTo(event.getEventType());
        Instant publishedTimestamp = body.get("timestamp").isNumber()
            ? Instant.ofEpochSecond((long) body.get("timestamp").asDouble())
            : Instant.parse(body.get("timestamp").asText());
        assertThat(publishedTimestamp).isEqualTo(event.getTimestamp());
        JsonNode metadata = body.get("metadata");
        assertThat(metadata.fieldNames()).toIterable()
            .containsExactlyInAnyOrder("correlationId", "schemaVersion", "schemaUri");
        assertThat(metadata.get("correlationId").asText())
            .isEqualTo(event.getMetadata().getCorrelationId());
        assertThat(metadata.get("schemaVersion").asText())
            .isEqualTo(event.getMetadata().getSchemaVersion());
        assertThat(metadata.get("schemaUri").asText())
            .isEqualTo(event.getMetadata().getSchemaUri());
        assertThat(body.get("data").get("referenceNumber").asText())
            .isEqualTo(event.getData().get("referenceNumber"));
        assertThat(body.has("publishedAt")).isFalse();
    }
}
