package uk.gov.defra.trade.imports.animals.notification;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeast;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static uk.gov.defra.trade.imports.animals.notification.NotificationStatus.AMEND;
import static uk.gov.defra.trade.imports.animals.notification.NotificationStatus.DELETED;
import static uk.gov.defra.trade.imports.animals.notification.NotificationStatus.DRAFT;
import static uk.gov.defra.trade.imports.animals.notification.NotificationStatus.SUBMITTED;
import static uk.gov.defra.trade.imports.animals.testsupport.CapturedLogs.assertOneLineWithFields;
import static uk.gov.defra.trade.imports.animals.testsupport.CapturedLogs.loggedBy;
import static uk.gov.defra.trade.imports.animals.testsupport.CapturedLogs.loggedLinesOf;
import static uk.gov.defra.trade.imports.animals.utils.NotificationTestData.consignors;
import static uk.gov.defra.trade.imports.animals.utils.NotificationTestData.destinations;
import static uk.gov.defra.trade.imports.animals.utils.NotificationTestData.species;
import static uk.gov.defra.trade.imports.animals.utils.NotificationTestData.transporters;

import uk.gov.defra.trade.imports.animals.testsupport.CapturedLogs.LoggedLine;
import uk.gov.defra.trade.imports.animals.testsupport.OutboxConfigs;
import uk.gov.defra.trade.imports.animals.testsupport.CapturedLogs.ThrowingRunnable;
import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.spi.ILoggingEvent;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import java.util.TimeZone;
import org.bson.Document;
import org.mapstruct.factory.Mappers;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import net.javacrumbs.shedlock.core.DefaultLockingTaskExecutor;
import net.javacrumbs.shedlock.core.LockProvider;
import net.javacrumbs.shedlock.core.SimpleLock;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.data.domain.Sort.Direction;
import uk.gov.defra.trade.imports.animals.accompanyingdocument.AccompanyingDocumentRepository;
import uk.gov.defra.trade.imports.animals.accompanyingdocument.DocumentService;
import uk.gov.defra.trade.imports.animals.accompanyingdocument.UploadSessionRepository;
import uk.gov.defra.trade.imports.animals.audit.Action;
import uk.gov.defra.trade.imports.animals.audit.Audit;
import uk.gov.defra.trade.imports.animals.audit.AuditRepository;
import uk.gov.defra.trade.imports.animals.audit.Result;
import uk.gov.defra.trade.imports.animals.configuration.NotificationTtlConfig;
import uk.gov.defra.trade.imports.animals.exceptions.BadRequestException;
import uk.gov.defra.trade.imports.animals.exceptions.ForbiddenException;
import uk.gov.defra.trade.imports.animals.exceptions.NotFoundException;
import uk.gov.defra.trade.imports.animals.exceptions.OutboxWriteException;
import uk.gov.defra.trade.imports.animals.outbox.Actor;
import uk.gov.defra.trade.imports.animals.outbox.OutboxEventType;
import uk.gov.defra.trade.imports.animals.outbox.OutboxEvent;
import uk.gov.defra.trade.imports.animals.outbox.OutboxEventRepository;
import uk.gov.defra.trade.imports.animals.outbox.OutboxService;
import uk.gov.defra.trade.imports.animals.outbox.gbnag.GbnAgEventDataMapper;
import uk.gov.defra.trade.imports.animals.utils.NotificationTestData;

@ExtendWith(MockitoExtension.class)
class NotificationServiceTest {

    private static final String TEST_TRACE_ID = "test-trace-id";
    private static final String TEST_USER_ID = "test-user-id";
    private static final String ORG_ID = "5900002";
    private static final Long SUBMIT_TOKEN = 7L;

    @Mock
    private NotificationRepository notificationRepository;

    @Mock
    private AuditRepository auditRepository;

    @Mock
    private AccompanyingDocumentRepository accompanyingDocumentRepository;

    @Mock
    private UploadSessionRepository uploadSessionRepository;

    private DocumentService documentService;

    @Mock
    private OutboxEventRepository outboxEventRepository;

    private OutboxService outboxService;

    @Mock
    private LockProvider lockProvider;

    @Mock
    private ReferenceNumberGenerator referenceNumberGenerator;

    private NotificationService notificationService;

    private DefaultLockingTaskExecutor lockingTaskExecutor;

    @BeforeEach
    void setUp() {
        documentService = new DocumentService(accompanyingDocumentRepository, uploadSessionRepository, notificationRepository);
        outboxService = new OutboxService(
            outboxEventRepository,
            new ObjectMapper().registerModule(new JavaTimeModule()),
            new GbnAgEventDataMapper(),
            documentService,
            OutboxConfigs.outboxConfig());
        lockingTaskExecutor = new DefaultLockingTaskExecutor(lockProvider);
        lenient().when(lockProvider.lock(any()))
            .thenReturn(Optional.of(mock(SimpleLock.class)));
        notificationService = buildService(new NotificationTtlConfig(null, "local"));
    }

    private static final String FULFILMENT_OBLIGATION_ID = "a01b2c3d-4e5f-4a6b-8c7d-9e0f1a2b3c4d";

    private static Document fulfilment(String value) {
        return Document.parse("{\"obligationId\":\"" + FULFILMENT_OBLIGATION_ID + "\",\"value\":\"" + value + "\"}");
    }

    private static ConsignmentParty literalParty() {
        return ConsignmentParty.builder()
            .name("Astra Rosales")
            .email("astra@example.com")
            .phone("+41 22 000 0000")
            .address(Address.builder()
                .addressLine1("43 East Hague Extension")
                .townOrCity("Vernier")
                .postcode("30055")
                .countryCode("CH")
                .build())
            .build();
    }

    private void assertSoftDeleteMarksDeletedAndSaves(String referenceNumber, NotificationStatus status) {
        NotificationAggregate notificationAggregate = storedIn(referenceNumber, status);

        NotificationAggregate result = notificationService.softDeleteNotification(referenceNumber, "trace", null, ORG_ID);

        assertThat(result.getStatus()).isEqualTo(NotificationStatus.DELETED);
        assertThat(result.getUpdated()).isNotNull();
        verify(notificationRepository).save(notificationAggregate);
    }

    private List<OutboxEvent> savedOutboxEvents() {
        ArgumentCaptor<OutboxEvent> captor = ArgumentCaptor.forClass(OutboxEvent.class);
        verify(outboxEventRepository, atLeast(0)).save(captor.capture());
        return captor.getAllValues();
    }

    private OutboxEvent onlyOutboxEventSaved(OutboxEventType eventType) {
        List<OutboxEvent> saved = savedOutboxEvents();
        assertThat(saved)
            .singleElement()
            .extracting(OutboxEvent::getEventType)
            .isEqualTo(eventType.value());
        return saved.getFirst();
    }

    private void assertUnknownReferenceRefusedBeforeAnyWrite(String referenceNumber, ThrowingCallable action) {
        when(notificationRepository.findByReferenceNumberAndOrganisationId(referenceNumber, ORG_ID))
            .thenReturn(Optional.empty());

        assertThatThrownBy(action)
            .isInstanceOf(NotFoundException.class)
            .hasMessageContaining(referenceNumber);

        verify(notificationRepository, never()).save(any());
        verifyNoOutboxEventSaved();
        verify(lockProvider, never()).lock(any());
    }

    private void verifyNoOutboxEventSaved() {
        verify(outboxEventRepository, never()).save(any());
    }

    @SuppressWarnings("unchecked")
    private static String partyNameOnEvent(OutboxEvent event, String party) {
        Map<String, Object> consignment = (Map<String, Object>) event.getData().get("specifiedConsignment");
        return (String) ((Map<String, Object>) consignment.get(party)).get("name");
    }

    private void assertSoftDeleteEmits(NotificationAggregate stored, OutboxEventType eventType) {
        givenStored(stored);
        givenSaveReturnsItsArgument();

        notificationService.softDeleteNotification(stored.getReferenceNumber(), "trace", null, ORG_ID);

        onlyOutboxEventSaved(eventType);
    }

    private NotificationAggregate storedIn(String referenceNumber, NotificationStatus status) {
        NotificationAggregate stored = NotificationAggregate.builder()
            .id("id-" + referenceNumber)
            .referenceNumber(referenceNumber)
            .status(status)
            .notification(Notification.builder().build())
            .fulfilments(List.of(new Document("obligationId", referenceNumber)))
            .build();
        givenStored(stored);
        lenient().when(notificationRepository.save(any(NotificationAggregate.class)))
            .thenAnswer(inv -> inv.getArgument(0));
        return stored;
    }

    private static NotificationAggregate.NotificationAggregateBuilder aggregateIn(
        String referenceNumber, NotificationStatus status) {
        return NotificationAggregate.builder()
            .referenceNumber(referenceNumber)
            .status(status)
            .notification(Notification.builder().build());
    }

    private void givenStored(NotificationAggregate stored) {
        when(notificationRepository.findByReferenceNumberAndOrganisationId(stored.getReferenceNumber(), ORG_ID))
            .thenReturn(Optional.of(stored));
    }

    private void givenSaveReturnsItsArgument() {
        when(notificationRepository.save(any(NotificationAggregate.class)))
            .thenAnswer(inv -> inv.getArgument(0));
    }

    private NotificationAggregate copyAndCaptureSaved(NotificationAggregate source, String newReferenceNumber) {
        givenStored(source);
        when(referenceNumberGenerator.generate()).thenReturn(newReferenceNumber);
        givenSaveReturnsItsArgument();

        notificationService.copyNotification(source.getReferenceNumber(), 0L, "trace", null, ORG_ID);

        ArgumentCaptor<NotificationAggregate> captor = ArgumentCaptor.forClass(NotificationAggregate.class);
        verify(notificationRepository).save(captor.capture());
        return captor.getValue();
    }

    private void assertOutboxWriteFailsAfterThreeLockAttempts(
        ThrowingCallable call, String referenceNumber, String traceId) {
        assertThatThrownBy(call)
            .isInstanceOf(OutboxWriteException.class)
            .satisfies(ex -> {
                OutboxWriteException outboxWriteException = (OutboxWriteException) ex;
                assertThat(outboxWriteException.getAggregateId())
                    .isEqualTo("Imports.Notification.GBN-AG." + referenceNumber);
                assertThat(outboxWriteException.getCorrelationId()).isEqualTo(traceId);
            });

        verify(lockProvider, times(3)).lock(any());
        verify(notificationRepository, never()).save(any());
    }

    private NotificationService buildService(NotificationTtlConfig ttlConfig) {
        return buildService(ttlConfig, Clock.systemUTC());
    }

    private NotificationService buildService(NotificationTtlConfig ttlConfig, Clock clock) {
        return new NotificationService(notificationRepository, auditRepository,
            documentService, outboxService, lockingTaskExecutor,
            Mappers.getMapper(NotificationContentMapper.class),
            referenceNumberGenerator, ttlConfig, clock,
            Duration.ZERO, 54, 50);
    }

    @Nested
    class SaveNotification {

        @Test
        void saveNotification_shouldCreateDraftWithGeneratedReferenceNumber() {
            Origin origin = Origin.builder()
                .countryCode("GB")
                .requiresRegionCode("true")
                .internalReference("REF123")
                .build();
            NotificationDto notificationDto = NotificationDto.builder()
                .origin(origin)
                .build();

            String expectedRef = "GBN-AG-26-ABC123";

            when(referenceNumberGenerator.generate()).thenReturn(expectedRef);
            when(notificationRepository.save(any(NotificationAggregate.class)))
                .thenAnswer(inv -> inv.getArgument(0));

            NotificationAggregate result = notificationService.saveNotification(notificationDto, "", null, ORG_ID);

            assertThat(result.getReferenceNumber()).isEqualTo(expectedRef);
            assertThat(result.getStatus()).isEqualTo(DRAFT);
            assertThat(result.getNotification().getOrigin()).isEqualTo(origin);
            verify(referenceNumberGenerator).generate();
            verify(notificationRepository, times(1)).save(any(NotificationAggregate.class));
            onlyOutboxEventSaved(OutboxEventType.NOTIFICATION_CREATED);
        }

        @Test
        void saveNotification_shouldStoreCallersOrganisationAsOwner_onCreate() {
            NotificationDto notificationDto = NotificationDto.builder()
                .origin(Origin.builder().countryCode("GB").build())
                .build();
            when(referenceNumberGenerator.generate()).thenReturn("GBN-AG-26-ORG001");
            ArgumentCaptor<NotificationAggregate> savedAggregate =
                ArgumentCaptor.forClass(NotificationAggregate.class);
            when(notificationRepository.save(savedAggregate.capture()))
                .thenAnswer(invocation -> invocation.getArgument(0));

            notificationService.saveNotification(notificationDto, "", null, ORG_ID);

            assertThat(savedAggregate.getValue().getOrganisationId()).isEqualTo(ORG_ID);
        }

        @Test
        void saveNotification_shouldCarryTheStoredConsignorLiteralInCreatedOutbox() {
            String expectedRef = "GBN-AG-26-NEW-REF";
            NotificationDto notificationDto = NotificationDto.builder()
                .consignor(literalParty())
                .build();

            when(referenceNumberGenerator.generate()).thenReturn(expectedRef);
            when(notificationRepository.save(any(NotificationAggregate.class)))
                .thenAnswer(inv -> inv.getArgument(0));

            Actor actor = Actor.builder().organisationId(ORG_ID).build();

            NotificationAggregate saved = notificationService.saveNotification(notificationDto, "trace-new", actor, ORG_ID);

            assertThat(saved.getNotification().getConsignor()).isEqualTo(literalParty());

            OutboxEvent event = onlyOutboxEventSaved(OutboxEventType.NOTIFICATION_CREATED);
            assertThat(event.getMetadata().getCorrelationId()).isEqualTo("trace-new");
            assertThat(event.getActor()).isEqualTo(actor);
            assertThat(partyNameOnEvent(event, "consignorParty")).isEqualTo(literalParty().getName());
        }

        @Test
        void saveNotification_shouldRetryPersistence_whenDuplicateKeyExceptionOnFirstAttempt() {
            Origin origin = Origin.builder()
                .countryCode("GB")
                .requiresRegionCode("true")
                .internalReference("REF123")
                .build();
            NotificationDto notificationDto = NotificationDto.builder().origin(origin).build();

            NotificationAggregate saved = new NotificationAggregate();
            saved.setNotification(new Notification());
            saved.setId("507f1f77bcf86cd799439011");
            saved.getNotification().setOrigin(origin);
            saved.setReferenceNumber("GBN-AG-26-ABC002");

            when(referenceNumberGenerator.generate())
                .thenReturn("GBN-AG-26-ABC001")
                .thenReturn("GBN-AG-26-ABC002");

            when(notificationRepository.save(any(NotificationAggregate.class)))
                .thenThrow(new DuplicateKeyException("duplicate reference number"))
                .thenReturn(saved);

            NotificationAggregate result = notificationService.saveNotification(notificationDto, "", null, ORG_ID);

            assertThat(result.getReferenceNumber()).isEqualTo("GBN-AG-26-ABC002");
            verify(referenceNumberGenerator, times(2)).generate();
            verify(notificationRepository, times(2)).save(any(NotificationAggregate.class));
        }

        @Test
        void saveNotification_shouldThrowIllegalStateException_whenAllPersistenceAttemptsCollide() {
            Origin origin = Origin.builder()
                .countryCode("GB")
                .requiresRegionCode("true")
                .internalReference("REF123")
                .build();
            NotificationDto notificationDto = NotificationDto.builder().origin(origin).build();

            when(referenceNumberGenerator.generate()).thenReturn("GBN-AG-26-ABC001");
            when(notificationRepository.save(any(NotificationAggregate.class)))
                .thenThrow(new DuplicateKeyException("duplicate reference number"))
                .thenThrow(new DuplicateKeyException("duplicate reference number"))
                .thenThrow(new DuplicateKeyException("duplicate reference number"));

            assertThatThrownBy(() -> notificationService.saveNotification(notificationDto, "", null, ORG_ID))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("3");

            verify(referenceNumberGenerator, times(3)).generate();
            verify(notificationRepository, times(3)).save(any(NotificationAggregate.class));
        }

        private Throwable failureOfSaveWhoseThreeAttemptsCollide(DuplicateKeyException lastCollision) {
            when(referenceNumberGenerator.generate())
                .thenReturn("GBN-AG-26-ABC001", "GBN-AG-26-ABC002", "GBN-AG-26-ABC003");
            when(notificationRepository.save(any(NotificationAggregate.class)))
                .thenThrow(new DuplicateKeyException("first collision"))
                .thenThrow(new DuplicateKeyException("second collision"))
                .thenThrow(lastCollision);
            NotificationDto dto = NotificationDto.builder().build();

            return catchThrowable(() -> notificationService.saveNotification(dto, "", null, ORG_ID));
        }

        @Test
        void saveNotification_shouldLogEachAttemptWithNoPromiseOfARetry_whenAllPersistenceAttemptsCollide() {
            List<ILoggingEvent> events = loggedBy(NotificationService.class,
                () -> failureOfSaveWhoseThreeAttemptsCollide(new DuplicateKeyException("last collision")));

            assertThat(loggedLinesOf(events)).containsExactly(
                collision("GBN-AG-26-ABC001", "attempt 1/3"),
                collision("GBN-AG-26-ABC002", "attempt 2/3"),
                collision("GBN-AG-26-ABC003", "attempt 3/3"));
        }

        private static LoggedLine collision(String referenceNumber, String attempt) {
            return new LoggedLine(
                Level.WARN,
                "Reference number collided on persistence",
                Map.of("event.reference", referenceNumber, "tenant.message", attempt));
        }

        @Test
        void saveNotification_shouldLogTheThrowableOfEachCollision_whenAllPersistenceAttemptsCollide() {
            List<ILoggingEvent> events = loggedBy(NotificationService.class,
                () -> failureOfSaveWhoseThreeAttemptsCollide(new DuplicateKeyException("last collision")));

            assertThat(events)
                .extracting(event -> event.getThrowableProxy().getMessage())
                .containsExactly("first collision", "second collision", "last collision");
        }

        @Test
        void saveNotification_shouldKeepTheLastCollisionAsTheCause_whenAllPersistenceAttemptsCollide() {
            DuplicateKeyException lastCollision = new DuplicateKeyException("last collision");

            Throwable thrown = failureOfSaveWhoseThreeAttemptsCollide(lastCollision);

            assertThat(thrown).isInstanceOf(IllegalStateException.class).hasCauseReference(lastCollision);
        }

        @Test
        void saveNotification_shouldUpdateNotificationFieldsAndWriteEditedEvent_whenDraft() {
            String existingId = "507f191e810c19729de860ea";
            String referenceNumber = "GBN-AG-26-507F19";
            NotificationAggregate existing = NotificationAggregate.builder()
                .id(existingId)
                .referenceNumber(referenceNumber)
                .status(DRAFT)
                .notification(Notification.builder()
                    .origin(Origin.builder().countryCode("GB").requiresRegionCode("true").internalReference("STALE").build())
                    .build())
                .build();
            when(notificationRepository.findByReferenceNumberAndOrganisationId(referenceNumber, ORG_ID))
                .thenReturn(Optional.of(existing));
            when(notificationRepository.save(any(NotificationAggregate.class)))
                .thenAnswer(inv -> inv.getArgument(0));

            Origin origin = Origin.builder()
                .countryCode("FR")
                .requiresRegionCode("false")
                .internalReference("REF456")
                .regionOfOriginCode("FR-75")
                .build();
            List<Commodity> commodities = List.of(Commodity.builder()
                .name("Fish")
                .totalNoOfAnimals(5L)
                .species(List.of(species()))
                .build());
            AdditionalDetails additionalDetails = new AdditionalDetails("HUMAN_CONSUMPTION", "true");
            Transport transport = Transport.builder()
                .portOfEntry("ABERDEEN")
                .arrivalDate(LocalDate.parse("2026-01-01"))
                .transporter(transporters().getFirst())
                .build();
            LocalDate exitDate = LocalDate.parse("2026-01-15");

            NotificationDto updateDto = NotificationDto.builder()
                .referenceNumber(referenceNumber)
                .concurrencyToken(0L)
                .origin(origin)
                .commodities(commodities)
                .consignor(consignors().getFirst())
                .destination(destinations().getFirst())
                .additionalDetails(additionalDetails)
                .reasonForImport("PERMANENT")
                .cphNumber("123456789")
                .transport(transport)
                .purposeInInternalMarket("Breeding")
                .destinationCountry("DE")
                .portOfExit("GB DVR")
                .exitDate(exitDate)
                .build();

            Notification expectedNotification = Notification.builder()
                .origin(origin)
                .commodities(commodities)
                .consignor(consignors().getFirst())
                .destination(destinations().getFirst())
                .additionalDetails(additionalDetails)
                .reasonForImport("PERMANENT")
                .cphNumber("123456789")
                .transport(transport)
                .purposeInInternalMarket("Breeding")
                .destinationCountry("DE")
                .portOfExit("GB DVR")
                .exitDate(exitDate)
                .build();

            NotificationAggregate result = notificationService.saveNotification(updateDto, "trace-upd-001", null, ORG_ID);

            assertThat(result.getNotification())
                .usingRecursiveComparison()
                .isEqualTo(expectedNotification);
            assertThat(result)
                .extracting(NotificationAggregate::getId, NotificationAggregate::getReferenceNumber,
                    NotificationAggregate::getStatus, NotificationAggregate::getConcurrencyToken)
                .containsExactly(existingId, referenceNumber, DRAFT, 0L);
            verify(notificationRepository).save(result);
            OutboxEvent event = onlyOutboxEventSaved(OutboxEventType.NOTIFICATION_EDITED);
            assertThat(event.getMetadata().getCorrelationId()).isEqualTo("trace-upd-001");
            assertThat(event.getActor()).isNull();
        }

        @Test
        void saveNotification_shouldPersistThePlaceOfOriginFromTheDtoExactly() {
            String referenceNumber = "GBN-AG-26-ORIG01";
            NotificationAggregate existing = NotificationAggregate.builder()
                .referenceNumber(referenceNumber)
                .status(DRAFT)
                .notification(Notification.builder().build())
                .build();
            when(notificationRepository.findByReferenceNumberAndOrganisationId(referenceNumber, ORG_ID))
                .thenReturn(Optional.of(existing));
            when(notificationRepository.save(any(NotificationAggregate.class)))
                .thenAnswer(inv -> inv.getArgument(0));

            ConsignmentParty originParty = literalParty();
            NotificationDto dto = NotificationDto.builder()
                .referenceNumber(referenceNumber)
                .concurrencyToken(0L)
                .placeOfOrigin(originParty)
                .build();

            NotificationAggregate saved = notificationService.saveNotification(dto, "trace-orig-001", null, ORG_ID);

            assertThat(saved.getNotification().getPlaceOfOrigin()).isEqualTo(originParty);
        }

        @Test
        void saveNotification_shouldCarryTheStoredPartyLiteralInEditedOutbox() {
            String referenceNumber = "GBN-AG-26-EDIT01";
            NotificationAggregate existing = NotificationAggregate.builder()
                .referenceNumber(referenceNumber)
                .status(DRAFT)
                .notification(Notification.builder().build())
                .build();
            when(notificationRepository.findByReferenceNumberAndOrganisationId(referenceNumber, ORG_ID))
                .thenReturn(Optional.of(existing));
            when(notificationRepository.save(any(NotificationAggregate.class)))
                .thenAnswer(inv -> inv.getArgument(0));

            NotificationDto dto = NotificationDto.builder()
                .referenceNumber(referenceNumber)
                .concurrencyToken(0L)
                .consignor(literalParty())
                .build();

            NotificationAggregate saved = notificationService.saveNotification(
                dto, "trace-edit-001", Actor.builder().organisationId(ORG_ID).build(), ORG_ID);

            assertThat(saved.getNotification().getConsignor()).isEqualTo(literalParty());
            OutboxEvent event = onlyOutboxEventSaved(OutboxEventType.NOTIFICATION_EDITED);
            assertThat(event.getMetadata().getCorrelationId()).isEqualTo("trace-edit-001");
            assertThat(partyNameOnEvent(event, "consignorParty")).isEqualTo(literalParty().getName());
        }

        @Test
        void saveNotification_shouldWriteEditedEvent_whenAmend() {
            String referenceNumber = "GBN-AG-26-AMEND1";
            NotificationAggregate existing = NotificationAggregate.builder()
                .referenceNumber(referenceNumber)
                .status(AMEND)
                .notification(Notification.builder().build())
                .build();

            when(notificationRepository.findByReferenceNumberAndOrganisationId(referenceNumber, ORG_ID))
                .thenReturn(Optional.of(existing));
            when(notificationRepository.save(any(NotificationAggregate.class)))
                .thenAnswer(inv -> inv.getArgument(0));

            NotificationDto dto = NotificationDto.builder()
                .referenceNumber(referenceNumber).concurrencyToken(0L).build();

            notificationService.saveNotification(dto, "trace-amd-001", null, ORG_ID);

            OutboxEvent event = onlyOutboxEventSaved(OutboxEventType.NOTIFICATION_EDITED);
            assertThat(event.getMetadata().getCorrelationId()).isEqualTo("trace-amd-001");
            assertThat(event.getActor()).isNull();
        }

        @Test
        void saveNotification_shouldThrowBadRequest_whenStatusIsSubmitted() {
            String referenceNumber = "GBN-AG-26-SUBM01";
            NotificationAggregate existing = NotificationAggregate.builder()
                .referenceNumber(referenceNumber)
                .status(SUBMITTED)
                .notification(Notification.builder().build())
                .build();

            when(notificationRepository.findByReferenceNumberAndOrganisationId(referenceNumber, ORG_ID))
                .thenReturn(Optional.of(existing));

            NotificationDto dto = NotificationDto.builder().referenceNumber(referenceNumber).build();

            assertThatThrownBy(() -> notificationService.saveNotification(dto, "trace-001", null, ORG_ID))
                .isInstanceOf(BadRequestException.class)
                .hasMessageContaining("SUBMITTED");

            verify(notificationRepository, never()).save(any());
            verifyNoOutboxEventSaved();
        }

        @Test
        void saveNotification_shouldThrowNotFound_whenReferenceNumberUnknown() {
            String referenceNumber = "GBN-AG-26-ABSENT";
            when(notificationRepository.findByReferenceNumberAndOrganisationId(referenceNumber, ORG_ID))
                .thenReturn(Optional.empty());

            NotificationDto dto = NotificationDto.builder().referenceNumber(referenceNumber).build();

            assertThatThrownBy(() -> notificationService.saveNotification(dto, "trace-001", null, ORG_ID))
                .isInstanceOf(NotFoundException.class)
                .hasMessageContaining(referenceNumber);

            verify(notificationRepository, never()).save(any());
            verifyNoOutboxEventSaved();
        }

        @Test
        void saveNotification_shouldThrowBadRequest_whenConcurrencyTokenIsNullOnUpdate() {
            String referenceNumber = "GBN-AG-26-NULLVU";
            NotificationAggregate existing = NotificationAggregate.builder()
                .referenceNumber(referenceNumber)
                .status(DRAFT)
                .notification(Notification.builder().build())
                .concurrencyToken(3L)
                .build();
            when(notificationRepository.findByReferenceNumberAndOrganisationId(referenceNumber, ORG_ID))
                .thenReturn(Optional.of(existing));

            NotificationDto dto = NotificationDto.builder()
                .referenceNumber(referenceNumber)
                .origin(Origin.builder().countryCode("GB").requiresRegionCode("no").internalReference("REF").build())
                .build();

            assertThatThrownBy(() -> notificationService.saveNotification(dto, "trace-nvu", null, ORG_ID))
                .isInstanceOf(BadRequestException.class)
                .hasMessageContaining("concurrencyToken");

            verify(notificationRepository, never()).save(any());
            verifyNoOutboxEventSaved();
        }

        @Test
        void saveNotification_shouldThrowOutboxWriteException_whenLockNotAcquired() {
            String referenceNumber = "GBN-AG-26-LOCK01";
            givenStored(NotificationAggregate.builder().referenceNumber(referenceNumber).status(DRAFT).build());
            when(lockProvider.lock(any())).thenReturn(Optional.empty());

            NotificationDto dto = NotificationDto.builder()
                .referenceNumber(referenceNumber).concurrencyToken(0L).build();

            assertOutboxWriteFailsAfterThreeLockAttempts(
                () -> notificationService.saveNotification(dto, "trace-001", null, ORG_ID), referenceNumber, "trace-001");
            verifyNoOutboxEventSaved();
        }

        @Test
        void saveNotification_shouldRetryAndSucceed_whenFirstLockAttemptFails() {
            String referenceNumber = "GBN-AG-26-RETRY1";
            NotificationAggregate existing = NotificationAggregate.builder()
                .referenceNumber(referenceNumber)
                .status(DRAFT)
                .notification(Notification.builder().build())
                .build();
            NotificationAggregate saved = NotificationAggregate.builder()
                .referenceNumber(referenceNumber)
                .status(DRAFT)
                .notification(Notification.builder().build())
                .build();

            when(notificationRepository.findByReferenceNumberAndOrganisationId(referenceNumber, ORG_ID))
                .thenReturn(Optional.of(existing));
            when(notificationRepository.save(any(NotificationAggregate.class))).thenReturn(saved);

            when(lockProvider.lock(any()))
                .thenReturn(Optional.empty())
                .thenReturn(Optional.of(mock(SimpleLock.class)));

            NotificationDto dto = NotificationDto.builder()
                .referenceNumber(referenceNumber).concurrencyToken(0L).build();

            NotificationAggregate result = notificationService.saveNotification(dto, "trace-retry", null, ORG_ID);

            assertThat(result).isEqualTo(saved);
            verify(lockProvider, times(2)).lock(any());
            onlyOutboxEventSaved(OutboxEventType.NOTIFICATION_EDITED);
        }

        @Test
        void saveNotification_shouldLogOneWarningNamingTheOperationAndTheRetry_whenFirstLockAttemptFails() {
            String referenceNumber = "GBN-AG-26-RETRY2";
            NotificationAggregate existing = NotificationAggregate.builder()
                .referenceNumber(referenceNumber)
                .status(DRAFT)
                .notification(Notification.builder().build())
                .build();
            when(notificationRepository.findByReferenceNumberAndOrganisationId(referenceNumber, ORG_ID))
                .thenReturn(Optional.of(existing));
            when(notificationRepository.save(any(NotificationAggregate.class))).thenReturn(existing);
            when(lockProvider.lock(any()))
                .thenReturn(Optional.empty())
                .thenReturn(Optional.of(mock(SimpleLock.class)));
            NotificationDto dto = NotificationDto.builder()
                .referenceNumber(referenceNumber).concurrencyToken(0L).build();

            List<ILoggingEvent> events = loggedBy(NotificationService.class,
                () -> notificationService.saveNotification(dto, "trace-retry", null, ORG_ID));

            assertOneLineWithFields(
                events.stream().filter(event -> event.getLevel() == Level.WARN).toList(),
                Level.WARN,
                "Outbox lock busy",
                Map.of(
                    "event.reference", referenceNumber,
                    "tenant.message", "operation NOTIFICATION_EDITED, retry 1/2"));
        }

        @Test
        void saveNotification_shouldSaveBeforeAppendingOutboxEvent() {
            String referenceNumber = "GBN-AG-26-ORDER1";
            NotificationAggregate existing = NotificationAggregate.builder()
                .referenceNumber(referenceNumber)
                .status(DRAFT)
                .notification(Notification.builder().build())
                .build();

            when(notificationRepository.findByReferenceNumberAndOrganisationId(referenceNumber, ORG_ID))
                .thenReturn(Optional.of(existing));
            when(notificationRepository.save(any(NotificationAggregate.class)))
                .thenAnswer(inv -> inv.getArgument(0));

            NotificationDto dto = NotificationDto.builder()
                .referenceNumber(referenceNumber).concurrencyToken(0L).build();

            notificationService.saveNotification(dto, "trace-ord-001", null, ORG_ID);

            InOrder inOrder = inOrder(notificationRepository, outboxEventRepository);
            inOrder.verify(notificationRepository).save(existing);
            inOrder.verify(outboxEventRepository).save(any(OutboxEvent.class));
        }
    }

    @Nested
    class FindDashboardPage {

        @Test
        void findDashboardPage_shouldReturnEmptyPage() {
            Page<NotificationView> emptyPage = new PageImpl<>(
                Collections.emptyList(), PageRequest.of(0, 54), 0);
            when(notificationRepository.findAllViewByStatusInAndOrganisationIdAndCategoryIn(eq(List.of(DRAFT, SUBMITTED, AMEND)), eq(ORG_ID), any(), any(Pageable.class)))
                .thenReturn(emptyPage);

            NotificationPageResponse result = notificationService.findDashboardPage(1, null, null, null, ORG_ID);

            assertThat(result.content()).isEmpty();
            assertThat(result.totalElements()).isZero();
            verify(notificationRepository, times(1))
                .findAllViewByStatusInAndOrganisationIdAndCategoryIn(eq(List.of(DRAFT, SUBMITTED, AMEND)), eq(ORG_ID), any(), any(Pageable.class));
        }

        @Test
        void findDashboardPage_shouldExcludeDeletedNotifications() {
            NotificationView draft = notificationView()
                .referenceNumber("GBN-AG-26-000DFT")
                .status(DRAFT)
                .build();
            NotificationView submitted = notificationView()
                .referenceNumber("GBN-AG-26-000SUB")
                .status(SUBMITTED)
                .build();

            Page<NotificationView> page = new PageImpl<>(
                List.of(draft, submitted), PageRequest.of(0, 54), 0);

            when(notificationRepository.findAllViewByStatusInAndOrganisationIdAndCategoryIn(eq(List.of(DRAFT, SUBMITTED, AMEND)), eq(ORG_ID), any(), any(Pageable.class)))
                .thenReturn(page);

            NotificationPageResponse result = notificationService.findDashboardPage(1, null, null, null, ORG_ID);

            assertThat(result.content()).hasSize(2);
            assertThat(result.content()).extracting(NotificationView::getStatus)
                .containsExactlyInAnyOrder(DRAFT, SUBMITTED);
            assertThat(result.page()).isEqualTo(1);
            assertThat(result.size()).isEqualTo(54);
            verify(notificationRepository, times(1))
                .findAllViewByStatusInAndOrganisationIdAndCategoryIn(eq(List.of(DRAFT, SUBMITTED, AMEND)), eq(ORG_ID), any(), any(Pageable.class));
        }

        @Test
        void findDashboardPage_shouldReturnTheViewWithItsReferenceNumberAndStatus() {
            NotificationView view = notificationView()
                .referenceNumber("GBN-AG-26-ABC123")
                .origin(Origin.builder().countryCode("GB").requiresRegionCode("true").internalReference("REF-1").build())
                .status(SUBMITTED)
                .build();
            Page<NotificationView> page = new PageImpl<>(
                List.of(view), PageRequest.of(0, 54), 1);
            when(notificationRepository.findAllViewByStatusInAndOrganisationIdAndCategoryIn(eq(List.of(DRAFT, SUBMITTED, AMEND)), eq(ORG_ID), any(), any(Pageable.class)))
                .thenReturn(page);

            NotificationPageResponse result = notificationService.findDashboardPage(1, null, null, null, ORG_ID);

            assertThat(result.content()).hasSize(1);
            assertThat(result.content().getFirst().getReferenceNumber()).isEqualTo(
                "GBN-AG-26-ABC123");
            assertThat(result.content().getFirst().getStatus()).isEqualTo(
                SUBMITTED);
        }

        @Test
        void findDashboardPage_shouldIncludeAmendNotifications() {
            NotificationView amend = notificationView()
                .referenceNumber("GBN-AG-26-000AMD")
                .status(AMEND)
                .build();

            Page<NotificationView> page = new PageImpl<>(
                List.of(amend), PageRequest.of(0, 54), 0);

            when(notificationRepository.findAllViewByStatusInAndOrganisationIdAndCategoryIn(eq(List.of(DRAFT, SUBMITTED, AMEND)), eq(ORG_ID), any(), any(Pageable.class)))
                .thenReturn(page);

            NotificationPageResponse result = notificationService.findDashboardPage(1, null, null, null, ORG_ID);

            assertThat(result.content()).hasSize(1);
            assertThat(result.content()).extracting(NotificationView::getStatus)
                .containsExactly(AMEND);
        }

        @Test
        void findDashboardPage_shouldUseCreatedAtSort_whenRequested() {
            Page<NotificationView> emptyPage = new PageImpl<>(
                Collections.emptyList(), PageRequest.of(0, 54), 0);
            when(notificationRepository.findAllViewByStatusInAndOrganisationIdAndCategoryIn(eq(List.of(DRAFT, SUBMITTED, AMEND)), eq(ORG_ID), any(), any(Pageable.class)))
                .thenReturn(emptyPage);

            notificationService.findDashboardPage(1, "createdAt,asc", null, null, ORG_ID);

            ArgumentCaptor<Pageable> pageableCaptor = ArgumentCaptor.forClass(Pageable.class);
            verify(notificationRepository).findAllViewByStatusInAndOrganisationIdAndCategoryIn(
                eq(List.of(DRAFT, SUBMITTED, AMEND)), eq(ORG_ID), any(), pageableCaptor.capture());
            assertThat(pageableCaptor.getValue().getSort().getOrderFor("created").getDirection())
                .isEqualTo(Sort.Direction.ASC);
        }

        @Test
        void findDashboardPage_shouldReturnMatchingNotification_whenReferenceNumberProvided() {
            NotificationView draft = notificationView()
                .referenceNumber("GBN-AG-26-ABC123")
                .status(DRAFT)
                .build();

            when(notificationRepository.findViewByReferenceNumberAndStatusInAndOrganisationIdAndCategoryIn(
                "GBN-AG-26-ABC123", List.of(DRAFT, SUBMITTED, AMEND), ORG_ID,
                NotificationCategory.LIVE_ANIMALS.storedValuesMatched()))
                .thenReturn(Optional.of(draft));

            NotificationPageResponse result =
                notificationService.findDashboardPage(1, null, "GBN-AG-26-ABC123", null, ORG_ID);

            assertThat(result.content()).hasSize(1);
            assertThat(result.content().getFirst().getReferenceNumber())
                .isEqualTo("GBN-AG-26-ABC123");
            assertThat(result.totalElements()).isEqualTo(1);
            verify(notificationRepository, never())
                .findAllViewByStatusInAndOrganisationIdAndCategoryIn(any(), eq(ORG_ID), any(), any(Pageable.class));
        }

        @Test
        void findDashboardPage_shouldReturnEmptyPage_whenReferenceNumberNotFound() {
            when(notificationRepository.findViewByReferenceNumberAndStatusInAndOrganisationIdAndCategoryIn(
                "GBN-AG-26-ZZZZZZ", List.of(DRAFT, SUBMITTED, AMEND), ORG_ID,
                NotificationCategory.LIVE_ANIMALS.storedValuesMatched()))
                .thenReturn(Optional.empty());

            NotificationPageResponse result =
                notificationService.findDashboardPage(1, null, "GBN-AG-26-ZZZZZZ", null, ORG_ID);

            assertThat(result.content()).isEmpty();
            assertThat(result.totalElements()).isZero();
            verify(notificationRepository, never())
                .findAllViewByStatusInAndOrganisationIdAndCategoryIn(any(), eq(ORG_ID), any(), any(Pageable.class));
        }

        @Test
        void findDashboardPage_shouldTrimReferenceNumber_beforeLookup() {
            when(notificationRepository.findViewByReferenceNumberAndStatusInAndOrganisationIdAndCategoryIn(
                "GBN-AG-26-ABC123", List.of(DRAFT, SUBMITTED, AMEND), ORG_ID,
                NotificationCategory.LIVE_ANIMALS.storedValuesMatched()))
                .thenReturn(Optional.empty());

            notificationService.findDashboardPage(1, null, "  GBN-AG-26-ABC123  ", null, ORG_ID);

            verify(notificationRepository).findViewByReferenceNumberAndStatusInAndOrganisationIdAndCategoryIn(
                "GBN-AG-26-ABC123", List.of(DRAFT, SUBMITTED, AMEND), ORG_ID,
                NotificationCategory.LIVE_ANIMALS.storedValuesMatched());
        }
    }

    @Nested
    class FindFulfilmentsView {

        @Test
        void findFulfilmentsView_shouldCarryTheStoredValues_whenNotificationExists() {
            String ref = "GBN-AG-26-FUL001";
            Instant created = Instant.parse("2026-11-18T09:00:00Z");
            Instant submittedAt = Instant.parse("2026-11-19T10:15:30Z");
            List<Document> fulfilments = List.of(new Document("obligationId", ref));
            when(notificationRepository.findFulfilmentFieldsByReferenceNumberAndOrganisationId(ref, ORG_ID))
                .thenReturn(Optional.of(NotificationAggregate.builder()
                    .referenceNumber(ref)
                    .concurrencyToken(4L)
                    .status(AMEND)
                    .created(created)
                    .submittedAt(submittedAt)
                    .fulfilments(fulfilments)
                    .answersDifferFromSubmitted(true)
                    .build()));

            NotificationFulfilmentsView result = notificationService.findFulfilmentsView(ref, ORG_ID);

            assertThat(result.getReferenceNumber()).isEqualTo(ref);
            assertThat(result.getConcurrencyToken()).isEqualTo(4L);
            assertThat(result.getStatus()).isEqualTo(AMEND);
            assertThat(result.getCreated()).isEqualTo(created);
            assertThat(result.getSubmittedAt()).isEqualTo(submittedAt);
            assertThat(result.getFulfilments()).isEqualTo(fulfilments);
            assertThat(result.isAnswersDifferFromSubmitted()).isTrue();
        }

        @Test
        void findFulfilmentsView_shouldThrowNotFound_whenReferenceNumberUnknown() {
            String ref = "GBN-AG-26-ABSENT";
            when(notificationRepository.findFulfilmentFieldsByReferenceNumberAndOrganisationId(ref, ORG_ID))
                .thenReturn(Optional.empty());
            when(notificationRepository.existsByReferenceNumber(ref)).thenReturn(false);

            assertThatThrownBy(() -> notificationService.findFulfilmentsView(ref, ORG_ID))
                .isInstanceOf(NotFoundException.class)
                .hasMessageContaining(ref);
        }

        @Test
        void findFulfilmentsView_shouldThrowForbidden_whenReferenceBelongsToAnotherOrganisation() {
            String ref = "GBN-AG-26-OTHER-ORG";
            when(notificationRepository.findFulfilmentFieldsByReferenceNumberAndOrganisationId(ref, ORG_ID))
                .thenReturn(Optional.empty());
            when(notificationRepository.existsByReferenceNumber(ref)).thenReturn(true);

            assertThatThrownBy(() -> notificationService.findFulfilmentsView(ref, ORG_ID))
                .isInstanceOf(ForbiddenException.class)
                .hasMessageContaining(ref);
        }
    }

    @Nested
    class RequireTraderAccess {

        @Test
        void requireTraderAccess_shouldSucceed_whenReferenceOwnedByOrganisation() {
            String ref = "GBN-AG-26-OWNED";
            NotificationAggregate owned = NotificationAggregate.builder()
                .referenceNumber(ref)
                .organisationId(ORG_ID)
                .build();
            when(notificationRepository.findByReferenceNumberAndOrganisationId(ref, ORG_ID))
                .thenReturn(Optional.of(owned));

            assertThatCode(() -> notificationService.requireTraderAccess(ref, ORG_ID))
                .doesNotThrowAnyException();
            verify(notificationRepository).findByReferenceNumberAndOrganisationId(ref, ORG_ID);
        }

        @Test
        void requireTraderAccess_shouldThrowNotFound_whenReferenceNotOwnedByOrganisation() {
            String ref = "GBN-AG-26-OTHER-ORG";
            when(notificationRepository.findByReferenceNumberAndOrganisationId(ref, ORG_ID))
                .thenReturn(Optional.empty());

            assertThatThrownBy(() -> notificationService.requireTraderAccess(ref, ORG_ID))
                .isInstanceOf(NotFoundException.class)
                .hasMessageContaining(ref);
        }
    }

    @Nested
    class FindAllReferenceNumbers {

        @Test
        void findAllReferenceNumbers_shouldLogTheAdminPageSizeItQueriesWith() {
            when(notificationRepository.findAllReferencesBy(any(Pageable.class)))
                .thenReturn(new PageImpl<>(Collections.emptyList(), PageRequest.of(0, 50), 0));

            List<ILoggingEvent> events = loggedBy(NotificationService.class, Level.DEBUG,
                () -> notificationService.findAllReferenceNumbers(0));

            assertThat(loggedLinesOf(events).getFirst()).isEqualTo(
                new LoggedLine(
                    Level.DEBUG,
                    "Fetching notification reference numbers page",
                    Map.of("tenant.message", "page 0, pageSize 50")));
        }

        @Test
        void findAllReferenceNumbers_shouldReturnEmptyPage_whenNoNotificationsExist() {
            Page<NotificationReferenceOnly> emptyPage = new PageImpl<>(
                Collections.emptyList(), PageRequest.of(0, 54), 0);
            when(notificationRepository.findAllReferencesBy(any(Pageable.class)))
                .thenReturn(emptyPage);

            ReferenceNumberPageResponse result = notificationService.findAllReferenceNumbers(0);

            assertThat(result.content()).isEmpty();
            assertThat(result.page()).isZero();
            assertThat(result.size()).isEqualTo(54);
            assertThat(result.numberOfElements()).isZero();
            assertThat(result.totalElements()).isZero();
            assertThat(result.totalPages()).isZero();
            verify(notificationRepository, times(1)).findAllReferencesBy(any(Pageable.class));
        }

        @Test
        void findAllReferenceNumbers_shouldReturnPagedReferenceNumbers_whenNotificationsExist() {
            NotificationReferenceOnly ref1 = () -> "GBN-AG-26-ABC123";
            NotificationReferenceOnly ref2 = () -> "GBN-AG-26-XYZ456";
            Page<NotificationReferenceOnly> page = new PageImpl<>(
                List.of(ref1, ref2), PageRequest.of(0, 54), 2);
            when(notificationRepository.findAllReferencesBy(any(Pageable.class))).thenReturn(page);

            ReferenceNumberPageResponse result = notificationService.findAllReferenceNumbers(0);

            assertThat(result.content()).containsExactly("GBN-AG-26-ABC123", "GBN-AG-26-XYZ456");
            assertThat(result.totalElements()).isEqualTo(2);
            assertThat(result.totalPages()).isEqualTo(1);
            verify(notificationRepository, times(1)).findAllReferencesBy(any(Pageable.class));
        }

        @Test
        void findAllReferenceNumbers_shouldPassPageRequestWithAdminPageSizeAndNewestCreatedFirst() {
            Page<NotificationReferenceOnly> emptyPage = new PageImpl<>(
                Collections.emptyList(), PageRequest.of(2, 54), 200);
            when(notificationRepository.findAllReferencesBy(any(Pageable.class)))
                .thenReturn(emptyPage);

            notificationService.findAllReferenceNumbers(2);

            ArgumentCaptor<Pageable> pageableCaptor = ArgumentCaptor.forClass(Pageable.class);
            verify(notificationRepository).findAllReferencesBy(pageableCaptor.capture());
            Pageable pageable = pageableCaptor.getValue();
            assertThat(pageable.getPageNumber()).isEqualTo(2);
            assertThat(pageable.getPageSize()).isEqualTo(50);
            assertThat(pageable.getSort().getOrderFor("created")).isNotNull();
            assertThat(pageable.getSort().getOrderFor("created").getDirection())
                .isEqualTo(Direction.DESC);
        }
    }

    @Nested
    class DeleteByReferenceNumbers {

        private static final List<String> FOUND_REFERENCES = List.of("GBN-AG-26-000111", "GBN-AG-26-000222");
        private static final String MISSING_REFERENCE = "GBN-AG-26-MSNG00";

        private void deleteFoundReferences() {
            NotificationReferenceOnly notificationRef1 = () -> FOUND_REFERENCES.get(0);
            NotificationReferenceOnly notificationRef2 = () -> FOUND_REFERENCES.get(1);
            when(notificationRepository.findAllReferencesByReferenceNumberIn(FOUND_REFERENCES))
                .thenReturn(List.of(notificationRef1, notificationRef2));

            notificationService.deleteByReferenceNumbers(FOUND_REFERENCES,
                new AuditContext(TEST_TRACE_ID, TEST_USER_ID));
        }

        @Test
        void deleteByReferenceNumbers_shouldDeleteTheNotificationsAndTheirDocuments_whenAllFound() {
            deleteFoundReferences();

            verify(notificationRepository).deleteAllByReferenceNumberIn(FOUND_REFERENCES);
            verify(accompanyingDocumentRepository).deleteAllByNotificationReferenceNumberIn(FOUND_REFERENCES);
            verify(uploadSessionRepository).deleteAllByNotificationReferenceNumberIn(FOUND_REFERENCES);
        }

        @Test
        void deleteByReferenceNumbers_shouldAuditASuccessWithTheReferencesAndCaller_whenAllFound() {
            deleteFoundReferences();

            ArgumentCaptor<Audit> auditCaptor = ArgumentCaptor.forClass(Audit.class);
            verify(auditRepository).save(auditCaptor.capture());
            Audit saved = auditCaptor.getValue();
            assertThat(saved.getResult()).isEqualTo(Result.SUCCESS);
            assertThat(saved.getNotificationReferenceNumbers()).containsExactlyElementsOf(FOUND_REFERENCES);
            assertThat(saved.getNumberOfNotifications()).isEqualTo(2);
            assertThat(saved.getTraceId()).isEqualTo(TEST_TRACE_ID);
            assertThat(saved.getUserId()).isEqualTo(TEST_USER_ID);
        }

        private Throwable deleteWithAMissingReference() {
            String existingReference = FOUND_REFERENCES.get(0);
            List<String> requestedReferences = List.of(existingReference, MISSING_REFERENCE);
            NotificationReferenceOnly existingNotification = () -> existingReference;
            when(notificationRepository.findAllReferencesByReferenceNumberIn(requestedReferences))
                .thenReturn(List.of(existingNotification));

            return catchThrowable(() -> notificationService.deleteByReferenceNumbers(requestedReferences,
                new AuditContext(TEST_TRACE_ID, TEST_USER_ID)));
        }

        @Test
        void deleteByReferenceNumbers_shouldThrowNotFoundNamingTheMissingReference_whenAnyIsMissing() {
            Throwable thrown = deleteWithAMissingReference();

            assertThat(thrown).isInstanceOf(NotFoundException.class).hasMessageContaining(MISSING_REFERENCE);
        }

        @Test
        void deleteByReferenceNumbers_shouldDeleteNothing_whenAnyIsMissing() {
            deleteWithAMissingReference();

            verify(notificationRepository, never()).deleteAllByReferenceNumberIn(anyList());
        }

        @Test
        void deleteByReferenceNumbers_shouldAuditAFailure_whenAnyIsMissing() {
            deleteWithAMissingReference();

            ArgumentCaptor<Audit> auditCaptor = ArgumentCaptor.forClass(Audit.class);
            verify(auditRepository).save(auditCaptor.capture());
            assertThat(auditCaptor.getValue().getResult()).isEqualTo(Result.FAILURE);
        }

        @Test
        void deleteByReferenceNumbers_shouldListAllMissingReferenceNumbers_inExceptionMessage() {
            String missing1 = "GBN-AG-26-000AAA";
            String missing2 = "GBN-AG-26-000BBB";

            when(notificationRepository.findAllReferencesByReferenceNumberIn(List.of(missing1, missing2)))
                .thenReturn(Collections.emptyList());

            List<String> referenceNumbers = List.of(missing1, missing2);
            AuditContext auditContext = new AuditContext(TEST_TRACE_ID, TEST_USER_ID);

            assertThatThrownBy(
                () -> notificationService.deleteByReferenceNumbers(referenceNumbers, auditContext))
                .isInstanceOf(NotFoundException.class)
                .hasMessageContaining(missing1)
                .hasMessageContaining(missing2);
        }

        @Test
        void deleteByReferenceNumbers_shouldLogTheMissingReferenceNumbers_whenAnyIsMissing() {
            List<ILoggingEvent> lines = loggedBy(NotificationService.class, this::deleteWithAMissingReference);

            assertOneLineWithFields(
                lines,
                Level.WARN,
                "Notifications to delete not found",
                Map.of(
                    "tenant.message", "missingReferenceNumbers " + MISSING_REFERENCE,
                    "event.reason", "notification-not-found"));
        }

        @Test
        void deleteByReferenceNumbers_shouldDoNothing_whenListIsEmpty() {
            notificationService.deleteByReferenceNumbers(Collections.emptyList(),
                new AuditContext(TEST_TRACE_ID, TEST_USER_ID));

            verify(notificationRepository, never()).findAllReferencesByReferenceNumberIn(anyList());
            verify(notificationRepository, never()).deleteAllByReferenceNumberIn(anyList());
            verify(auditRepository, never()).save(any(Audit.class));
        }

        @Test
        void deleteByReferenceNumbers_shouldCascadeDeleteDocuments_whenNotificationsDeleted() {
            deleteFoundReferences();

            InOrder inOrder = inOrder(notificationRepository, accompanyingDocumentRepository, uploadSessionRepository);
            inOrder.verify(notificationRepository).deleteAllByReferenceNumberIn(FOUND_REFERENCES);
            inOrder.verify(accompanyingDocumentRepository).deleteAllByNotificationReferenceNumberIn(FOUND_REFERENCES);
            inOrder.verify(uploadSessionRepository).deleteAllByNotificationReferenceNumberIn(FOUND_REFERENCES);
        }
    }

    @Nested
    class DeleteAll {

        @Test
        void deleteAll_shouldEmptyTheNotificationsAndTheirDocumentsAndSessions() {
            when(notificationRepository.count()).thenReturn(7L);

            notificationService.deleteAll(new AuditContext(TEST_TRACE_ID, TEST_USER_ID));

            verify(notificationRepository).deleteAll();
            verify(accompanyingDocumentRepository).deleteAll();
            verify(uploadSessionRepository).deleteAll();
        }

        @Test
        void deleteAll_shouldReturnTheNumberOfNotificationsDeleted() {
            when(notificationRepository.count()).thenReturn(7L);

            assertThat(notificationService.deleteAll(new AuditContext(TEST_TRACE_ID, TEST_USER_ID)))
                .isEqualTo(7);
        }

        @Test
        void deleteAll_shouldAuditTheCountWithNoReferenceNumbers() {
            when(notificationRepository.count()).thenReturn(7L);

            notificationService.deleteAll(new AuditContext(TEST_TRACE_ID, TEST_USER_ID));

            ArgumentCaptor<Audit> auditCaptor = ArgumentCaptor.forClass(Audit.class);
            verify(auditRepository).save(auditCaptor.capture());
            Audit saved = auditCaptor.getValue();
            assertThat(saved.getAction()).isEqualTo(Action.DELETE_ALL_NOTIFICATIONS);
            assertThat(saved.getResult()).isEqualTo(Result.SUCCESS);
            assertThat(saved.getNumberOfNotifications()).isEqualTo(7);
            assertThat(saved.getNotificationReferenceNumbers()).isNull();
            assertThat(saved.getTraceId()).isEqualTo(TEST_TRACE_ID);
            assertThat(saved.getUserId()).isEqualTo(TEST_USER_ID);
        }

        @Test
        void deleteAll_shouldDeleteTheNotificationsBeforeTheirDocuments() {
            when(notificationRepository.count()).thenReturn(1L);

            notificationService.deleteAll(new AuditContext(TEST_TRACE_ID, TEST_USER_ID));

            InOrder inOrder = inOrder(notificationRepository, accompanyingDocumentRepository, uploadSessionRepository);
            inOrder.verify(notificationRepository).deleteAll();
            inOrder.verify(accompanyingDocumentRepository).deleteAll();
            inOrder.verify(uploadSessionRepository).deleteAll();
        }

        @Test
        void deleteAll_shouldReturnZeroAndStillAudit_whenThereAreNoNotifications() {
            when(notificationRepository.count()).thenReturn(0L);

            assertThat(notificationService.deleteAll(new AuditContext(TEST_TRACE_ID, TEST_USER_ID)))
                .isZero();

            ArgumentCaptor<Audit> auditCaptor = ArgumentCaptor.forClass(Audit.class);
            verify(auditRepository).save(auditCaptor.capture());
            assertThat(auditCaptor.getValue().getNumberOfNotifications()).isZero();
        }
    }

    @Nested
    class ExpiryStamping {

        @BeforeEach
        void stubCreate() {
            when(referenceNumberGenerator.generate()).thenReturn("GBN-AG-26-TTL001");
            when(notificationRepository.save(any(NotificationAggregate.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));
        }

        private NotificationAggregate create(NotificationTtlConfig ttlConfig) {
            return create(buildService(ttlConfig));
        }

        private NotificationAggregate create(NotificationService service) {
            return service.saveNotification(
                NotificationDto.builder().origin(Origin.builder().countryCode("GB").requiresRegionCode("true").internalReference("REF123").build()).build(), "", null, ORG_ID);
        }

        @Test
        void createNotification_stampsExpireAtAnExactNumberOfElapsedDays_whenAClockChangeFallsInTheWindow() {
            ZoneId zoneWithAClockChangeOn28March = ZoneId.of("Europe/London");
            Clock threeDaysBeforeTheClockChange =
                Clock.fixed(Instant.parse("2027-03-25T12:00:00Z"), zoneWithAClockChangeOn28March);
            TimeZone originalTimeZone = TimeZone.getDefault();
            TimeZone.setDefault(TimeZone.getTimeZone(zoneWithAClockChangeOn28March));
            try {
                NotificationAggregate result = create(
                    buildService(new NotificationTtlConfig(7, "dev"), threeDaysBeforeTheClockChange));

                assertThat(result.getExpireAt()).isEqualTo(Instant.parse("2027-04-01T12:00:00Z"));
            } finally {
                TimeZone.setDefault(originalTimeZone);
            }
        }

        @Test
        void createNotification_stampsExpireAt_whenDaysConfiguredAndNotProd() {
            NotificationAggregate result = create(new NotificationTtlConfig(7, "dev"));

            assertThat(result.getExpireAt()).isEqualTo(result.getCreated().plus(7, ChronoUnit.DAYS));
        }

        @Test
        void createNotification_neverStampsExpireAt_inProd_whenDaysConfigured() {
            NotificationAggregate result = create(new NotificationTtlConfig(7, "prod"));

            assertThat(result.getExpireAt()).isNull();
        }

        @Test
        void createNotification_neverStampsExpireAt_inProd_caseInsensitive() {
            NotificationAggregate result = create(new NotificationTtlConfig(7, "PROD"));

            assertThat(result.getExpireAt()).isNull();
        }

        @Test
        void createNotification_doesNotStampExpireAt_whenDaysUnconfigured() {
            NotificationAggregate result = create(new NotificationTtlConfig(null, "dev"));

            assertThat(result.getExpireAt()).isNull();
        }
    }

    @Nested
    class SubmitNotification {

        @Test
        void submitNotification_shouldRecordSubmittedAndTheSubmittedDate_whenADraftIsSubmitted() {
            String referenceNumber = "GBN-AG-26-SUBDRF";
            Instant submittedAt = Instant.parse("2026-11-19T10:15:30Z");
            NotificationService serviceOnFixedClock = buildService(
                new NotificationTtlConfig(null, "local"), Clock.fixed(submittedAt, ZoneOffset.UTC));
            NotificationAggregate notificationAggregate = storedIn(referenceNumber, DRAFT);

            NotificationAggregate result = serviceOnFixedClock.submitNotification(referenceNumber, SUBMIT_TOKEN,
                "trace-001", null, ORG_ID);

            assertThat(result.getStatus()).isEqualTo(SUBMITTED);
            assertThat(result.getSubmittedAt()).isEqualTo(submittedAt);
            assertThat(result.getUpdated()).isNotNull();
            assertThat(result.getPreAmendNotification()).isNull();
            verify(notificationRepository).save(notificationAggregate);
            OutboxEvent event = onlyOutboxEventSaved(OutboxEventType.NOTIFICATION_SUBMITTED);
            assertThat(event.getMetadata().getCorrelationId()).isEqualTo("trace-001");
            assertThat(event.getActor()).isNull();
        }

        @Test
        void submitNotification_shouldBeSubmittedWithARefreshedSubmittedDateAndAnOutboxEvent_whenAnAmendmentIsResubmitted() {
            String referenceNumber = "GBN-AG-26-RESUBM";
            Instant resubmittedAt = Instant.parse("2026-11-20T08:00:00Z");
            NotificationService serviceOnFixedClock = buildService(
                new NotificationTtlConfig(null, "local"), Clock.fixed(resubmittedAt, ZoneOffset.UTC));
            NotificationAggregate notificationAggregate = storedIn(referenceNumber, AMEND);
            notificationAggregate.setSubmittedAt(Instant.parse("2026-11-19T10:15:30Z"));

            NotificationAggregate result = serviceOnFixedClock.submitNotification(referenceNumber, SUBMIT_TOKEN,
                "trace-001", null, ORG_ID);

            assertThat(result.getStatus()).isEqualTo(SUBMITTED);
            assertThat(result.getSubmittedAt()).isEqualTo(resubmittedAt);
            verify(notificationRepository).save(notificationAggregate);
            OutboxEvent event = onlyOutboxEventSaved(OutboxEventType.NOTIFICATION_SUBMISSION_AMENDED);
            assertThat(event.getMetadata().getCorrelationId()).isEqualTo("trace-001");
            assertThat(event.getActor()).isNull();
        }

        @Test
        void submitNotification_shouldCarryEveryPartyOnTheOutboxEvent_exactlyAsStored() {
            String referenceNumber = "GBN-AG-26-REF011";
            Notification stored = Notification.builder()
                .consignor(literalParty())
                .consignee(literalParty().toBuilder().name("Consignee").build())
                .importer(literalParty().toBuilder().name("Importer").build())
                .placeOfOrigin(literalParty().toBuilder().name("Origin").build())
                .destination(literalParty().toBuilder().name("Destination").build())
                .build();
            NotificationAggregate notificationAggregate = NotificationAggregate.builder()
                .id("notif-id-ref")
                .referenceNumber(referenceNumber)
                .status(DRAFT)
                .notification(stored)
                .build();
            when(notificationRepository.findByReferenceNumberAndOrganisationId(referenceNumber, ORG_ID))
                .thenReturn(Optional.of(notificationAggregate));
            when(notificationRepository.save(any(NotificationAggregate.class)))
                .thenAnswer(inv -> inv.getArgument(0));
            Actor actor = Actor.builder().organisationId(ORG_ID).build();

            NotificationAggregate returned =
                notificationService.submitNotification(referenceNumber, SUBMIT_TOKEN, "trace-ref-001", actor, ORG_ID);

            OutboxEvent event = onlyOutboxEventSaved(OutboxEventType.NOTIFICATION_SUBMITTED);
            assertThat(event.getMetadata().getCorrelationId()).isEqualTo("trace-ref-001");
            assertThat(event.getActor()).isEqualTo(actor);
            assertThat(partyNameOnEvent(event, "consignorParty")).isEqualTo(stored.getConsignor().getName());
            assertThat(partyNameOnEvent(event, "consigneeParty")).isEqualTo(stored.getConsignee().getName());
            assertThat(partyNameOnEvent(event, "importer")).isEqualTo(stored.getImporter().getName());
            assertThat(partyNameOnEvent(event, "despatchParty")).isEqualTo(stored.getPlaceOfOrigin().getName());
            assertThat(partyNameOnEvent(event, "deliveryParty")).isEqualTo(stored.getDestination().getName());
            assertThat(returned.getNotification().getConsignor()).isEqualTo(literalParty());
        }

        @Test
        void submitNotification_shouldWriteOutboxEvent_afterSavingNotification() {
            String referenceNumber = "GBN-AG-26-ABC123";
            NotificationAggregate notificationAggregate = storedIn(referenceNumber, DRAFT);

            notificationService.submitNotification(referenceNumber, SUBMIT_TOKEN, "trace-001", null, ORG_ID);

            InOrder inOrder = inOrder(notificationRepository, outboxEventRepository);
            inOrder.verify(notificationRepository).save(notificationAggregate);
            inOrder.verify(outboxEventRepository).save(any(OutboxEvent.class));
        }

        @Test
        void submitNotification_shouldThrowOutboxWriteException_whenAppendEventFails() {
            String referenceNumber = "GBN-AG-26-ABC123";
            storedIn(referenceNumber, DRAFT);
            when(outboxEventRepository.save(any(OutboxEvent.class)))
                .thenThrow(new DuplicateKeyException("duplicate aggregateVersion"));

            assertThatThrownBy(
                () -> notificationService.submitNotification(referenceNumber, SUBMIT_TOKEN, "trace-001", null, ORG_ID))
                .isInstanceOf(OutboxWriteException.class);
        }

        @Test
        void submitNotification_shouldThrowNotFoundException_whenReferenceNumberUnknown() {
            String referenceNumber = "GBN-AG-26-ABSENT";
            assertUnknownReferenceRefusedBeforeAnyWrite(referenceNumber,
                () -> notificationService.submitNotification(referenceNumber, SUBMIT_TOKEN, "trace-001", null, ORG_ID));
        }

        @Test
        void submitNotification_shouldThrowOutboxWriteException_whenLockNotAcquired() {
            String referenceNumber = "GBN-AG-26-ABC123";
            givenStored(aggregateIn(referenceNumber, DRAFT).id("notif-id-001").build());

            when(lockProvider.lock(any())).thenReturn(Optional.empty());

            assertOutboxWriteFailsAfterThreeLockAttempts(
                () -> notificationService.submitNotification(referenceNumber, SUBMIT_TOKEN, "trace-001", null, ORG_ID),
                referenceNumber, "trace-001");
        }

        @Test
        void submitNotification_shouldSetStatusToSubmittedAndSave_whenAmend() {
            String referenceNumber = "GBN-AG-26-AMEND1";
            NotificationAggregate notificationAggregate = storedIn(referenceNumber, AMEND);

            NotificationAggregate result = notificationService.submitNotification(referenceNumber, SUBMIT_TOKEN,
                "trace-002", null, ORG_ID);

            assertThat(result.getStatus()).isEqualTo(SUBMITTED);
            assertThat(result.getUpdated()).isNotNull();
            verify(notificationRepository).save(notificationAggregate);
            OutboxEvent event = onlyOutboxEventSaved(OutboxEventType.NOTIFICATION_SUBMISSION_AMENDED);
            assertThat(event.getMetadata().getCorrelationId()).isEqualTo("trace-002");
            assertThat(event.getActor()).isNull();
        }

        @Test
        void submitNotification_shouldThrowBadRequest_whenAlreadySubmitted() {
            String referenceNumber = "GBN-AG-26-ALREADY";
            givenStored(aggregateIn(referenceNumber, SUBMITTED).id("notif-id-already").build());

            assertThatThrownBy(
                () -> notificationService.submitNotification(referenceNumber, SUBMIT_TOKEN, "trace-003", null, ORG_ID))
                .isInstanceOf(BadRequestException.class)
                .hasMessageContaining("SUBMITTED");

            verify(notificationRepository, never()).save(any());
            verifyNoOutboxEventSaved();
            verify(lockProvider, never()).lock(any());
        }

        @Test
        void submitNotification_shouldThrowBadRequest_whenDeleted() {
            String referenceNumber = "GBN-AG-26-DELETED";
            givenStored(aggregateIn(referenceNumber, DELETED).id("notif-id-deleted").build());

            assertThatThrownBy(
                () -> notificationService.submitNotification(referenceNumber, SUBMIT_TOKEN, "trace-004", null, ORG_ID))
                .isInstanceOf(BadRequestException.class)
                .hasMessageContaining("DELETED");

            verify(notificationRepository, never()).save(any());
            verifyNoOutboxEventSaved();
        }

        @Test
        void submitNotification_shouldSaveAtTheExpectedConcurrencyToken() {
            String referenceNumber = "GBN-AG-26-TOKEN1";
            NotificationAggregate notificationAggregate = NotificationAggregate.builder()
                .id("notif-id-token")
                .referenceNumber(referenceNumber)
                .status(DRAFT)
                .concurrencyToken(8L)
                .notification(Notification.builder().build())
                .build();
            when(notificationRepository.findByReferenceNumberAndOrganisationId(referenceNumber, ORG_ID))
                .thenReturn(Optional.of(notificationAggregate));
            ArgumentCaptor<NotificationAggregate> savedCaptor = ArgumentCaptor.forClass(NotificationAggregate.class);
            when(notificationRepository.save(savedCaptor.capture()))
                .thenThrow(new OptimisticLockingFailureException("stale"));

            assertThatThrownBy(
                () -> notificationService.submitNotification(referenceNumber, SUBMIT_TOKEN, "trace-005", null, ORG_ID))
                .isInstanceOf(OptimisticLockingFailureException.class);

            assertThat(savedCaptor.getValue().getConcurrencyToken()).isEqualTo(SUBMIT_TOKEN);
            verifyNoOutboxEventSaved();
        }

        @Test
        void submitNotification_shouldThrowBadRequest_whenConcurrencyTokenNull() {
            String referenceNumber = "GBN-AG-26-NOTOKN";
            NotificationAggregate notificationAggregate = NotificationAggregate.builder()
                .id("notif-id-no-token")
                .referenceNumber(referenceNumber)
                .status(DRAFT)
                .notification(Notification.builder().build())
                .build();
            when(notificationRepository.findByReferenceNumberAndOrganisationId(referenceNumber, ORG_ID))
                .thenReturn(Optional.of(notificationAggregate));

            assertThatThrownBy(
                () -> notificationService.submitNotification(referenceNumber, null, "trace-006", null, ORG_ID))
                .isInstanceOf(BadRequestException.class)
                .hasMessageContaining("concurrencyToken");

            verify(notificationRepository, never()).save(any());
            verify(lockProvider, never()).lock(any());
        }
    }

    @Nested
    class AmendNotification {

        @Test
        void amendNotification_shouldSetStatusToAmendAndSave_whenSubmitted() {
            String referenceNumber = "GBN-AG-26-AMD001";
            NotificationAggregate notificationAggregate = NotificationAggregate.builder()
                .id("notif-id-amd-1")
                .referenceNumber(referenceNumber)
                .status(SUBMITTED)
                .notification(Notification.builder().build())
                .fulfilments(List.of(new Document("obligationId", "amd-1")))
                .build();

            when(notificationRepository.findByReferenceNumberAndOrganisationId(referenceNumber, ORG_ID))
                .thenReturn(Optional.of(notificationAggregate));
            when(notificationRepository.save(any(NotificationAggregate.class)))
                .thenAnswer(inv -> inv.getArgument(0));

            NotificationAggregate result = notificationService.amendNotification(referenceNumber,
                "trace-amd-1", null, ORG_ID);

            assertThat(result.getStatus()).isEqualTo(AMEND);
            assertThat(result.getUpdated()).isNotNull();
            assertThat(result.getPreAmendNotification()).isNotNull();
            assertThat(result.getPreAmendNotification().getOrigin()).isNull();
            verify(notificationRepository).save(notificationAggregate);
            OutboxEvent event = onlyOutboxEventSaved(OutboxEventType.NOTIFICATION_AMENDMENT_REQUESTED);
            assertThat(event.getMetadata().getCorrelationId()).isEqualTo("trace-amd-1");
            assertThat(event.getActor()).isNull();
        }

        @Test
        void amendNotification_shouldCapturePreAmendSnapshotFromLiveContent() {
            String referenceNumber = "GBN-AG-26-AMD008";
            NotificationAggregate notificationAggregate = NotificationAggregate.builder()
                .id("notif-id-amd-8")
                .referenceNumber(referenceNumber)
                .status(SUBMITTED)
                .notification(Notification.builder()
                    .origin(Origin.builder().countryCode("GB").requiresRegionCode("true").internalReference("LIVE-REF").build())
                    .build())
                .fulfilments(List.of(new Document("obligationId", "amd-8")))
                .build();

            when(notificationRepository.findByReferenceNumberAndOrganisationId(referenceNumber, ORG_ID))
                .thenReturn(Optional.of(notificationAggregate));
            when(notificationRepository.save(any(NotificationAggregate.class)))
                .thenAnswer(inv -> inv.getArgument(0));

            notificationService.amendNotification(referenceNumber, "trace-amd-8", null, ORG_ID);

            assertThat(notificationAggregate.getPreAmendNotification()).isNotNull();
            assertThat(notificationAggregate.getPreAmendNotification().getOrigin().getInternalReference())
                .isEqualTo("LIVE-REF");
        }

        @Test
        void amendNotification_shouldWriteOutboxEvent_afterSavingNotification() {
            String referenceNumber = "GBN-AG-26-AMD002";
            NotificationAggregate notificationAggregate = NotificationAggregate.builder()
                .id("notif-id-amd-2")
                .referenceNumber(referenceNumber)
                .status(SUBMITTED)
                .notification(Notification.builder().build())
                .fulfilments(List.of(new Document("obligationId", "amd-2")))
                .build();

            when(notificationRepository.findByReferenceNumberAndOrganisationId(referenceNumber, ORG_ID))
                .thenReturn(Optional.of(notificationAggregate));
            when(notificationRepository.save(any(NotificationAggregate.class)))
                .thenAnswer(inv -> inv.getArgument(0));

            notificationService.amendNotification(referenceNumber, "trace-amd-2", null, ORG_ID);

            InOrder inOrder = inOrder(notificationRepository, outboxEventRepository);
            inOrder.verify(notificationRepository).save(notificationAggregate);
            inOrder.verify(outboxEventRepository).save(any(OutboxEvent.class));
        }

        @Test
        void amendNotification_shouldThrow_whenFulfilmentsMissing() {
            String referenceNumber = "GBN-AG-26-AMD009";
            givenStored(aggregateIn(referenceNumber, SUBMITTED).id("notif-id-amd-9").build());

            assertThatThrownBy(
                () -> notificationService.amendNotification(referenceNumber, "trace-amd-9", null, ORG_ID))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("fulfilments payload is missing");

            verify(notificationRepository, never()).save(any());
            verifyNoOutboxEventSaved();
        }

        @Test
        void amendNotification_shouldThrowBadRequest_whenDraft() {
            String referenceNumber = "GBN-AG-26-AMD003";
            givenStored(aggregateIn(referenceNumber, DRAFT).id("notif-id-amd-3").build());

            assertThatThrownBy(
                () -> notificationService.amendNotification(referenceNumber, "trace-amd-3", null, ORG_ID))
                .isInstanceOf(BadRequestException.class)
                .hasMessageContaining("DRAFT");

            verify(notificationRepository, never()).save(any());
            verifyNoOutboxEventSaved();
            verify(lockProvider, never()).lock(any());
        }

        @Test
        void amendNotification_shouldThrowBadRequest_whenAlreadyAmend() {
            String referenceNumber = "GBN-AG-26-AMD004";
            givenStored(aggregateIn(referenceNumber, AMEND).id("notif-id-amd-4").build());

            assertThatThrownBy(
                () -> notificationService.amendNotification(referenceNumber, "trace-amd-4", null, ORG_ID))
                .isInstanceOf(BadRequestException.class)
                .hasMessageContaining("AMEND");

            verify(notificationRepository, never()).save(any());
            verifyNoOutboxEventSaved();
        }

        @Test
        void amendNotification_shouldThrowNotFoundException_whenReferenceNumberUnknown() {
            String referenceNumber = "GBN-AG-26-ABSENT";
            assertUnknownReferenceRefusedBeforeAnyWrite(referenceNumber,
                () -> notificationService.amendNotification(referenceNumber, "trace-amd-5", null, ORG_ID));
        }

        @Test
        void amendNotification_shouldThrowOutboxWriteException_whenLockNotAcquired() {
            String referenceNumber = "GBN-AG-26-AMD006";
            givenStored(aggregateIn(referenceNumber, SUBMITTED)
                .id("notif-id-amd-6")
                .fulfilments(List.of(new Document("obligationId", "amd-6")))
                .build());

            when(lockProvider.lock(any())).thenReturn(Optional.empty());

            assertOutboxWriteFailsAfterThreeLockAttempts(
                () -> notificationService.amendNotification(referenceNumber, "trace-amd-6", null, ORG_ID),
                referenceNumber, "trace-amd-6");
        }

        @Test
        void amendNotification_shouldThrowOutboxWriteException_whenAppendEventFails() {
            String referenceNumber = "GBN-AG-26-AMD007";
            NotificationAggregate notificationAggregate = NotificationAggregate.builder()
                .id("notif-id-amd-7")
                .referenceNumber(referenceNumber)
                .status(SUBMITTED)
                .notification(Notification.builder().build())
                .fulfilments(List.of(new Document("obligationId", "amd-7")))
                .build();

            when(notificationRepository.findByReferenceNumberAndOrganisationId(referenceNumber, ORG_ID))
                .thenReturn(Optional.of(notificationAggregate));
            when(notificationRepository.save(any(NotificationAggregate.class)))
                .thenAnswer(inv -> inv.getArgument(0));
            when(outboxEventRepository.save(any(OutboxEvent.class)))
                .thenThrow(new DuplicateKeyException("duplicate aggregateVersion"));

            assertThatThrownBy(
                () -> notificationService.amendNotification(referenceNumber, "trace-amd-7", null, ORG_ID))
                .isInstanceOf(OutboxWriteException.class);
        }
    }

    @Nested
    class CancelAmendNotification {

        @Test
        void cancelAmendNotification_shouldRestorePreAmendSnapshotAndSetSubmitted() {
            String referenceNumber = "GBN-AG-26-CAN001";
            Notification preAmendSnapshot = Notification.builder()
                .origin(Origin.builder().countryCode("GB").requiresRegionCode("true").internalReference("ORIGINAL-REF").build())
                .build();
            NotificationAggregate notificationAggregate = NotificationAggregate.builder()
                .id("notif-id-can-1")
                .referenceNumber(referenceNumber)
                .status(AMEND)
                .notification(Notification.builder()
                    .origin(Origin.builder().countryCode("FR").requiresRegionCode("false").internalReference("EDITED-REF").build())
                    .build())
                .preAmendNotification(preAmendSnapshot)
                .build();

            when(notificationRepository.findByReferenceNumberAndOrganisationId(referenceNumber, ORG_ID))
                .thenReturn(Optional.of(notificationAggregate));
            when(notificationRepository.save(any(NotificationAggregate.class)))
                .thenAnswer(inv -> inv.getArgument(0));

            NotificationAggregate result = notificationService.cancelAmendNotification(referenceNumber, "trace", null, ORG_ID);

            assertThat(result.getStatus()).isEqualTo(SUBMITTED);
            assertThat(result.getPreAmendNotification()).isNull();
            assertThat(result.getNotification().getOrigin().getInternalReference()).isEqualTo("ORIGINAL-REF");
            assertThat(result.getUpdated()).isNotNull();
            verify(notificationRepository).save(notificationAggregate);
            onlyOutboxEventSaved(OutboxEventType.NOTIFICATION_AMENDMENT_CANCELLED);
        }

        @Test
        void cancelAmend_shouldPutThePreAmendSnapshotOnTheOutboxEvent_notTheAmendedParty() {
            Notification preAmendSnapshot = Notification.builder()
                .placeOfOrigin(ConsignmentParty.builder()
                    .name("Frozen Origin")
                    .build())
                .build();
            NotificationAggregate notificationAggregate = NotificationAggregate.builder()
                .id("notif-id-can-freeze")
                .referenceNumber("GBN-AG-26-CANF01")
                .status(AMEND)
                .notification(Notification.builder()
                    .placeOfOrigin(ConsignmentParty.builder().name("Amended Origin").build())
                    .build())
                .preAmendNotification(preAmendSnapshot)
                .build();

            when(notificationRepository.findByReferenceNumberAndOrganisationId("GBN-AG-26-CANF01", ORG_ID))
                .thenReturn(Optional.of(notificationAggregate));
            when(notificationRepository.save(any(NotificationAggregate.class)))
                .thenAnswer(inv -> inv.getArgument(0));

            NotificationAggregate result =
                notificationService.cancelAmendNotification("GBN-AG-26-CANF01", "trace", null, ORG_ID);

            assertThat(result.getNotification().getPlaceOfOrigin().getName())
                .isEqualTo("Frozen Origin");
            assertThat(result.getPreAmendNotification()).isNull();
            OutboxEvent event = onlyOutboxEventSaved(OutboxEventType.NOTIFICATION_AMENDMENT_CANCELLED);
            assertThat(event.getMetadata().getCorrelationId()).isEqualTo("trace");
            assertThat(event.getActor()).isNull();
            assertThat(partyNameOnEvent(event, "despatchParty")).isEqualTo("Frozen Origin");
        }

        @Test
        void cancelAmendNotification_shouldThrowBadRequest_whenNotAmend() {
            String referenceNumber = "GBN-AG-26-CAN002";
            givenStored(aggregateIn(referenceNumber, SUBMITTED).build());

            assertThatThrownBy(() -> notificationService.cancelAmendNotification(referenceNumber, "trace", null, ORG_ID))
                .isInstanceOf(BadRequestException.class)
                .hasMessageContaining("SUBMITTED");

            verify(notificationRepository, never()).save(any());
        }

        @Test
        void cancelAmendNotification_shouldThrowBadRequest_whenPreAmendSnapshotMissing() {
            String referenceNumber = "GBN-AG-26-CAN003";
            NotificationAggregate notificationAggregate = NotificationAggregate.builder()
                .referenceNumber(referenceNumber)
                .status(AMEND)
                .notification(Notification.builder().build())
                .preAmendNotification(null)
                .build();

            when(notificationRepository.findByReferenceNumberAndOrganisationId(referenceNumber, ORG_ID))
                .thenReturn(Optional.of(notificationAggregate));

            assertThatThrownBy(() -> notificationService.cancelAmendNotification(referenceNumber, "trace", null, ORG_ID))
                .isInstanceOf(BadRequestException.class)
                .hasMessageContaining("pre-amend");

            verify(notificationRepository, never()).save(any());
        }

        @Test
        void cancelAmendNotification_shouldThrowNotFound_whenReferenceNumberUnknown() {
            when(notificationRepository.findByReferenceNumberAndOrganisationId("GBN-AG-26-ABSENT", ORG_ID))
                .thenReturn(Optional.empty());

            assertThatThrownBy(
                () -> notificationService.cancelAmendNotification("GBN-AG-26-ABSENT", "trace", null, ORG_ID))
                .isInstanceOf(NotFoundException.class);

            verify(notificationRepository, never()).save(any());
        }
    }

    @Nested
    class CopyNotification {

        @Test
        void copyNotification_shouldCreateNewDraftWithNewReferenceNumber() {
            String sourceRef = "GBN-AG-26-SRC001";
            String newRef = "GBN-AG-26-NEW001";
            NotificationAggregate source = NotificationAggregate.builder()
                .referenceNumber(sourceRef)
                .notification(Notification.builder()
                    .origin(Origin.builder().countryCode("IE").requiresRegionCode("no").internalReference("INT-REF-DO-NOT-COPY").build())
                    .build())
                .status(NotificationStatus.DRAFT)
                .concurrencyToken(0L)
                .build();

            when(notificationRepository.findByReferenceNumberAndOrganisationId(sourceRef, ORG_ID))
                .thenReturn(Optional.of(source));
            when(referenceNumberGenerator.generate()).thenReturn(newRef);
            when(notificationRepository.save(any(NotificationAggregate.class)))
                .thenAnswer(inv -> inv.getArgument(0));

            NotificationAggregate result = notificationService.copyNotification(sourceRef, 0L, "trace", null, ORG_ID);

            assertThat(result.getReferenceNumber()).isEqualTo(newRef);
            assertThat(result.getStatus()).isEqualTo(NotificationStatus.DRAFT);
        }

        @Test
        void copyNotification_shouldCreateNewDraftFromSubmittedSource() {
            String sourceRef = "GBN-AG-26-SUB001";
            String newRef = "GBN-AG-26-NEW002";
            NotificationAggregate source = NotificationAggregate.builder()
                .referenceNumber(sourceRef)
                .notification(Notification.builder()
                    .origin(Origin.builder().countryCode("IE").requiresRegionCode("no").internalReference("INT-REF-DO-NOT-COPY").build())
                    .build())
                .status(NotificationStatus.SUBMITTED)
                .concurrencyToken(0L)
                .build();

            NotificationAggregate saved = copyAndCaptureSaved(source, newRef);

            assertThat(saved.getReferenceNumber()).isEqualTo(newRef);
            assertThat(saved.getStatus()).isEqualTo(NotificationStatus.DRAFT);
            assertThat(saved.getOrganisationId()).isEqualTo(ORG_ID);
        }

        @Test
        void copyNotification_shouldCopyTheSourceFulfilmentsPayload() {
            String sourceRef = "GBN-AG-26-SRC002";
            String newRef = "GBN-AG-26-CPY002";
            List<Document> sourceFulfilments = List.of(fulfilment("FR"));
            NotificationAggregate source = aggregateIn(sourceRef, DRAFT)
                .concurrencyToken(0L)
                .fulfilments(new ArrayList<>(sourceFulfilments))
                .notification(Notification.builder().build())
                .build();

            NotificationAggregate saved = copyAndCaptureSaved(source, newRef);

            assertThat(saved.getStatus()).isEqualTo(NotificationStatus.DRAFT);
            assertThat(saved.getFulfilments()).isEqualTo(sourceFulfilments);
        }

        @Test
        void copyNotification_shouldCopyThePreAmendFulfilmentsPayloadRatherThanTheEditsInProgress() {
            String sourceRef = "GBN-AG-26-AMD010";
            String newRef = "GBN-AG-26-NEW011";
            List<Document> submittedFulfilments = List.of(fulfilment("FR"));
            List<Document> inProgressFulfilments = List.of(fulfilment("DE"));
            NotificationAggregate source = aggregateIn(sourceRef, AMEND)
                .concurrencyToken(0L)
                .fulfilments(new ArrayList<>(inProgressFulfilments))
                .preAmendFulfilments(new ArrayList<>(submittedFulfilments))
                .notification(Notification.builder().build())
                .build();

            NotificationAggregate saved = copyAndCaptureSaved(source, newRef);

            assertThat(saved.getFulfilments()).isEqualTo(submittedFulfilments);
        }

        @Test
        void copyNotification_shouldDeepCopyTheFulfilmentsPayload() {
            String sourceRef = "GBN-AG-26-SRC003";
            String newRef = "GBN-AG-26-CPY003";
            Document entry = fulfilment("FR");
            NotificationAggregate source = aggregateIn(sourceRef, DRAFT)
                .concurrencyToken(0L)
                .fulfilments(new ArrayList<>(List.of(entry)))
                .notification(Notification.builder().build())
                .build();

            NotificationAggregate saved = copyAndCaptureSaved(source, newRef);
            entry.put("value", "DE");

            assertThat(saved.getFulfilments().getFirst().getString("value")).isEqualTo("FR");
        }

        @Test
        void copyNotification_shouldStartWithTheContentOfANewlyCreatedNotification() {
            String sourceRef = "GBN-AG-26-SRC004";
            String newRef = "GBN-AG-26-CPY004";
            Commodity commodity = Commodity.builder()
                .name("Cattle")
                .commodityCode("0102")
                .description("Live cattle")
                .totalNoOfAnimals(10L)
                .totalNoOfPackages(5)
                .species(List.of(species()))
                .build();
            NotificationAggregate source = aggregateIn(sourceRef, DRAFT)
                .concurrencyToken(0L)
                .notification(Notification.builder()
                    .origin(Origin.builder().countryCode("FR").requiresRegionCode("no").internalReference("DO-NOT-COPY").build())
                    .commodities(List.of(commodity))
                    .additionalDetails(new AdditionalDetails("Slaughter", "no"))
                    .consignor(consignors().getFirst())
                    .transport(Transport.builder()
                        .portOfEntry("GBFXT")
                        .arrivalDate(LocalDate.parse("2026-06-01"))
                        .build())
                    .build())
                .build();

            NotificationAggregate saved = copyAndCaptureSaved(source, newRef);

            assertThat(saved.getNotification().getOrigin()).isNull();
            assertThat(saved.getNotification().getAdditionalDetails()).isNull();
            assertThat(saved.getNotification().getConsignor()).isNull();
            assertThat(saved.getNotification().getTransport()).isNull();
            assertThat(saved.getNotification().getCommodities()).isEmpty();
        }

        @Test
        void copyNotification_shouldCreateNewDraftFromAmendSource() {
            String sourceRef = "GBN-AG-26-AMD001";
            String newRef = "GBN-AG-26-NEW-AMD";
            NotificationAggregate source = NotificationAggregate.builder()
                .referenceNumber(sourceRef)
                .notification(Notification.builder()
                    .origin(Origin.builder().countryCode("IE").requiresRegionCode("no").internalReference("INT-REF-DO-NOT-COPY").build())
                    .build())
                .status(AMEND)
                .concurrencyToken(0L)
                .build();

            when(notificationRepository.findByReferenceNumberAndOrganisationId(sourceRef, ORG_ID))
                .thenReturn(Optional.of(source));
            when(referenceNumberGenerator.generate()).thenReturn(newRef);
            when(notificationRepository.save(any(NotificationAggregate.class)))
                .thenAnswer(inv -> inv.getArgument(0));

            NotificationAggregate result = notificationService.copyNotification(sourceRef, 0L, "trace", null, ORG_ID);

            assertThat(result.getReferenceNumber()).isEqualTo(newRef);
            assertThat(result.getStatus()).isEqualTo(DRAFT);
        }

        @Test
        void copyNotification_shouldThrowNotFoundException_whenSourceNotFound() {
            String sourceRef = "GBN-AG-26-ABSENT";
            when(notificationRepository.findByReferenceNumberAndOrganisationId(sourceRef, ORG_ID))
                .thenReturn(Optional.empty());

            assertThatThrownBy(() -> notificationService.copyNotification(sourceRef, 0L, "trace", null, ORG_ID))
                .isInstanceOf(NotFoundException.class)
                .hasMessageContaining(sourceRef);

            verify(notificationRepository, never()).save(any());
        }

        @Test
        void copyNotification_shouldThrowBadRequestException_whenSourceIsDeleted() {
            String sourceRef = "GBN-AG-26-DELETED";
            NotificationAggregate deleted = NotificationAggregate.builder()
                .referenceNumber(sourceRef)
                .status(NotificationStatus.DELETED)
                .notification(Notification.builder().build())
                .build();
            when(notificationRepository.findByReferenceNumberAndOrganisationId(sourceRef, ORG_ID))
                .thenReturn(Optional.of(deleted));

            assertThatThrownBy(() -> notificationService.copyNotification(sourceRef, 0L, "trace", null, ORG_ID))
                .isInstanceOf(BadRequestException.class)
                .hasMessageContaining("DELETED");

            verify(notificationRepository, never()).save(any());
        }

        @Test
        void copyNotification_shouldThrowIllegalState_whenExpectedConcurrencyTokenIsNull() {
            String sourceRef = "GBN-AG-26-NULLEV";
            NotificationAggregate source = NotificationAggregate.builder()
                .referenceNumber(sourceRef)
                .status(NotificationStatus.DRAFT)
                .notification(Notification.builder().build())
                .concurrencyToken(5L)
                .build();
            when(notificationRepository.findByReferenceNumberAndOrganisationId(sourceRef, ORG_ID))
                .thenReturn(Optional.of(source));

            assertThatThrownBy(() -> notificationService.copyNotification(sourceRef, null, "trace", null, ORG_ID))
                .isInstanceOf(IllegalStateException.class);

            verify(notificationRepository, never()).save(any());
        }

        @Test
        void copyNotification_shouldThrowIllegalState_whenPersistedConcurrencyTokenIsNull() {
            String sourceRef = "GBN-AG-26-NULLPV";
            NotificationAggregate source = NotificationAggregate.builder()
                .referenceNumber(sourceRef)
                .status(NotificationStatus.DRAFT)
                .notification(Notification.builder().build())
                .build();
            when(notificationRepository.findByReferenceNumberAndOrganisationId(sourceRef, ORG_ID))
                .thenReturn(Optional.of(source));

            assertThatThrownBy(() -> notificationService.copyNotification(sourceRef, 0L, "trace", null, ORG_ID))
                .isInstanceOf(IllegalStateException.class);

            verify(notificationRepository, never()).save(any());
        }

        @Test
        void copyNotification_shouldEmitNotificationCreated_forNewNotification() {
            String sourceRef = "GBN-AG-26-CPY-SRC";
            String newRef = "GBN-AG-26-CPY-NEW";
            NotificationAggregate source = NotificationAggregate.builder()
                .referenceNumber(sourceRef)
                .status(NotificationStatus.DRAFT)
                .notification(Notification.builder().build())
                .concurrencyToken(0L)
                .build();

            when(notificationRepository.findByReferenceNumberAndOrganisationId(sourceRef, ORG_ID))
                .thenReturn(Optional.of(source));
            when(referenceNumberGenerator.generate()).thenReturn(newRef);
            when(notificationRepository.save(any(NotificationAggregate.class)))
                .thenAnswer(inv -> inv.getArgument(0));

            notificationService.copyNotification(sourceRef, 0L, "trace", null, ORG_ID);

            onlyOutboxEventSaved(OutboxEventType.NOTIFICATION_CREATED);
        }

        @Test
        void copyNotification_shouldPersistTheSourceFulfilmentsAndWriteACreatedEvent() {
            String sourceRef = "GBN-AG-26-CPY-REF";
            String newRef = "GBN-AG-26-CPY-OUT";
            List<Document> sourceFulfilments = List.of(fulfilment("FR"));
            NotificationAggregate source = aggregateIn(sourceRef, SUBMITTED)
                .concurrencyToken(0L)
                .fulfilments(new ArrayList<>(sourceFulfilments))
                .notification(Notification.builder().build())
                .build();

            when(notificationRepository.findByReferenceNumberAndOrganisationId(sourceRef, ORG_ID))
                .thenReturn(Optional.of(source));
            when(referenceNumberGenerator.generate()).thenReturn(newRef);
            when(notificationRepository.save(any(NotificationAggregate.class)))
                .thenAnswer(inv -> inv.getArgument(0));

            Actor actor = Actor.builder().organisationId(ORG_ID).build();

            notificationService.copyNotification(sourceRef, 0L, "trace", actor, ORG_ID);

            ArgumentCaptor<NotificationAggregate> savedCaptor =
                ArgumentCaptor.forClass(NotificationAggregate.class);
            verify(notificationRepository).save(savedCaptor.capture());
            assertThat(savedCaptor.getValue().getFulfilments()).isEqualTo(sourceFulfilments);

            OutboxEvent event = onlyOutboxEventSaved(OutboxEventType.NOTIFICATION_CREATED);
            assertThat(event.getMetadata().getCorrelationId()).isEqualTo("trace");
            assertThat(event.getActor()).isEqualTo(actor);
        }
    }

    @Nested
    class AnswersDifferFromSubmitted {

        private static final String REF = "GBN-AG-26-DIF001";

        private Origin origin(String internalReference) {
            return Origin.builder().countryCode("GB").requiresRegionCode("no")
                .internalReference(internalReference).build();
        }

        private void givenSubmitted(List<Commodity> commodities) {
            givenStored(aggregateIn(REF, SUBMITTED)
                .id("db-id-dif")
                .notification(Notification.builder()
                    .origin(origin("ORIGINAL"))
                    .commodities(commodities)
                    .build())
                .fulfilments(new ArrayList<>(List.of(new Document("obligationId", "original"))))
                .build());
            givenSaveReturnsItsArgument();
        }

        private NotificationDto.NotificationDtoBuilder<?, ?> putOf(Origin origin) {
            return NotificationDto.builder()
                .referenceNumber(REF)
                .concurrencyToken(0L)
                .origin(origin)
                .commodities(new ArrayList<>())
                .fulfilments(List.of(new Document("obligationId", "original")));
        }

        @Test
        void replace_shouldFlagAnswersAsDifferent_whenAmendChangesAnAnswer() {
            givenSubmitted(new ArrayList<>());
            notificationService.amendNotification(REF, "trace", null, ORG_ID);

            NotificationAggregate result = notificationService.replace(
                REF, putOf(origin("CHANGED")).build(), "trace", null, ORG_ID);

            assertThat(result.isAnswersDifferFromSubmitted()).isTrue();
        }

        @Test
        void replace_shouldNotFlagAnswersAsDifferent_whenSpeciesNullMatchesSnapshotEmptyList() {
            givenSubmitted(new ArrayList<>(List.of(
                Commodity.builder().name("Cattle").species(new ArrayList<>()).build())));
            notificationService.amendNotification(REF, "trace", null, ORG_ID);

            NotificationAggregate result = notificationService.replace(REF,
                putOf(origin("ORIGINAL"))
                    .commodities(List.of(Commodity.builder().name("Cattle").species(null).build()))
                    .build(),
                "trace", null, ORG_ID);

            assertThat(result.isAnswersDifferFromSubmitted()).isFalse();
        }

        @Test
        void replace_shouldNotFlagAnswersAsDifferent_whenOnlyTheFulfilmentsPayloadChanges() {
            givenSubmitted(new ArrayList<>());
            notificationService.amendNotification(REF, "trace", null, ORG_ID);

            NotificationAggregate result = notificationService.replace(REF,
                putOf(origin("ORIGINAL")).fulfilments(List.of(new Document("obligationId", "edited"))).build(),
                "trace", null, ORG_ID);

            assertThat(result.isAnswersDifferFromSubmitted()).isFalse();
        }

        @Test
        void replace_shouldSetTheFlagFalse_whenTheOriginalAnswerIsPutBack() {
            givenSubmitted(new ArrayList<>());
            notificationService.amendNotification(REF, "trace", null, ORG_ID);
            notificationService.replace(REF, putOf(origin("CHANGED")).build(), "trace", null, ORG_ID);

            NotificationAggregate result = notificationService.replace(
                REF, putOf(origin("ORIGINAL")).build(), "trace", null, ORG_ID);

            assertThat(result.isAnswersDifferFromSubmitted()).isFalse();
        }

        private NotificationAggregate replaceOriginOnStoredWithNoSnapshot(NotificationStatus status) {
            givenStored(aggregateIn(REF, status)
                .notification(Notification.builder().origin(origin("ORIGINAL")).build())
                .build());
            givenSaveReturnsItsArgument();

            return notificationService.replace(
                REF, putOf(origin("CHANGED")).build(), "trace", null, ORG_ID);
        }

        @Test
        void replace_shouldReportAnswersAsUnchanged_whenAnAmendmentHasNoSubmittedSnapshot() {
            NotificationAggregate result = replaceOriginOnStoredWithNoSnapshot(AMEND);

            assertThat(result.isAnswersDifferFromSubmitted()).isFalse();
        }

        @Test
        void replace_shouldLeaveTheFlagFalse_whenSavingADraft() {
            givenStored(aggregateIn(REF, DRAFT)
                .notification(Notification.builder().origin(origin("ORIGINAL")).build())
                .preAmendNotification(Notification.builder().origin(origin("SUBMITTED")).build())
                .build());
            givenSaveReturnsItsArgument();

            NotificationAggregate result = notificationService.replace(
                REF, putOf(origin("CHANGED")).build(), "trace", null, ORG_ID);

            assertThat(result.isAnswersDifferFromSubmitted()).isFalse();
        }

        @Test
        void submitNotification_shouldSetTheFlagFalse_whenResubmittingAnAmendment() {
            givenSubmitted(new ArrayList<>());
            notificationService.amendNotification(REF, "trace", null, ORG_ID);
            notificationService.replace(REF, putOf(origin("CHANGED")).build(), "trace", null, ORG_ID);

            NotificationAggregate result = notificationService.submitNotification(
                REF, 0L, "trace", null, ORG_ID);

            assertThat(result.isAnswersDifferFromSubmitted()).isFalse();
        }

        @Test
        void cancelAmendNotification_shouldSetTheFlagFalse() {
            givenSubmitted(new ArrayList<>());
            notificationService.amendNotification(REF, "trace", null, ORG_ID);
            notificationService.replace(REF, putOf(origin("CHANGED")).build(), "trace", null, ORG_ID);

            NotificationAggregate result = notificationService.cancelAmendNotification(
                REF, "trace", null, ORG_ID);

            assertThat(result.isAnswersDifferFromSubmitted()).isFalse();
        }
    }

    @Nested
    class Fulfilments {

        @Test
        void replace_shouldReplaceContentIncludingFulfilments_whenDraft() {
            String ref = "GBN-AG-26-REP001";
            NotificationAggregate existing = NotificationAggregate.builder()
                .id("db-id-1")
                .referenceNumber(ref)
                .status(DRAFT)
                .notification(Notification.builder()
                    .origin(Origin.builder().countryCode("FR").requiresRegionCode("no").internalReference("OLD").build())
                    .build())
                .build();
            List<Document> newFulfilments = List.of(new Document("obligationId", "abc"));
            NotificationDto dto = NotificationDto.builder()
                .referenceNumber(ref)
                .concurrencyToken(0L)
                .origin(Origin.builder().countryCode("GB").requiresRegionCode("no").internalReference("NEW").build())
                .fulfilments(newFulfilments)
                .build();

            givenStored(existing);
            givenSaveReturnsItsArgument();

            NotificationAggregate result = notificationService.replace(ref, dto, "trace", null, ORG_ID);

            assertThat(result.getNotification().getOrigin().getCountryCode()).isEqualTo("GB");
            assertThat(result.getFulfilments()).isEqualTo(newFulfilments);
            assertThat(result.getUpdated()).isNotNull();
            verify(notificationRepository).save(existing);
            assertThat(onlyOutboxEventSaved(OutboxEventType.NOTIFICATION_EDITED).getMetadata().getCorrelationId())
                .isEqualTo("trace");
        }

        @Test
        void replace_shouldReplaceContentIncludingFulfilments_whenAmend() {
            String ref = "GBN-AG-26-REP002";
            NotificationDto dto = NotificationDto.builder()
                .referenceNumber(ref)
                .concurrencyToken(0L)
                .origin(Origin.builder().countryCode("GB").requiresRegionCode("no").internalReference("AMEND-EDIT").build())
                .fulfilments(List.of(new Document("obligationId", "xyz")))
                .build();

            givenStored(aggregateIn(ref, AMEND).build());
            givenSaveReturnsItsArgument();

            NotificationAggregate result = notificationService.replace(ref, dto, "trace", null, ORG_ID);

            assertThat(result.getStatus()).isEqualTo(AMEND);
            assertThat(result.getNotification().getOrigin().getInternalReference()).isEqualTo("AMEND-EDIT");
            assertThat(result.getFulfilments()).hasSize(1);
        }

        @Test
        void replace_shouldThrowBadRequest_whenSubmitted() {
            String ref = "GBN-AG-26-REP003";
            givenStored(aggregateIn(ref, SUBMITTED).build());
            NotificationDto dto = NotificationDto.builder().referenceNumber(ref).build();

            assertThatThrownBy(() -> notificationService.replace(ref, dto, "trace", null, ORG_ID))
                .isInstanceOf(BadRequestException.class)
                .hasMessageContaining("SUBMITTED");
            verify(notificationRepository, never()).save(any());
        }

        @Test
        void replace_shouldThrowBadRequest_whenDeleted() {
            String ref = "GBN-AG-26-REP004";
            givenStored(aggregateIn(ref, DELETED).build());
            NotificationDto dto = NotificationDto.builder().referenceNumber(ref).build();

            assertThatThrownBy(() -> notificationService.replace(ref, dto, "trace", null, ORG_ID))
                .isInstanceOf(BadRequestException.class)
                .hasMessageContaining("DELETED");
            verify(notificationRepository, never()).save(any());
        }

        @Test
        void replace_shouldThrowNotFound_whenReferenceUnknown() {
            when(notificationRepository.findByReferenceNumberAndOrganisationId("GBN-AG-26-ABSENT", ORG_ID))
                .thenReturn(Optional.empty());
            NotificationDto dto = NotificationDto.builder().build();

            assertThatThrownBy(
                () -> notificationService.replace("GBN-AG-26-ABSENT", dto, "trace", null, ORG_ID))
                .isInstanceOf(NotFoundException.class);
            verify(notificationRepository, never()).save(any());
        }

        @Test
        void replace_shouldThrowBadRequest_whenConcurrencyTokenIsNull() {
            String ref = "GBN-AG-26-NULLVR";
            NotificationAggregate existing = NotificationAggregate.builder()
                .id("db-id-nv")
                .referenceNumber(ref)
                .status(DRAFT)
                .notification(Notification.builder().build())
                .concurrencyToken(3L)
                .build();
            when(notificationRepository.findByReferenceNumberAndOrganisationId(ref, ORG_ID))
                .thenReturn(Optional.of(existing));

            NotificationDto dto = NotificationDto.builder()
                .referenceNumber(ref)
                .origin(Origin.builder().countryCode("GB").requiresRegionCode("no").internalReference("REF").build())
                .build();

            assertThatThrownBy(() -> notificationService.replace(ref, dto, "trace", null, ORG_ID))
                .isInstanceOf(BadRequestException.class)
                .hasMessageContaining("concurrencyToken");

            verify(notificationRepository, never()).save(any());
        }

        @Test
        void amend_shouldSnapshotFulfilmentsIntoPreAmendFulfilments() {
            String ref = "GBN-AG-26-AMD001";
            List<Document> fulfilments = new ArrayList<>(
                List.of(new Document("obligationId", "abc")));
            NotificationAggregate notificationAggregate = NotificationAggregate.builder()
                .id("db-id-a")
                .referenceNumber(ref)
                .status(SUBMITTED)
                .notification(Notification.builder()
                    .origin(Origin.builder().countryCode("GB").requiresRegionCode("no").internalReference("REF").build())
                    .build())
                .fulfilments(fulfilments)
                .build();

            givenStored(notificationAggregate);
            givenSaveReturnsItsArgument();

            NotificationAggregate result = notificationService.amendNotification(ref, "trace", null, ORG_ID);

            assertThat(result.getStatus()).isEqualTo(AMEND);
            assertThat(result.getPreAmendFulfilments()).isEqualTo(fulfilments);
            fulfilments.add(new Document("obligationId", "post-snapshot"));
            assertThat(result.getPreAmendFulfilments()).hasSize(1);
        }

        @Test
        void amend_shouldKeepPreAmendSnapshotUnchanged_whenLiveNotificationIsEdited() {
            String ref = "GBN-AG-26-AMD002";
            NotificationAggregate notificationAggregate = NotificationAggregate.builder()
                .id("db-id-b")
                .referenceNumber(ref)
                .status(SUBMITTED)
                .notification(Notification.builder()
                    .origin(Origin.builder().countryCode("GB").requiresRegionCode("no").internalReference("LIVE-REF").build())
                    .commodities(List.of(Commodity.builder().name("Cattle").build()))
                    .reasonForImport("PERMANENT")
                    .cphNumber("12/345/6789")
                    .build())
                .fulfilments(List.of(new Document("obligationId", "amd-snapshot")))
                .build();

            givenStored(notificationAggregate);
            givenSaveReturnsItsArgument();

            NotificationAggregate result = notificationService.amendNotification(ref, "trace", null, ORG_ID);

            assertThat(result.getPreAmendNotification()).isNotNull();
            assertThat(result.getPreAmendNotification().getOrigin().getInternalReference())
                .isEqualTo("LIVE-REF");
            assertThat(result.getPreAmendNotification().getCommodities().getFirst().getName())
                .isEqualTo("Cattle");

            result.getNotification().getOrigin().setInternalReference("EDITED");
            result.getNotification().getCommodities().getFirst().setName("MutatedCattle");
            result.getNotification().setReasonForImport("CHANGED");
            result.getNotification().setCphNumber("99/999/9999");

            assertThat(result.getPreAmendNotification().getOrigin().getInternalReference())
                .isEqualTo("LIVE-REF");
            assertThat(result.getPreAmendNotification().getCommodities().getFirst().getName())
                .isEqualTo("Cattle");
            assertThat(result.getPreAmendNotification().getReasonForImport())
                .isEqualTo("PERMANENT");
            assertThat(result.getPreAmendNotification().getCphNumber())
                .isEqualTo("12/345/6789");
        }

        @Test
        void cancelAmend_shouldRestoreFulfilmentsAndPreserveOriginalSubmittedAt() {
            String ref = "GBN-AG-26-CAN001";
            Instant originalSubmittedAt = Instant.parse("2026-04-15T10:00:00Z");
            List<Document> preAmendFulfilments = List.of(new Document("obligationId", "prior"));
            Notification preAmendSnapshot = Notification.builder()
                .origin(Origin.builder().countryCode("GB").requiresRegionCode("no").internalReference("ORIGINAL").build())
                .build();
            NotificationAggregate notificationAggregate = NotificationAggregate.builder()
                .id("db-id-c")
                .referenceNumber(ref)
                .status(AMEND)
                .notification(Notification.builder()
                    .origin(Origin.builder().countryCode("FR").requiresRegionCode("yes").internalReference("EDITED").build())
                    .build())
                .preAmendNotification(preAmendSnapshot)
                .preAmendFulfilments(new ArrayList<>(preAmendFulfilments))
                .fulfilments(List.of(new Document("obligationId", "in-flight-edit")))
                .submittedAt(originalSubmittedAt)
                .build();

            when(notificationRepository.findByReferenceNumberAndOrganisationId(ref, ORG_ID))
                .thenReturn(Optional.of(notificationAggregate));
            when(notificationRepository.save(any(NotificationAggregate.class)))
                .thenAnswer(inv -> inv.getArgument(0));

            NotificationAggregate result = notificationService.cancelAmendNotification(ref, "trace", null, ORG_ID);

            assertThat(result.getStatus()).isEqualTo(SUBMITTED);
            assertThat(result.getPreAmendNotification()).isNull();
            assertThat(result.getPreAmendFulfilments()).isNull();
            assertThat(result.getFulfilments()).isEqualTo(preAmendFulfilments);
            assertThat(result.getSubmittedAt()).isEqualTo(originalSubmittedAt);
            assertThat(result.getNotification().getOrigin().getInternalReference()).isEqualTo("ORIGINAL");
        }

        @Test
        void deepCopyFulfilments_shouldProduceIndependentCopy_underNestedMutation() {
            Document nestedRecord = new Document("fulfilmentId", "line0").append("value", "5");
            Document outer = new Document("obligationId", "packages")
                .append("records", new ArrayList<>(List.of(nestedRecord)));
            List<Document> source = new ArrayList<>(List.of(outer));

            List<Document> copy = NotificationService.deepCopyFulfilments(source);

            source.get(0).put("obligationId", "mutated");
            source.get(0).getList("records", Document.class).add(new Document("fulfilmentId", "line1"));
            source.get(0).getList("records", Document.class).get(0).put("value", "999");

            assertThat(copy).isNotSameAs(source);
            Document copiedOuter = copy.get(0);
            assertThat(copiedOuter).isNotSameAs(outer);
            assertThat(copiedOuter.getString("obligationId")).isEqualTo("packages");
            assertThat(copiedOuter.getList("records", Document.class)).hasSize(1);
            assertThat(copiedOuter.getList("records", Document.class).get(0).getString("value")).isEqualTo("5");
        }

        @Test
        void submit_shouldClearPreAmendSnapshots_andKeepAmendedFulfilments_whenSubmittingFromAmend() {
            String ref = "GBN-AG-26-SBM001";
            Notification preAmendSnapshot = Notification.builder()
                .origin(Origin.builder().countryCode("GB").requiresRegionCode("no").internalReference("PRIOR").build())
                .build();
            NotificationAggregate notificationAggregate = NotificationAggregate.builder()
                .id("db-id-s")
                .referenceNumber(ref)
                .status(AMEND)
                .notification(Notification.builder()
                    .origin(Origin.builder().countryCode("FR").requiresRegionCode("yes").internalReference("AMENDED").build())
                    .build())
                .preAmendNotification(preAmendSnapshot)
                .preAmendFulfilments(new ArrayList<>(
                    List.of(new Document("obligationId", "prior"))))
                .fulfilments(List.of(new Document("obligationId", "current")))
                .build();

            when(notificationRepository.findByReferenceNumberAndOrganisationId(ref, ORG_ID))
                .thenReturn(Optional.of(notificationAggregate));
            when(notificationRepository.save(any(NotificationAggregate.class)))
                .thenAnswer(inv -> inv.getArgument(0));

            NotificationAggregate result = notificationService.submitNotification(ref, SUBMIT_TOKEN, "trace", null, ORG_ID);

            assertThat(result.getStatus()).isEqualTo(SUBMITTED);
            assertThat(result.getSubmittedAt()).isNotNull();
            assertThat(result.getPreAmendNotification()).isNull();
            assertThat(result.getPreAmendFulfilments()).isNull();
            assertThat(result.getFulfilments()).extracting("obligationId").containsExactly("current");
        }

        @Test
        void copy_shouldCarryFulfilmentsAcross() {
            String sourceRef = "GBN-AG-26-CPY001";
            String newRef = "GBN-AG-26-CPY002";
            List<Document> sourceFulfilments = new ArrayList<>(
                List.of(new Document("obligationId", "source")));
            NotificationAggregate source = NotificationAggregate.builder()
                .referenceNumber(sourceRef)
                .status(SUBMITTED)
                .concurrencyToken(0L)
                .notification(Notification.builder()
                    .origin(Origin.builder().countryCode("GB").requiresRegionCode("no").internalReference("SOURCE-REF").build())
                    .build())
                .fulfilments(sourceFulfilments)
                .build();

            when(notificationRepository.findByReferenceNumberAndOrganisationId(sourceRef, ORG_ID))
                .thenReturn(Optional.of(source));
            when(referenceNumberGenerator.generate()).thenReturn(newRef);
            ArgumentCaptor<NotificationAggregate> captor = ArgumentCaptor.forClass(NotificationAggregate.class);
            when(notificationRepository.save(captor.capture()))
                .thenAnswer(inv -> inv.getArgument(0));

            notificationService.copyNotification(sourceRef, 0L, "trace", null, ORG_ID);

            NotificationAggregate saved = captor.getValue();
            assertThat(saved.getReferenceNumber()).isEqualTo(newRef);
            assertThat(saved.getFulfilments()).isEqualTo(sourceFulfilments);
            sourceFulfilments.add(new Document("obligationId", "post-copy"));
            assertThat(saved.getFulfilments()).hasSize(1);
        }
    }

    @Nested
    class SubmittedAt {

        @Test
        void submittedAt_shouldBeStamped_onFirstSubmission() {
            String ref = "GBN-AG-26-SBMT02";
            givenStoredNotificationAwaitingSave(ref, DRAFT, null);

            NotificationAggregate result = notificationService.submitNotification(ref, SUBMIT_TOKEN, "trace", null, ORG_ID);

            assertThat(result.getSubmittedAt()).isNotNull();
        }

        @Test
        void submittedAt_shouldStayAtTheEarlierSubmission_whenAmendmentIsRequested() {
            String ref = "GBN-AG-26-SBMT03";
            Instant earlierSubmission = Instant.parse("2026-01-01T09:00:00Z");
            givenStoredNotificationAwaitingSave(ref, SUBMITTED, earlierSubmission);

            NotificationAggregate result = notificationService.amendNotification(ref, "trace", null, ORG_ID);

            assertThat(result.getSubmittedAt()).isEqualTo(earlierSubmission);
        }

        @Test
        void submittedAt_shouldMoveOnFromTheEarlierSubmission_whenResubmittedFromAmend() {
            String ref = "GBN-AG-26-SBMT04";
            Instant earlierSubmission = Instant.parse("2026-01-01T09:00:00Z");
            givenStoredNotificationAwaitingSave(ref, AMEND, earlierSubmission);

            NotificationAggregate result = notificationService.submitNotification(ref, SUBMIT_TOKEN, "trace", null, ORG_ID);

            assertThat(result.getSubmittedAt()).isAfter(earlierSubmission);
        }

        private void givenStoredNotificationAwaitingSave(
            String ref, NotificationStatus status, Instant submittedAt) {
            NotificationAggregate stored = NotificationAggregate.builder()
                .referenceNumber(ref)
                .status(status)
                .notification(Notification.builder().build())
                .fulfilments(List.of(new Document("obligationId", "stored")))
                .submittedAt(submittedAt)
                .build();
            when(notificationRepository.findByReferenceNumberAndOrganisationId(ref, ORG_ID)).thenReturn(Optional.of(stored));
            when(notificationRepository.save(any(NotificationAggregate.class)))
                .thenAnswer(inv -> inv.getArgument(0));
        }
    }

    @Nested
    class SoftDeleteNotification {

        @Test
        void softDelete_shouldBeIdempotent_onAlreadyDeleted() {
            String ref = "GBN-AG-26-DEL001";
            NotificationAggregate alreadyDeleted = NotificationAggregate.builder()
                .referenceNumber(ref)
                .status(DELETED)
                .notification(Notification.builder().build())
                .build();

            when(notificationRepository.findByReferenceNumberAndOrganisationId(ref, ORG_ID))
                .thenReturn(Optional.of(alreadyDeleted));

            NotificationAggregate result = notificationService.softDeleteNotification(ref, "trace", null, ORG_ID);

            assertThat(result).isSameAs(alreadyDeleted);
            assertThat(result.getStatus()).isEqualTo(DELETED);
            verify(notificationRepository, never()).save(any());
        }

        @Test
        void softDeleteNotification_shouldSetStatusToDeletedAndSave_whenDraft() {
            assertSoftDeleteMarksDeletedAndSaves("GBN-AG-26-ABC123", DRAFT);
        }

        @Test
        void softDeleteNotification_shouldSetStatusToDeletedAndSave_whenSubmitted() {
            assertSoftDeleteMarksDeletedAndSaves("GBN-AG-26-ABC456", SUBMITTED);
        }

        @Test
        void softDeleteNotification_shouldSetStatusToDeletedAndSave_whenAmend() {
            String referenceNumber = "GBN-AG-26-ABCAMD";
            NotificationAggregate notificationAggregate = NotificationAggregate.builder()
                .id("notif-id-amend-del")
                .referenceNumber(referenceNumber)
                .status(AMEND)
                .notification(Notification.builder().build())
                .build();

            when(notificationRepository.findByReferenceNumberAndOrganisationId(referenceNumber, ORG_ID))
                .thenReturn(Optional.of(notificationAggregate));
            when(notificationRepository.save(any(NotificationAggregate.class)))
                .thenAnswer(inv -> inv.getArgument(0));

            NotificationAggregate result = notificationService.softDeleteNotification(referenceNumber, "trace", null, ORG_ID);

            assertThat(result.getStatus()).isEqualTo(NotificationStatus.DELETED);
            assertThat(result.getUpdated()).isNotNull();
            verify(notificationRepository).save(notificationAggregate);
        }

        @Test
        void softDeleteNotification_shouldEmitNotificationDeleted_whenDraft() {
            assertSoftDeleteEmits(aggregateIn("GBN-AG-26-DEL-DRAFT", DRAFT).id("notif-id-del-draft").build(),
                OutboxEventType.NOTIFICATION_DELETED);
        }

        @Test
        void softDeleteNotification_shouldEmitNotificationSubmissionDeleted_whenSubmitted() {
            assertSoftDeleteEmits(aggregateIn("GBN-AG-26-DEL-SUB", SUBMITTED).id("notif-id-del-sub").build(),
                OutboxEventType.NOTIFICATION_SUBMISSION_DELETED);
        }

        @Test
        void softDeleteNotification_shouldEmitNotificationSubmissionDeleted_whenAmend() {
            assertSoftDeleteEmits(aggregateIn("GBN-AG-26-DEL-AMD", AMEND).id("notif-id-del-amd").build(),
                OutboxEventType.NOTIFICATION_SUBMISSION_DELETED);
        }

        @Test
        void softDeleteNotification_shouldThrowNotFoundException_whenReferenceNumberUnknown() {
            String referenceNumber = "GBN-AG-26-ABSENT";
            when(notificationRepository.findByReferenceNumberAndOrganisationId(referenceNumber, ORG_ID))
                .thenReturn(Optional.empty());

            assertThatThrownBy(() -> notificationService.softDeleteNotification(referenceNumber, "trace", null, ORG_ID))
                .isInstanceOf(NotFoundException.class)
                .hasMessageContaining(referenceNumber);

            verify(notificationRepository, never()).save(any());
        }
    }

    @Nested
    class StatusChangeLog {

        private static final String REFERENCE = "GBN-AG-26-LOG001";

        private NotificationAggregate repositoryHoldsAndEchoesSaves(NotificationStatus status) {
            NotificationAggregate stored = NotificationAggregate.builder()
                .referenceNumber(REFERENCE)
                .status(status)
                .notification(Notification.builder().build())
                .fulfilments(new ArrayList<>())
                .build();
            when(notificationRepository.findByReferenceNumberAndOrganisationId(REFERENCE, ORG_ID)).thenReturn(Optional.of(stored));
            lenient().when(notificationRepository.save(any(NotificationAggregate.class)))
                .thenAnswer(inv -> inv.getArgument(0));
            return stored;
        }

        private static LoggedLine referenceLine(String message) {
            return new LoggedLine(Level.INFO, message, Map.of("event.reference", REFERENCE));
        }

        private static LoggedLine savedLine(String category) {
            return new LoggedLine(
                Level.INFO,
                "NotificationAggregate saved",
                Map.of("event.reference", REFERENCE, "tenant.message", "category " + category));
        }

        private static LoggedLine statusChanged(String fromAndToStatus) {
            return new LoggedLine(
                Level.INFO,
                "Notification status changed",
                Map.of("event.reference", REFERENCE, "tenant.message", fromAndToStatus));
        }

        @Test
        void softDeleteNotification_shouldLogTheReferenceAndNothingChanged_whenAlreadyDeleted() {
            repositoryHoldsAndEchoesSaves(DELETED);

            List<LoggedLine> lines = loggedLinesOf(loggedBy(NotificationService.class,
                () -> notificationService.softDeleteNotification(REFERENCE, "trace", null, ORG_ID)));

            assertThat(lines).containsExactly(
                referenceLine("Notification is already DELETED, nothing changed"));
        }

        @Test
        void softDeleteNotification_shouldLogTheStatusChange() {
            repositoryHoldsAndEchoesSaves(DRAFT);

            List<LoggedLine> lines = loggedLinesOf(loggedBy(NotificationService.class,
                () -> notificationService.softDeleteNotification(REFERENCE, "trace", null, ORG_ID)));

            assertThat(lines).containsExactly(statusChanged("fromStatus DRAFT, toStatus DELETED"));
        }

        @Test
        void submitNotification_shouldLogTheStatusChange() {
            repositoryHoldsAndEchoesSaves(AMEND);

            List<LoggedLine> lines = loggedLinesOf(loggedBy(NotificationService.class,
                () -> notificationService.submitNotification(REFERENCE, SUBMIT_TOKEN, "trace", null, ORG_ID)));

            assertThat(lines).containsExactly(statusChanged("fromStatus AMEND, toStatus SUBMITTED"));
        }

        @Test
        void amendNotification_shouldLogTheStatusChange() {
            repositoryHoldsAndEchoesSaves(SUBMITTED);

            List<LoggedLine> lines = loggedLinesOf(loggedBy(NotificationService.class,
                () -> notificationService.amendNotification(REFERENCE, "trace", null, ORG_ID)));

            assertThat(lines).containsExactly(statusChanged("fromStatus SUBMITTED, toStatus AMEND"));
        }

        @Test
        void cancelAmendNotification_shouldLogTheStatusChange() {
            repositoryHoldsAndEchoesSaves(AMEND).setPreAmendNotification(Notification.builder().build());

            List<LoggedLine> lines = loggedLinesOf(loggedBy(NotificationService.class,
                () -> notificationService.cancelAmendNotification(REFERENCE, "trace", null, ORG_ID)));

            assertThat(lines).containsExactly(statusChanged("fromStatus AMEND, toStatus SUBMITTED"));
        }

        @Test
        void replace_shouldLogOnlyTheUpdate_whenTheStatusStaysTheSame() {
            repositoryHoldsAndEchoesSaves(DRAFT);

            List<LoggedLine> lines = loggedLinesOf(loggedBy(NotificationService.class,
                () -> notificationService.replace(REFERENCE,
                    NotificationDto.builder().concurrencyToken(SUBMIT_TOKEN).build(), "trace", null, ORG_ID)));

            assertThat(lines).containsExactly(referenceLine("Updating notification"));
        }

        @Test
        void saveNotification_shouldLogTheSkippedCreatedEventThenTheSavedReferenceAndCategory_whenCreatingAGerminalNotification() {
            when(referenceNumberGenerator.generate()).thenReturn(REFERENCE);
            when(notificationRepository.save(any(NotificationAggregate.class)))
                .thenAnswer(inv -> inv.getArgument(0));
            NotificationDto germinal = NotificationDto.builder()
                .category(NotificationCategory.GERMINAL_PRODUCTS).build();

            List<LoggedLine> lines = loggedLinesOf(loggedBy(NotificationService.class,
                () -> notificationService.saveNotification(germinal, "trace", null, ORG_ID)));

            assertThat(lines).containsExactly(
                new LoggedLine(
                    Level.INFO,
                    "Notification category writes no outbox event",
                    Map.of(
                        "event.reference", REFERENCE,
                        "tenant.message", "category germinal-products, eventType NOTIFICATION_CREATED")),
                savedLine("germinal-products"));
        }

        @Test
        void saveNotification_shouldLogLiveAnimals_whenTheRecordHasNoCategory() {
            when(referenceNumberGenerator.generate()).thenReturn(REFERENCE);
            when(notificationRepository.save(any(NotificationAggregate.class)))
                .thenAnswer(inv -> inv.getArgument(0));

            List<LoggedLine> lines = loggedLinesOf(loggedBy(NotificationService.class,
                () -> notificationService.saveNotification(NotificationDto.builder().build(), "trace", null, ORG_ID)));

            assertThat(lines).containsExactly(savedLine("live-animals"));
        }
    }

    @Nested
    class GerminalProductsNotificationWritesNoOutboxEvent {

        private static final String SKIP_MESSAGE = "Notification category writes no outbox event";

        private final Actor trader = Actor.builder().organisationId(ORG_ID).build();

        @BeforeEach
        void repositoryEchoesSaves() {
            lenient().when(notificationRepository.save(any(NotificationAggregate.class)))
                .thenAnswer(inv -> inv.getArgument(0));
        }

        private List<LoggedLine> skipLinesLoggedDuring(ThrowingRunnable action) {
            return loggedLinesOf(loggedBy(NotificationService.class, action)).stream()
                .filter(line -> SKIP_MESSAGE.equals(line.message()))
                .toList();
        }

        private LoggedLine skipLine(String referenceNumber, OutboxEventType eventType) {
            return new LoggedLine(
                Level.INFO,
                SKIP_MESSAGE,
                Map.of(
                    "event.reference", referenceNumber,
                    "tenant.message", "category germinal-products, eventType " + eventType.name()));
        }

        private NotificationAggregate storedGerminal(String referenceNumber, NotificationStatus status) {
            NotificationAggregate stored = aggregateIn(referenceNumber, status)
                .category(NotificationCategory.GERMINAL_PRODUCTS)
                .concurrencyToken(SUBMIT_TOKEN)
                .notification(Notification.builder().commodities(NotificationTestData.germinalCommodities()).build())
                .fulfilments(List.of(fulfilment("germinal")))
                .build();
            givenStored(stored);
            return stored;
        }

        @Test
        void saveNotification_shouldStoreTheDraftAndLogOneSkippedCreatedEvent_whenCreatingAGerminalNotification() {
            when(referenceNumberGenerator.generate()).thenReturn("GBN-AG-26-GEV001");
            NotificationDto germinalDto = NotificationDto.builder()
                .category(NotificationCategory.GERMINAL_PRODUCTS)
                .commodities(NotificationTestData.germinalCommodities())
                .build();
            AtomicReference<NotificationAggregate> created = new AtomicReference<>();

            List<LoggedLine> skipLines = skipLinesLoggedDuring(
                () -> created.set(notificationService.saveNotification(germinalDto, "trace", trader, ORG_ID)));

            assertThat(created.get())
                .extracting(NotificationAggregate::getStatus, NotificationAggregate::getCategory)
                .containsExactly(DRAFT, NotificationCategory.GERMINAL_PRODUCTS);
            assertThat(skipLines)
                .containsExactly(skipLine("GBN-AG-26-GEV001", OutboxEventType.NOTIFICATION_CREATED));
            verifyNoOutboxEventSaved();
        }

        @Test
        void saveNotification_shouldStoreTheEditAndLogOneSkippedEditedEvent_whenSavingAGerminalDraft() {
            storedGerminal("GBN-AG-26-GEV002", DRAFT);
            NotificationDto dto = NotificationDto.builder()
                .referenceNumber("GBN-AG-26-GEV002").concurrencyToken(SUBMIT_TOKEN).build();

            AtomicReference<NotificationAggregate> saved = new AtomicReference<>();

            List<LoggedLine> skipLines = skipLinesLoggedDuring(
                () -> saved.set(notificationService.saveNotification(dto, "trace", trader, ORG_ID)));

            assertThat(saved.get())
                .extracting(NotificationAggregate::getStatus, NotificationAggregate::getCategory)
                .containsExactly(DRAFT, NotificationCategory.GERMINAL_PRODUCTS);
            assertThat(skipLines)
                .containsExactly(skipLine("GBN-AG-26-GEV002", OutboxEventType.NOTIFICATION_EDITED));
            verify(notificationRepository).save(any(NotificationAggregate.class));
            verifyNoOutboxEventSaved();
        }

        @Test
        void submitNotification_shouldStoreSubmittedAndLogOneSkippedSubmittedEvent_whenSubmittingAGerminalNotification() {
            storedGerminal("GBN-AG-26-GEV003", DRAFT);
            AtomicReference<NotificationAggregate> submitted = new AtomicReference<>();

            List<LoggedLine> skipLines = skipLinesLoggedDuring(() -> submitted.set(
                notificationService.submitNotification("GBN-AG-26-GEV003", SUBMIT_TOKEN, "trace", trader, ORG_ID)));

            assertThat(submitted.get().getStatus()).isEqualTo(SUBMITTED);
            assertThat(skipLines)
                .containsExactly(skipLine("GBN-AG-26-GEV003", OutboxEventType.NOTIFICATION_SUBMITTED));
            verifyNoOutboxEventSaved();
        }

        @Test
        void amendNotification_shouldStoreAmendAndLogOneSkippedAmendmentRequestedEvent_whenAmendingAGerminalNotification() {
            storedGerminal("GBN-AG-26-GEV004", SUBMITTED);
            AtomicReference<NotificationAggregate> amended = new AtomicReference<>();

            List<LoggedLine> skipLines = skipLinesLoggedDuring(() -> amended.set(
                notificationService.amendNotification("GBN-AG-26-GEV004", "trace", trader, ORG_ID)));

            assertThat(amended.get().getStatus()).isEqualTo(AMEND);
            assertThat(skipLines)
                .containsExactly(skipLine("GBN-AG-26-GEV004", OutboxEventType.NOTIFICATION_AMENDMENT_REQUESTED));
            verifyNoOutboxEventSaved();
        }

        @Test
        void cancelAmendNotification_shouldStoreSubmittedAndLogOneSkippedAmendmentCancelledEvent_whenCancellingAGerminalAmendment() {
            storedGerminal("GBN-AG-26-GEV005", SUBMITTED);
            notificationService.amendNotification("GBN-AG-26-GEV005", "trace", trader, ORG_ID);
            AtomicReference<NotificationAggregate> cancelled = new AtomicReference<>();

            List<LoggedLine> skipLines = skipLinesLoggedDuring(() -> cancelled.set(
                notificationService.cancelAmendNotification("GBN-AG-26-GEV005", "trace", trader, ORG_ID)));

            assertThat(cancelled.get().getStatus()).isEqualTo(SUBMITTED);
            assertThat(skipLines)
                .containsExactly(skipLine("GBN-AG-26-GEV005", OutboxEventType.NOTIFICATION_AMENDMENT_CANCELLED));
            verifyNoOutboxEventSaved();
        }

        @Test
        void copyNotification_shouldStoreAGerminalCopyAndLogOneSkippedCreatedEvent_whenCopyingAGerminalNotification() {
            storedGerminal("GBN-AG-26-GEV006", SUBMITTED).setConcurrencyToken(0L);
            when(referenceNumberGenerator.generate()).thenReturn("GBN-AG-26-GEV007");
            AtomicReference<NotificationAggregate> copy = new AtomicReference<>();

            List<LoggedLine> skipLines = skipLinesLoggedDuring(() -> copy.set(
                notificationService.copyNotification("GBN-AG-26-GEV006", 0L, "trace", trader, ORG_ID)));

            assertThat(copy.get())
                .extracting(NotificationAggregate::getStatus, NotificationAggregate::getCategory)
                .containsExactly(DRAFT, NotificationCategory.GERMINAL_PRODUCTS);
            assertThat(skipLines)
                .containsExactly(skipLine("GBN-AG-26-GEV007", OutboxEventType.NOTIFICATION_CREATED));
            verifyNoOutboxEventSaved();
        }

        @Test
        void softDeleteNotification_shouldStoreDeletedAndLogTheSkippedDeletionEvent_whenDeletingAGerminalDraftAndASubmittedOne() {
            storedGerminal("GBN-AG-26-GEV008", DRAFT);
            storedGerminal("GBN-AG-26-GEV009", SUBMITTED);

            AtomicReference<NotificationAggregate> deletedDraft = new AtomicReference<>();
            AtomicReference<NotificationAggregate> deletedSubmitted = new AtomicReference<>();

            List<LoggedLine> skipLines = skipLinesLoggedDuring(() -> {
                deletedDraft.set(
                    notificationService.softDeleteNotification("GBN-AG-26-GEV008", "trace", trader, ORG_ID));
                deletedSubmitted.set(
                    notificationService.softDeleteNotification("GBN-AG-26-GEV009", "trace", trader, ORG_ID));
            });

            assertThat(deletedDraft.get().getStatus()).isEqualTo(DELETED);
            assertThat(deletedSubmitted.get().getStatus()).isEqualTo(DELETED);
            assertThat(skipLines).containsExactly(
                skipLine("GBN-AG-26-GEV008", OutboxEventType.NOTIFICATION_DELETED),
                skipLine("GBN-AG-26-GEV009", OutboxEventType.NOTIFICATION_SUBMISSION_DELETED));
            verifyNoOutboxEventSaved();
        }
    }

    @Nested
    class TraderAccessLog {

        private static final String REFERENCE = "GBN-AG-26-DENY01";

        private void givenTheNotificationBelongsToAnotherOrganisation() {
            when(notificationRepository.findByReferenceNumberAndOrganisationId(REFERENCE, ORG_ID))
                .thenReturn(Optional.empty());
            when(notificationRepository.existsByReferenceNumber(REFERENCE)).thenReturn(true);
        }

        private void givenTheNotificationReferenceIsUnknown() {
            when(notificationRepository.findByReferenceNumberAndOrganisationId(REFERENCE, ORG_ID))
                .thenReturn(Optional.empty());
            when(notificationRepository.existsByReferenceNumber(REFERENCE)).thenReturn(false);
        }

        private void givenTheFulfilmentsBelongToAnotherOrganisation() {
            when(notificationRepository.findFulfilmentFieldsByReferenceNumberAndOrganisationId(REFERENCE, ORG_ID))
                .thenReturn(Optional.empty());
            when(notificationRepository.existsByReferenceNumber(REFERENCE)).thenReturn(true);
        }

        private void givenTheFulfilmentsReferenceIsUnknown() {
            when(notificationRepository.findFulfilmentFieldsByReferenceNumberAndOrganisationId(REFERENCE, ORG_ID))
                .thenReturn(Optional.empty());
            when(notificationRepository.existsByReferenceNumber(REFERENCE)).thenReturn(false);
        }

        private void assertOnlyAccessDeniedLogged(ThrowingRunnable action) {
            assertOneLineWithFields(
                loggedBy(NotificationService.class, action),
                Level.WARN,
                "Trader notification access denied",
                Map.of(
                    "event.reference", REFERENCE,
                    "event.reason", "notification-belongs-to-another-organisation"));
        }

        private void assertOnlyNotFoundLogged(ThrowingRunnable action) {
            assertOneLineWithFields(
                loggedBy(NotificationService.class, action),
                Level.WARN,
                "Trader notification not found",
                Map.of(
                    "event.reference", REFERENCE,
                    "event.reason", "notification-not-found"));
        }

        @Test
        void findFulfilmentsView_shouldLogTheRefusal_whenReferenceBelongsToAnotherOrganisation() {
            givenTheFulfilmentsBelongToAnotherOrganisation();

            assertOnlyAccessDeniedLogged(() -> assertThatThrownBy(
                () -> notificationService.findFulfilmentsView(REFERENCE, ORG_ID))
                .isInstanceOf(ForbiddenException.class));
        }

        @Test
        void findFulfilmentsView_shouldLogTheReference_whenReferenceNumberUnknown() {
            givenTheFulfilmentsReferenceIsUnknown();

            assertOnlyNotFoundLogged(() -> assertThatThrownBy(
                () -> notificationService.findFulfilmentsView(REFERENCE, ORG_ID))
                .isInstanceOf(NotFoundException.class));
        }

        @Test
        void requireTraderAccess_shouldLogTheRefusal_whenReferenceBelongsToAnotherOrganisation() {
            givenTheNotificationBelongsToAnotherOrganisation();

            assertOnlyAccessDeniedLogged(() -> assertThatThrownBy(
                () -> notificationService.requireTraderAccess(REFERENCE, ORG_ID))
                .isInstanceOf(NotFoundException.class));
        }

        @Test
        void submitNotification_shouldLogTheRefusal_whenReferenceBelongsToAnotherOrganisation() {
            givenTheNotificationBelongsToAnotherOrganisation();

            assertOnlyAccessDeniedLogged(() -> assertThatThrownBy(
                () -> notificationService.submitNotification(REFERENCE, SUBMIT_TOKEN, "trace", null, ORG_ID))
                .isInstanceOf(NotFoundException.class));
        }

        @Test
        void requireTraderAccess_shouldLogTheReference_whenReferenceNumberUnknown() {
            givenTheNotificationReferenceIsUnknown();

            assertOnlyNotFoundLogged(() -> assertThatThrownBy(
                () -> notificationService.requireTraderAccess(REFERENCE, ORG_ID))
                .isInstanceOf(NotFoundException.class));
        }

        @Test
        void submitNotification_shouldLogTheReference_whenReferenceNumberUnknown() {
            givenTheNotificationReferenceIsUnknown();

            assertOnlyNotFoundLogged(() -> assertThatThrownBy(
                () -> notificationService.submitNotification(REFERENCE, SUBMIT_TOKEN, "trace", null, ORG_ID))
                .isInstanceOf(NotFoundException.class));
        }
    }

    private static NotificationViewBuilder notificationView() {
        return new NotificationViewBuilder();
    }

    private static final class NotificationViewBuilder {
        private String referenceNumber;
        private NotificationStatus status;
        private Origin origin;

        NotificationViewBuilder referenceNumber(String referenceNumber) { this.referenceNumber = referenceNumber; return this; }
        NotificationViewBuilder status(NotificationStatus status) { this.status = status; return this; }
        NotificationViewBuilder origin(Origin origin) { this.origin = origin; return this; }

        NotificationView build() {
            return new NotificationViewData(
                referenceNumber, 0L, status, null,
                origin, null, null, null, null);
        }
    }
}
