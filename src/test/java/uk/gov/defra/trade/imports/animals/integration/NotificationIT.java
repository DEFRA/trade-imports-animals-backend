package uk.gov.defra.trade.imports.animals.integration;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mongodb.client.model.Filters;
import com.mongodb.client.model.Updates;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.bson.Document;
import org.hamcrest.Matchers;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.web.reactive.server.WebTestClient;
import uk.gov.defra.trade.imports.animals.accompanyingdocument.AccompanyingDocument;
import uk.gov.defra.trade.imports.animals.accompanyingdocument.AccompanyingDocumentRepository;
import uk.gov.defra.trade.imports.animals.accompanyingdocument.DocumentType;
import uk.gov.defra.trade.imports.animals.accompanyingdocument.ScanStatus;
import uk.gov.defra.trade.imports.animals.audit.Audit;
import uk.gov.defra.trade.imports.animals.audit.AuditRepository;
import uk.gov.defra.trade.imports.animals.audit.Result;
import uk.gov.defra.trade.imports.animals.notification.AdditionalDetails;
import uk.gov.defra.trade.imports.animals.notification.Commodity;
import uk.gov.defra.trade.imports.animals.notification.Address;
import uk.gov.defra.trade.imports.animals.notification.ConsignmentParty;
import uk.gov.defra.trade.imports.animals.notification.MeansOfTransport;
import uk.gov.defra.trade.imports.animals.notification.Notification;
import uk.gov.defra.trade.imports.animals.notification.NotificationAggregate;
import uk.gov.defra.trade.imports.animals.notification.NotificationCategory;
import uk.gov.defra.trade.imports.animals.notification.NotificationDto;
import uk.gov.defra.trade.imports.animals.notification.SaveNotificationDto;
import uk.gov.defra.trade.imports.animals.notification.NotificationPageResponse;
import uk.gov.defra.trade.imports.animals.notification.NotificationRepository;
import uk.gov.defra.trade.imports.animals.notification.NotificationTestSupport;
import uk.gov.defra.trade.imports.animals.notification.NotificationStatus;
import uk.gov.defra.trade.imports.animals.notification.NotificationView;
import uk.gov.defra.trade.imports.animals.notification.Origin;
import uk.gov.defra.trade.imports.animals.notification.ReferenceNumberGenerator;
import uk.gov.defra.trade.imports.animals.notification.ReferenceNumberPageResponse;
import uk.gov.defra.trade.imports.animals.notification.Species;
import uk.gov.defra.trade.imports.animals.notification.Transport;
import uk.gov.defra.trade.imports.animals.outbox.OutboxEvent;
import uk.gov.defra.trade.imports.animals.outbox.OutboxEventType;
import uk.gov.defra.trade.imports.animals.outbox.OutboxEventRepository;
import uk.gov.defra.trade.imports.animals.outbox.OutboxService;
import uk.gov.defra.trade.imports.animals.filter.TraderOrganisationHeaderFilter;
import uk.gov.defra.trade.imports.animals.utils.NotificationTestData;

class NotificationIT extends IntegrationBase {

    private static final String ADMIN_SECRET_HEADER = "Trade-Imports-Animals-Admin-Secret";
    private static final String VALID_ADMIN_SECRET = "test-admin-secret";
    private static final String REF_FORMAT_REGEX = ReferenceNumberGenerator.REFERENCE_NUMBER_PATTERN;
    private static final String NONEXISTENT_REF = "GBN-AG-00-000000";
    private static final String OTHER_ORG_ID = "9999999";

    @Autowired
    private NotificationRepository notificationRepository;

    @Autowired
    private AuditRepository auditRepository;

    @Autowired
    private AccompanyingDocumentRepository accompanyingDocumentRepository;

    @Autowired
    private OutboxEventRepository outboxEventRepository;

    @Autowired
    private MongoTemplate mongoTemplate;

    @Autowired
    private ObjectMapper objectMapper;

    @BeforeEach
    void setUp() {
        notificationRepository.deleteAll();
        auditRepository.deleteAll();
        accompanyingDocumentRepository.deleteAll();
        outboxEventRepository.deleteAll();
    }

    @Test
    void post_shouldMapAllFieldsToNotificationAndSave() {
        // Given
        Species species = NotificationTestData.species();
        Commodity complement = Commodity.builder()
            .name("Live bovine animals")
            .commodityCode("0102")
            .description("Live cattle")
            .totalNoOfAnimals(10L)
            .totalNoOfPackages(5)
            .species(List.of(species))
            .build();
        Transport transport = Transport.builder()
            .portOfEntry("GBFXT")
            .arrivalDate(LocalDate.parse("2026-04-22"))
            .meansOfTransport(MeansOfTransport.RAILWAY)
            .transportIdentification("Train 4471, wagon 12")
            .transportDocumentReference("CIM-CONSIGNMENT-001")
            .transitedCountries(List.of("FR", "DE"))
            .build();
        NotificationDto notificationDto = NotificationDto.builder()
            .origin(Origin.builder().countryCode("GB").requiresRegionCode("true").internalReference("REF-001").regionOfOriginCode("GB-ENG").build())
            .commodities(List.of(complement))
            .reasonForImport("PERMANENT")
            .additionalDetails(new AdditionalDetails("HUMAN_CONSUMPTION", "true"))
            .cphNumber("22/123/4567")
            .transport(transport)
            .build();

        // When
        NotificationAggregate created = webClient("NoAuth")
            .post()
            .uri(NOTIFICATION_ENDPOINT)
            .bodyValue(SaveNotificationDto.of(notificationDto))
            .exchange()
            .expectStatus().isOk()
            .expectBody(NotificationAggregate.class)
            .returnResult().getResponseBody();

        // Then — verify response
        assertThat(created).isNotNull();
        assertThat(created.getId()).isNotNull();
        assertThat(created.getReferenceNumber()).matches(REF_FORMAT_REGEX);
        assertThat(created.getOrganisationId()).isEqualTo(DEFAULT_TRADER_ORG_ID);
        assertNotificationMappedFields(created);
        assertThat(created.getNotification().getOrigin().getRegionOfOriginCode()).isEqualTo("GB-ENG");

        // Verify persisted — reload via API
        NotificationAggregate persisted = NotificationTestSupport.findByReferenceNumber(mongoTemplate, created.getReferenceNumber())
            .orElseThrow();
        assertThat(persisted.getId()).isEqualTo(created.getId());
        assertNotificationMappedFields(persisted);
        assertThat(persisted.getNotification().getOrigin().getRegionOfOriginCode()).isEqualTo("GB-ENG");
    }

    @Test
    void post_shouldPersistCountrySubdivisionCode() {
        NotificationDto notificationDto = NotificationDto.builder()
            .origin(Origin.builder().countryCode("ES").requiresRegionCode("no").internalReference("REF-CN").countrySubdivisionCode("ES-CN").build())
            .commodities(List.of(Commodity.builder().name("Live animals").build()))
            .build();

        NotificationAggregate created = webClient("NoAuth")
            .post()
            .uri(NOTIFICATION_ENDPOINT)
            .bodyValue(SaveNotificationDto.of(notificationDto))
            .exchange()
            .expectStatus().isOk()
            .expectBody(NotificationAggregate.class)
            .returnResult().getResponseBody();

        assertThat(created).isNotNull();
        assertThat(created.getNotification().getOrigin().getCountryCode()).isEqualTo("ES");
        assertThat(created.getNotification().getOrigin().getCountrySubdivisionCode()).isEqualTo("ES-CN");

        NotificationAggregate persisted = NotificationTestSupport.findByReferenceNumber(mongoTemplate, created.getReferenceNumber())
            .orElseThrow();
        assertThat(persisted.getNotification().getOrigin().getCountrySubdivisionCode()).isEqualTo("ES-CN");
    }

    @Test
    void post_shouldPersistEmptyCommoditiesWhenDraftOmitsThem() {
        NotificationDto notificationDto = NotificationDto.builder()
            .origin(Origin.builder()
                .countryCode("GB")
                .requiresRegionCode("true")
                .internalReference("REF-NOCOMM")
                .build())
            .build();

        NotificationAggregate created = webClient("NoAuth")
            .post()
            .uri(NOTIFICATION_ENDPOINT)
            .bodyValue(SaveNotificationDto.of(notificationDto))
            .exchange()
            .expectStatus().isOk()
            .expectBody(NotificationAggregate.class)
            .returnResult().getResponseBody();

        assertThat(created.getNotification().getCommodities()).isNotNull().isEmpty();

        NotificationAggregate persisted = NotificationTestSupport.findByReferenceNumber(mongoTemplate, created.getReferenceNumber())
            .orElseThrow();
        assertThat(persisted.getNotification().getCommodities()).isNotNull().isEmpty();
    }

    @Test
    void findAll_shouldReturnAllNotifications() {
        // Given - create multiple notifications
        NotificationDto notificationDto1 = createNotificationDto("GB", "Live cattle");
        NotificationDto notificationDto2 = createNotificationDto("IE", "Live sheep");
        NotificationDto notificationDto3 = createNotificationDto("FR", "Live pigs");

        webClient("NoAuth").post().uri(NOTIFICATION_ENDPOINT).bodyValue(SaveNotificationDto.of(notificationDto1)).exchange();
        webClient("NoAuth").post().uri(NOTIFICATION_ENDPOINT).bodyValue(SaveNotificationDto.of(notificationDto2)).exchange();
        webClient("NoAuth").post().uri(NOTIFICATION_ENDPOINT).bodyValue(SaveNotificationDto.of(notificationDto3)).exchange();

        // When — page-size is 2 in integration-test profile, so page 0 has 2 items
        NotificationPageResponse page0 = findAllNotificationsPage(1);
        NotificationPageResponse page1 = findAllNotificationsPage(2);

        // Then
        assertThat(page0.totalElements()).isEqualTo(3);
        assertThat(page0.totalPages()).isEqualTo(2);
        assertThat(page0.content()).hasSize(2);
        assertThat(page1.content()).hasSize(1);
    }

    @Test
    void findAll_shouldReturnEmptyPage_whenNoNotifications() {
        // When
        NotificationPageResponse page = findAllNotificationsPage();

        // Then
        assertThat(page.content()).isEmpty();
        assertThat(page.totalElements()).isZero();
        assertThat(page.totalPages()).isZero();
        assertThat(page.page()).isEqualTo(1);
    }

    @Test
    void findAll_shouldReturnMatchingNotification_whenReferenceNumberProvided() {
        NotificationDto notificationDto1 = createNotificationDto("GB", "Live cattle");
        NotificationDto notificationDto2 = createNotificationDto("IE", "Live sheep");

        String matchingRef = webClient("NoAuth").post().uri(NOTIFICATION_ENDPOINT)
            .bodyValue(SaveNotificationDto.of(notificationDto1)).exchange()
            .expectStatus().isOk()
            .expectBody(NotificationAggregate.class)
            .returnResult().getResponseBody().getReferenceNumber();

        webClient("NoAuth").post().uri(NOTIFICATION_ENDPOINT)
            .bodyValue(SaveNotificationDto.of(notificationDto2)).exchange()
            .expectStatus().isOk();

        NotificationPageResponse page = findAllNotificationsPage(1, null, matchingRef);

        assertThat(page.content()).hasSize(1);
        assertThat(page.content().getFirst().getReferenceNumber()).isEqualTo(matchingRef);
        assertThat(page.totalElements()).isEqualTo(1);
    }

    @Test
    void findAll_shouldReturnEmptyPage_whenReferenceNumberUnknown() {
        webClient("NoAuth").post().uri(NOTIFICATION_ENDPOINT)
            .bodyValue(SaveNotificationDto.of(createNotificationDto("GB", "Live cattle"))).exchange()
            .expectStatus().isOk();

        NotificationPageResponse page =
            findAllNotificationsPage(1, null, "GBN-AG-26-ZZZZZZ");

        assertThat(page.content()).isEmpty();
        assertThat(page.totalElements()).isZero();
    }

    @Test
    void findAll_shouldReturnEmptyPage_whenReferenceNumberIsDeleted() {
        String referenceNumber = createDraftReference();

        webClient("NoAuth")
            .post().uri(NOTIFICATION_ENDPOINT + "/{referenceNumber}/soft-delete", referenceNumber)
            .exchange().expectStatus().isOk();

        NotificationPageResponse page = findAllNotificationsPage(1, null, referenceNumber);

        assertThat(page.content()).isEmpty();
        assertThat(page.totalElements()).isZero();
    }

    @Test
    void findAll_shouldReturnEmptyPage_whenReferenceNumberInvalid() {
        NotificationPageResponse page =
            findAllNotificationsPage(1, null, "invalid-ref");

        assertThat(page.content()).isEmpty();
        assertThat(page.totalElements()).isZero();
    }

    @Test
    void findAll_shouldReturnNotificationsOrderedByArrivalDateDescending() {
        // Given
        webClient("NoAuth")
            .post()
            .uri(NOTIFICATION_ENDPOINT)
            .bodyValue(SaveNotificationDto.of(notificationDtoWithArrivalDate("GB", LocalDate.parse("2026-01-10"))))
            .exchange()
            .expectStatus().isOk();
        webClient("NoAuth")
            .post()
            .uri(NOTIFICATION_ENDPOINT)
            .bodyValue(SaveNotificationDto.of(notificationDtoWithArrivalDate("IE", LocalDate.parse("2026-06-15"))))
            .exchange()
            .expectStatus().isOk();
        webClient("NoAuth")
            .post()
            .uri(NOTIFICATION_ENDPOINT)
            .bodyValue(SaveNotificationDto.of(notificationDtoWithArrivalDate("FR", LocalDate.parse("2026-03-01"))))
            .exchange()
            .expectStatus().isOk();

        // When — page-size is 2 in integration-test profile; all 3 fit across 2 pages
        NotificationPageResponse page0 = findAllNotificationsPage(1);
        NotificationPageResponse page1 = findAllNotificationsPage(2);

        // Then — arrival dates across pages are ordered descending
        assertThat(page0.content()).hasSize(2);
        assertThat(page0.content())
            .extracting(n -> n.getTransport().getArrivalDate())
            .containsExactly(
                LocalDate.parse("2026-06-15"),
                LocalDate.parse("2026-03-01"));
        assertThat(page1.content()).hasSize(1);
        assertThat(page1.content().getFirst().getTransport().getArrivalDate())
            .isEqualTo(LocalDate.parse("2026-01-10"));
    }

    @Test
    void findAll_shouldReturnNotificationsOrderedByCreatedAtAscending_whenSortRequested() {
        String refOlder = webClient("NoAuth")
            .post()
            .uri(NOTIFICATION_ENDPOINT)
            .bodyValue(SaveNotificationDto.of(notificationDtoWithArrivalDate("GB", LocalDate.parse("2026-01-10"))))
            .exchange()
            .expectStatus().isOk()
            .expectBody(NotificationAggregate.class)
            .returnResult()
            .getResponseBody()
            .getReferenceNumber();

        String refNewer = webClient("NoAuth")
            .post()
            .uri(NOTIFICATION_ENDPOINT)
            .bodyValue(SaveNotificationDto.of(notificationDtoWithArrivalDate("IE", LocalDate.parse("2026-06-15"))))
            .exchange()
            .expectStatus().isOk()
            .expectBody(NotificationAggregate.class)
            .returnResult()
            .getResponseBody()
            .getReferenceNumber();

        NotificationAggregate older = NotificationTestSupport.findByReferenceNumber(mongoTemplate, refOlder).orElseThrow();
        older.setCreated(Instant.parse("2026-01-01T10:00:00Z"));
        notificationRepository.save(older);

        NotificationAggregate newer = NotificationTestSupport.findByReferenceNumber(mongoTemplate, refNewer).orElseThrow();
        newer.setCreated(Instant.parse("2026-01-02T10:00:00Z"));
        notificationRepository.save(newer);

        NotificationPageResponse page = findAllNotificationsPage(1, "createdAt,asc");

        assertThat(page.content()).hasSize(2);
        assertThat(page.content().getFirst().getReferenceNumber()).isEqualTo(refOlder);
        assertThat(page.content().get(1).getReferenceNumber()).isEqualTo(refNewer);
    }

    @Test
    void findAll_notifications_with_null_arrivalDate_list_beforeThoseWithValid_ArrivalDates_whenSortedAscending() {
        // Given — mix of dated and null/missing transport.arrivalDate notifications
        webClient("NoAuth")
            .post()
            .uri(NOTIFICATION_ENDPOINT)
            .bodyValue(SaveNotificationDto.of(notificationDtoWithArrivalDate("IE", LocalDate.parse("2026-06-15"))))
            .exchange()
            .expectStatus().isOk();
        webClient("NoAuth")
            .post()
            .uri(NOTIFICATION_ENDPOINT)
            .bodyValue(SaveNotificationDto.of(notificationDtoWithArrivalDate("FR", LocalDate.parse("2026-01-10"))))
            .exchange()
            .expectStatus().isOk();
        webClient("NoAuth")
            .post()
            .uri(NOTIFICATION_ENDPOINT)
            .bodyValue(SaveNotificationDto.of(createNotificationDto("GB", "Live cattle")))
            .exchange()
            .expectStatus().isOk();
        webClient("NoAuth")
            .post()
            .uri(NOTIFICATION_ENDPOINT)
            .bodyValue(SaveNotificationDto.of(notificationDtoWithTransportButNoArrivalDate("DE")))
            .exchange()
            .expectStatus().isOk();

        // When — page-size=2; ascending sort must place nulls first (NULLS FIRST)
        NotificationPageResponse page0 = findAllNotificationsPage(1, "arrivalDate,asc");
        NotificationPageResponse page1 = findAllNotificationsPage(2, "arrivalDate,asc");

        // Then — null arrival dates first, then dated items in ascending order
        assertThat(page0.totalElements()).isEqualTo(4);
        assertThat(page0.content()).hasSize(2);
        assertThat(page0.content())
            .extracting(this::extractArrivalDate)
            .containsOnlyNulls();
        assertThat(page1.content()).hasSize(2);
        assertThat(page1.content())
            .extracting(n -> n.getTransport().getArrivalDate())
            .containsExactly(LocalDate.parse("2026-01-10"), LocalDate.parse("2026-06-15"));
    }

    @Test
    void findAll_notifications_with_null_arrivalDate_list_afterThoseWithValid_ArrivalDates_whenSortedDescending() {
        // Given — mix of dated and null/missing transport.arrivalDate notifications
        webClient("NoAuth")
            .post()
            .uri(NOTIFICATION_ENDPOINT)
            .bodyValue(SaveNotificationDto.of(notificationDtoWithArrivalDate("IE", LocalDate.parse("2026-06-15"))))
            .exchange()
            .expectStatus().isOk();
        webClient("NoAuth")
            .post()
            .uri(NOTIFICATION_ENDPOINT)
            .bodyValue(SaveNotificationDto.of(notificationDtoWithArrivalDate("FR", LocalDate.parse("2026-01-10"))))
            .exchange()
            .expectStatus().isOk();
        webClient("NoAuth")
            .post()
            .uri(NOTIFICATION_ENDPOINT)
            .bodyValue(SaveNotificationDto.of(createNotificationDto("GB", "Live cattle")))
            .exchange()
            .expectStatus().isOk();
        webClient("NoAuth")
            .post()
            .uri(NOTIFICATION_ENDPOINT)
            .bodyValue(SaveNotificationDto.of(notificationDtoWithTransportButNoArrivalDate("DE")))
            .exchange()
            .expectStatus().isOk();

        // When — page-size=2; descending sort must place nulls last (NULLS LAST)
        NotificationPageResponse page0 = findAllNotificationsPage(1, "arrivalDate,desc");
        NotificationPageResponse page1 = findAllNotificationsPage(2, "arrivalDate,desc");

        // Then — dated items first in descending order, then null arrival dates
        assertThat(page0.totalElements()).isEqualTo(4);
        assertThat(page0.content()).hasSize(2);
        assertThat(page0.content())
            .extracting(n -> n.getTransport().getArrivalDate())
            .containsExactly(LocalDate.parse("2026-06-15"), LocalDate.parse("2026-01-10"));
        assertThat(page1.content()).hasSize(2);
        assertThat(page1.content())
            .extracting(this::extractArrivalDate)
            .containsOnlyNulls();
    }

    @Test
    void findAll_notifications_with_draft_and_submitted_statuses() {
        webClient("NoAuth")
            .post()
            .uri(NOTIFICATION_ENDPOINT)
            .bodyValue(SaveNotificationDto.of(createNotificationDto("GB", "Live cattle")))
            .exchange()
            .expectStatus().isOk();

        String submittedRef = webClient("NoAuth")
            .post()
            .uri(NOTIFICATION_ENDPOINT)
            .bodyValue(SaveNotificationDto.of(notificationDtoWithArrivalDate("IE", LocalDate.parse("2026-06-15"))))
            .exchange()
            .expectStatus().isOk()
            .expectBody(NotificationAggregate.class)
            .returnResult()
            .getResponseBody()
            .getReferenceNumber();

        webClient("NoAuth")
            .post()
            .uri(NOTIFICATION_ENDPOINT)
            .bodyValue(SaveNotificationDto.of(notificationDtoWithArrivalDate("FR", LocalDate.parse("2026-03-01"))))
            .exchange()
            .expectStatus().isOk();

        submit(submittedRef);

        // When — page-size=2 in test profile
        NotificationPageResponse page0 = findAllNotificationsPage(1);
        NotificationPageResponse page1 = findAllNotificationsPage(2);

        // Then — no status filter; drafts and submitted both appear, ordered by arrival date desc
        assertThat(page0.totalElements()).isEqualTo(3);
        List<NotificationView> all = new java.util.ArrayList<>(page0.content());
        all.addAll(page1.content());

        assertThat(all).hasSize(3);
        assertThat(all)
            .extracting(NotificationView::getStatus)
            .containsExactlyInAnyOrder(
                NotificationStatus.DRAFT,
                NotificationStatus.DRAFT,
                NotificationStatus.SUBMITTED);
        assertThat(all.getFirst().getReferenceNumber()).isEqualTo(submittedRef);
        assertThat(all.getFirst().getStatus()).isEqualTo(NotificationStatus.SUBMITTED);
        assertThat(all.getFirst().getTransport().getArrivalDate())
            .isEqualTo(LocalDate.parse("2026-06-15"));
        assertThat(all.get(1).getTransport().getArrivalDate())
            .isEqualTo(LocalDate.parse("2026-03-01"));
        assertThat(extractArrivalDate(all.get(2))).isNull();
    }

    @Test
    void findAll_shouldExcludeDeletedNotifications() {
        // Given — create three notifications, submit one, soft-delete one
        String draftRef = createDraftReference();

        String submittedRef = createDraftReference(createNotificationDto("IE", "Live sheep"));

        String deletedRef = createDraftReference(createNotificationDto("FR", "Live pigs"));

        submit(submittedRef);

        webClient("NoAuth")
            .post().uri(NOTIFICATION_ENDPOINT + "/{referenceNumber}/soft-delete", deletedRef)
            .exchange().expectStatus().isOk();

        // When
        List<NotificationView> notifications = findAllNotificationsPage(1).content();

        assertThat(notifications).hasSize(2);
        assertThat(notifications)
            .extracting(NotificationView::getReferenceNumber)
            .containsExactlyInAnyOrder(draftRef, submittedRef);
        assertThat(notifications)
            .extracting(NotificationView::getStatus)
            .doesNotContain(NotificationStatus.DELETED);
    }

    @Test
    void post_shouldAllowMultipleNotificationsWithNullReferenceNumber() {
        // Given - create multiple notifications without explicitly setting referenceNumber
        NotificationDto notificationDto1 = createNotificationDto("GB", "Live cattle");
        NotificationDto notificationDto2 = createNotificationDto("IE", "Live sheep");
        NotificationDto notificationDto3 = createNotificationDto("FR", "Live pigs");

        // When - save all notifications
        webClient("NoAuth")
            .post()
            .uri(NOTIFICATION_ENDPOINT)
            .bodyValue(SaveNotificationDto.of(notificationDto1))
            .exchange()
            .expectStatus().isOk();

        webClient("NoAuth")
            .post()
            .uri(NOTIFICATION_ENDPOINT)
            .bodyValue(SaveNotificationDto.of(notificationDto2))
            .exchange()
            .expectStatus().isOk();

        webClient("NoAuth")
            .post()
            .uri(NOTIFICATION_ENDPOINT)
            .bodyValue(SaveNotificationDto.of(notificationDto3))
            .exchange()
            .expectStatus().isOk();

        // Then - verify all notifications were created with generated referenceNumbers
        NotificationPageResponse pageResponse = findAllNotificationsPage(1);
        NotificationPageResponse page1Response = findAllNotificationsPage(2);
        List<NotificationView> allNotifications = new java.util.ArrayList<>(pageResponse.content());
        allNotifications.addAll(page1Response.content());
        assertThat(allNotifications).hasSize(3);
        assertThat(allNotifications)
            .extracting(NotificationView::getReferenceNumber)
            .allMatch(ref -> ref != null && ref.startsWith("GBN-AG-"));
        assertThat(allNotifications)
            .extracting(n -> n.getOrigin().getCountryCode())
            .containsExactlyInAnyOrder("GB", "IE", "FR");
    }

    @Test
    void post_shouldUpdateAllFieldsOnExistingNotification() {
        // Given — create a notification with initial values for all fields
        Species initialSpecies = Species.builder()
            .value("OVI")
            .text("Ovine")
            .noOfAnimals(5L)
            .noOfPackages(2)
            .earTag("UK09876543210")
            .passport("UK0987654300888")
            .microchip("900987654321098")
            .build();
        Commodity initialComplement = Commodity.builder()
            .name("Live ovine animals")
            .commodityCode("0104")
            .description("Live sheep")
            .totalNoOfAnimals(5L)
            .totalNoOfPackages(2)
            .species(List.of(initialSpecies))
            .build();
        NotificationDto initial = NotificationDto.builder()
            .origin(Origin.builder().countryCode("IE").requiresRegionCode("false").internalReference("REF-initial").build())
            .commodities(List.of(initialComplement))
            .reasonForImport("TRANSIT")
            .additionalDetails(new AdditionalDetails("OTHER", "false"))
            .cphNumber("11/111/1111")
            .transport(Transport.builder().portOfEntry("GBBEL").arrivalDate(LocalDate.parse("2026-01-01")).build())
            .build();

        NotificationAggregate created = webClient("NoAuth")
            .post().uri(NOTIFICATION_ENDPOINT).bodyValue(SaveNotificationDto.of(initial))
            .exchange().expectStatus().isOk()
            .expectBody(NotificationAggregate.class).returnResult()
            .getResponseBody();
        String referenceNumber = created.getReferenceNumber();

        // When — update every field with new values
        Species updatedSpecies = NotificationTestData.species();
        Commodity updatedComplement = Commodity.builder()
            .name("Live bovine animals")
            .commodityCode("0102")
            .description("Live cattle")
            .totalNoOfAnimals(10L)
            .totalNoOfPackages(5)
            .species(List.of(updatedSpecies))
            .build();
        NotificationDto updateDto = NotificationDto.builder()
            .referenceNumber(referenceNumber)
            .concurrencyToken(created.getConcurrencyToken())
            .origin(Origin.builder().countryCode("GB").requiresRegionCode("true").internalReference("REF-updated").build())
            .commodities(List.of(updatedComplement))
            .reasonForImport("PERMANENT")
            .additionalDetails(new AdditionalDetails("HUMAN_CONSUMPTION", "true"))
            .cphNumber("22/123/4567")
            .transport(Transport.builder()
                .portOfEntry("GBFXT")
                .arrivalDate(LocalDate.parse("2026-04-22"))
                .meansOfTransport(MeansOfTransport.RAILWAY)
                .transportIdentification("Train 4471, wagon 12")
                .transportDocumentReference("CIM-CONSIGNMENT-001")
                .transitedCountries(List.of("FR", "DE"))
                .build())
            .build();

        NotificationAggregate updated = webClient("NoAuth")
            .post().uri(NOTIFICATION_ENDPOINT).bodyValue(SaveNotificationDto.of(updateDto))
            .exchange().expectStatus().isOk()
            .expectBody(NotificationAggregate.class).returnResult()
            .getResponseBody();

        // Then — verify response reflects updated values
        assertThat(updated).isNotNull();
        assertThat(updated.getReferenceNumber()).isEqualTo(referenceNumber);
        assertNotificationMappedFields(updated, "REF-updated");

        // Verify only one notification exists and reload via API
        List<NotificationView> all = findAllNotifications();
        assertThat(all).hasSize(1);
        NotificationAggregate persisted = NotificationTestSupport.findByReferenceNumber(mongoTemplate, referenceNumber)
            .orElseThrow();
        assertNotificationMappedFields(persisted, "REF-updated");
    }

    @Test
    void post_shouldClearTransitedCountries_whenUpdatedToMeansThatDoesNotRequireTransit() {
        NotificationDto initial = NotificationDto.builder()
            .origin(Origin.builder().countryCode("GB").requiresRegionCode("true").internalReference("REF-001").build())
            .commodities(List.of(Commodity.builder().name("Live bovine animals").build()))
            .transport(Transport.builder()
                .portOfEntry("GBFXT")
                .arrivalDate(LocalDate.parse("2026-04-22"))
                .meansOfTransport(MeansOfTransport.ROAD_VEHICLE)
                .transportIdentification("HG12 ABC")
                .transportDocumentReference("CMR-001")
                .transitedCountries(List.of("FR", "DE"))
                .build())
            .build();

        NotificationAggregate created = webClient("NoAuth")
            .post().uri(NOTIFICATION_ENDPOINT).bodyValue(SaveNotificationDto.of(initial))
            .exchange().expectStatus().isOk()
            .expectBody(NotificationAggregate.class).returnResult()
            .getResponseBody();
        String referenceNumber = created.getReferenceNumber();

        NotificationDto updateDto = NotificationDto.builder()
            .referenceNumber(referenceNumber)
            .concurrencyToken(created.getConcurrencyToken())
            .origin(Origin.builder().countryCode("GB").requiresRegionCode("true").internalReference("REF-001").build())
            .commodities(List.of(Commodity.builder().name("Live bovine animals").build()))
            .transport(Transport.builder()
                .portOfEntry("GBFXT")
                .arrivalDate(LocalDate.parse("2026-04-22"))
                .meansOfTransport(MeansOfTransport.VESSEL)
                .transportIdentification("Vessel Poseidon, voyage 42")
                .transportDocumentReference("BILL-OF-LADING-001")
                .transitedCountries(null)
                .build())
            .build();

        NotificationAggregate updated = webClient("NoAuth")
            .post().uri(NOTIFICATION_ENDPOINT).bodyValue(SaveNotificationDto.of(updateDto))
            .exchange().expectStatus().isOk()
            .expectBody(NotificationAggregate.class).returnResult()
            .getResponseBody();

        assertThat(updated).isNotNull();
        assertThat(updated.getNotification().getTransport().getMeansOfTransport()).isEqualTo(MeansOfTransport.VESSEL);
        assertThat(updated.getNotification().getTransport().getTransitedCountries()).isNullOrEmpty();

        NotificationAggregate persisted = NotificationTestSupport.findByReferenceNumber(mongoTemplate, referenceNumber)
            .orElseThrow();
        assertThat(persisted.getNotification().getTransport().getTransitedCountries()).isNullOrEmpty();
    }

    @Test
    void delete_shouldDeleteNotifications_whenAllReferenceNumbersExist() {
        // Given — create two notifications
        String ref1 = createDraftReference();

        String ref2 = createDraftReference(createNotificationDto("IE", "Live sheep"));

        // When — delete both by reference number
        webClient("NoAuth")
            .method(HttpMethod.DELETE).uri(NOTIFICATION_ENDPOINT)
            .header(ADMIN_SECRET_HEADER, VALID_ADMIN_SECRET)
            .header(traceIdHeader, "trace-001")
            .header("User-Id", "user-001")
            .bodyValue(List.of(ref1, ref2))
            .exchange()
            .expectStatus().isNoContent();

        // Then — both are gone
        assertThat(findAllNotifications()).isEmpty();
    }

    @Test
    void delete_shouldCreateSuccessAuditRecord_whenNotificationsDeleted() {
        // Given
        String ref = createDraftReference();

        // When
        webClient("NoAuth")
            .method(HttpMethod.DELETE).uri(NOTIFICATION_ENDPOINT)
            .header(ADMIN_SECRET_HEADER, VALID_ADMIN_SECRET)
            .header(traceIdHeader, "trace-audit-success")
            .header("User-Id", "user-audit")
            .bodyValue(List.of(ref))
            .exchange()
            .expectStatus().isNoContent();

        // Then — a SUCCESS audit record is persisted
        List<Audit> audits = auditRepository.findAll();
        assertThat(audits).hasSize(1);
        Audit audit = audits.getFirst();
        assertThat(audit.getResult()).isEqualTo(Result.SUCCESS);
        assertThat(audit.getNotificationReferenceNumbers()).containsExactly(ref);
        assertThat(audit.getNumberOfNotifications()).isEqualTo(1);
        assertThat(audit.getTraceId()).isEqualTo("trace-audit-success");
        assertThat(audit.getUserId()).isEqualTo("user-audit");
        assertThat(audit.getTimestamp()).isNotNull();
    }

    @Test
    void delete_shouldReturn404_whenReferenceNumberDoesNotExist() {
        // When — attempt to delete a non-existent reference number
        webClient("NoAuth")
            .method(HttpMethod.DELETE).uri(NOTIFICATION_ENDPOINT)
            .header(ADMIN_SECRET_HEADER, VALID_ADMIN_SECRET)
            .header(traceIdHeader, "trace-002")
            .header("User-Id", "user-002")
            .bodyValue(List.of(NONEXISTENT_REF))
            .exchange()
            .expectStatus().isNotFound()
            .expectBody()
            .jsonPath("$.status").isEqualTo(404)
            .jsonPath("$.detail").value(
                Matchers.containsString(NONEXISTENT_REF));
    }

    @Test
    void delete_shouldCreateFailureAuditRecord_whenReferenceNumberDoesNotExist() {
        // When — attempt to delete a non-existent reference number
        webClient("NoAuth")
            .method(HttpMethod.DELETE).uri(NOTIFICATION_ENDPOINT)
            .header(ADMIN_SECRET_HEADER, VALID_ADMIN_SECRET)
            .header(traceIdHeader, "trace-audit-failure")
            .header("User-Id", "user-audit-failure")
            .bodyValue(List.of(NONEXISTENT_REF))
            .exchange()
            .expectStatus().isNotFound();

        // Then — a FAILURE audit record is persisted
        List<Audit> audits = auditRepository.findAll();
        assertThat(audits).hasSize(1);
        Audit audit = audits.getFirst();
        assertThat(audit.getResult()).isEqualTo(Result.FAILURE);
        assertThat(audit.getNotificationReferenceNumbers()).containsExactly(NONEXISTENT_REF);
        assertThat(audit.getTraceId()).isEqualTo("trace-audit-failure");
        assertThat(audit.getUserId()).isEqualTo("user-audit-failure");
    }

    @Test
    void delete_shouldReturn404AndNotDeleteAnything_whenOneReferenceNumberIsMissing() {
        // Given — create one notification
        String existingRef = createDraftReference(createNotificationDto("FR", "Live pigs"));

        // When — attempt to delete the existing one plus a missing one
        webClient("NoAuth")
            .method(HttpMethod.DELETE).uri(NOTIFICATION_ENDPOINT)
            .header(ADMIN_SECRET_HEADER, VALID_ADMIN_SECRET)
            .header(traceIdHeader, "trace-003")
            .header("User-Id", "user-003")
            .bodyValue(List.of(existingRef, NONEXISTENT_REF))
            .exchange()
            .expectStatus().isNotFound()
            .expectBody()
            .jsonPath("$.detail").value(Matchers.containsString(NONEXISTENT_REF));

        // Then — the existing notification was NOT deleted (all-or-nothing)
        List<NotificationView> remaining = findAllNotifications();
        assertThat(remaining).hasSize(1);
        assertThat(remaining.getFirst().getReferenceNumber()).isEqualTo(existingRef);
    }

    @Test
    void delete_shouldReturn400_whenListIsEmpty() {
        // When
        webClient("NoAuth")
            .method(HttpMethod.DELETE).uri(NOTIFICATION_ENDPOINT)
            .header(ADMIN_SECRET_HEADER, VALID_ADMIN_SECRET)
            .bodyValue(List.of())
            .exchange()
            .expectStatus().isBadRequest();

        // Then — DB state should be unchanged (empty as per @BeforeEach)
        assertThat(findAllNotifications()).isEmpty();
    }

    @Test
    void delete_shouldReturn401_whenAdminSecretHeaderIsMissing() {
        // When — no Trade-Imports-Animals-Admin-Secret header
        webClient("NoAuth")
            .method(HttpMethod.DELETE).uri(NOTIFICATION_ENDPOINT)
            .bodyValue(List.of(NONEXISTENT_REF))
            .exchange()
            .expectStatus().isUnauthorized();
    }

    @Test
    void delete_shouldReturn401_whenAdminSecretHeaderIsIncorrect() {
        // When — wrong secret value
        webClient("NoAuth")
            .method(HttpMethod.DELETE).uri(NOTIFICATION_ENDPOINT)
            .header(ADMIN_SECRET_HEADER, "wrong-secret")
            .bodyValue(List.of(NONEXISTENT_REF))
            .exchange()
            .expectStatus().isUnauthorized();
    }

    @Test
    void amend_shouldTransitionStatusFromSubmittedToAmend() {
        // Given — submitted notification
        String referenceNumber = createAndSubmitNotificationWithFullContent();

        // When
        NotificationAggregate amended = webClient("NoAuth")
            .post().uri(NOTIFICATION_ENDPOINT + "/{referenceNumber}/amend", referenceNumber)
            .exchange()
            .expectStatus().isOk()
            .expectBody(NotificationAggregate.class)
            .returnResult().getResponseBody();

        // Then
        assertThat(amended).isNotNull();
        assertThat(amended.getReferenceNumber()).isEqualTo(referenceNumber);
        assertThat(amended.getStatus()).isEqualTo(NotificationStatus.AMEND);
        assertThat(amended.getUpdated()).isNotNull();
    }

    @Test
    void amend_shouldPersistPreAmendSnapshotInMongo() {
        // Given — submitted notification with identifiable content
        String referenceNumber = createAndSubmitNotificationWithFullContent();
        NotificationAggregate beforeAmend = NotificationTestSupport.findByReferenceNumber(mongoTemplate, referenceNumber).orElseThrow();

        // When
        webClient("NoAuth")
            .post().uri(NOTIFICATION_ENDPOINT + "/{referenceNumber}/amend", referenceNumber)
            .exchange()
            .expectStatus().isOk();

        // Then — pre-amend snapshot captured in Mongo at amend start
        NotificationAggregate reloaded = NotificationTestSupport.findByReferenceNumber(mongoTemplate, referenceNumber).orElseThrow();
        assertThat(reloaded.getStatus()).isEqualTo(NotificationStatus.AMEND);
        assertThat(reloaded.getPreAmendNotification()).isNotNull();
        assertThat(reloaded.getPreAmendNotification().getOrigin().getInternalReference())
            .isEqualTo("INTERNAL-DO-NOT-COPY");
        assertThat(reloaded.getPreAmendNotification().getOrigin()).isNotSameAs(reloaded.getNotification().getOrigin());
        assertThat(reloaded.getPreAmendNotification().getCommodities().getFirst().getName())
            .isEqualTo(beforeAmend.getNotification().getCommodities().getFirst().getName());
    }

    @Test
    void amend_shouldWriteOutboxEventWithCorrectEnvelope() {
        // Given — create and submit a notification
        String referenceNumber = createAndSubmitNotificationWithFullContent();

        // When — amend with a trace ID
        webClient("NoAuth")
            .post().uri(NOTIFICATION_ENDPOINT + "/{referenceNumber}/amend", referenceNumber)
            .header(traceIdHeader, "trace-amend-001")
            .exchange()
            .expectStatus().isOk();

        // Then — created + submitted + amendment-requested events exist in order
        List<OutboxEvent> events = outboxEventRepository.findAll()
            .stream()
            .sorted(java.util.Comparator.comparingLong(OutboxEvent::getAggregateVersion))
            .toList();

        assertThat(events).hasSize(3);
        assertThat(events.get(0).getEventType())
            .isEqualTo("uk.gov.defra.imports.notification.NotificationCreated");
        assertThat(events.get(0).getAggregateVersion()).isEqualTo(1L);
        assertThat(events.get(1).getEventType())
            .isEqualTo("uk.gov.defra.imports.notification.NotificationSubmitted");
        assertThat(events.get(1).getAggregateVersion()).isEqualTo(2L);

        OutboxEvent amendEvent = events.get(2);
        assertThat(amendEvent.getAggregateId())
            .isEqualTo(OutboxService.buildAggregateId(referenceNumber));
        assertThat(amendEvent.getEventType())
            .isEqualTo("uk.gov.defra.imports.notification.NotificationAmendmentRequested");
        assertThat(amendEvent.getAggregateVersion()).isEqualTo(3L);
        assertThat(amendEvent.getMetadata().getCorrelationId()).isEqualTo("trace-amend-001");
        assertThat(amendEvent.getMetadata().getSchemaUrl()).isEqualTo(OutboxEventType.NOTIFICATION_AMENDMENT_REQUESTED.schemaUrl());
        assertThat(gbnAgIdentifier(amendEvent)).isEqualTo(referenceNumber);
    }

    @Test
    void submit_shouldCarryTheStoredPartyLiteral_onTheOutboxEvent() {
        // Given — a notification whose consignor is a literal copy, as the frontend stores it
        String referenceNumber = createNotificationWithLiteralConsignor();

        // When
        submitAs(referenceNumber, DEFAULT_TRADER_ORG_ID);

        // Then — GBNAG carries exactly the stored details
        Map<String, Object> consignor = outboxConsignorParty(submittedOutboxEvent());
        assertThat(consignor).containsEntry("name", "Astra Rosales");
        assertThat((Map<String, Object>) consignor.get("postalAddress"))
            .containsEntry("lineOne", "43 East Hague Extension")
            .containsEntry("postcodeCode", "30055")
            .containsEntry("cityName", "Vernier")
            .containsEntry("countryId", "CH");
        assertThat((List<Map<String, Object>>) consignor.get("definedContact"))
            .singleElement()
            .satisfies(contact -> assertThat(contact)
                .containsEntry("emailURIUniversalCommunication", "astra@example.com")
                .containsEntry("telephoneUniversalCommunication", "+41 22 000 0000"));

        // And — storage keeps the literal the frontend supplied
        NotificationAggregate stored = NotificationTestSupport.findByReferenceNumber(mongoTemplate, referenceNumber)
            .orElseThrow();
        assertThat(stored.getNotification().getConsignor()).isEqualTo(literalConsignor());
    }

    @Test
    void submit_shouldDropAddressId_whenStoredPartyHoldsUnknownAddressIdField() {
        String referenceNumber = createNotificationWithLiteralConsignor();
        mongoTemplate.getCollection("notification").updateOne(
            Filters.eq("referenceNumber", referenceNumber),
            Updates.set("notification.consignor.addressId", "665f1c2ab3e4d51a2c9d0e77"));

        // When
        submitAs(referenceNumber, DEFAULT_TRADER_ORG_ID);

        // Then — the read ignores the unknown field and the event carries the literal
        NotificationAggregate stored = NotificationTestSupport.findByReferenceNumber(mongoTemplate, referenceNumber)
            .orElseThrow();
        assertThat(stored.getStatus()).isEqualTo(NotificationStatus.SUBMITTED);
        assertThat(stored.getNotification().getConsignor()).isEqualTo(literalConsignor());
        assertThat(outboxConsignorParty(submittedOutboxEvent()))
            .containsEntry("name", "Astra Rosales");

        Document rawNotification = NotificationTestSupport.storedDocument(mongoTemplate, referenceNumber)
            .get("notification", Document.class);
        assertThat(rawNotification.get("consignor", Document.class)).doesNotContainKey("addressId");
    }

    @Test
    void putAndSubmit_shouldRecordSubmittedAndShedTypeOfCommodity_whenStoredCommodityHoldsIt() {
        String referenceNumber = createDraftReference(createNotificationDto("CH", "Live cattle"));
        mongoTemplate.getCollection("notification").updateOne(
            Filters.eq("referenceNumber", referenceNumber),
            Updates.set("notification.commodities.0.typeOfCommodity", "Domestic"));

        // When — the stored draft is saved again by a client that still sends the field
        Document rawNotification = saveRawAndReadStoredNotification(referenceNumber, Map.of(
            "commodities", List.of(Map.of("name", "Live cattle", "typeOfCommodity", "Domestic"))));
        submitAs(referenceNumber, DEFAULT_TRADER_ORG_ID);

        assertThat(NotificationTestSupport.findByReferenceNumber(mongoTemplate, referenceNumber)
            .orElseThrow().getStatus())
            .isEqualTo(NotificationStatus.SUBMITTED);
        assertThat(submittedOutboxEvent().getData().toString()).doesNotContain("typeOfCommodity");

        // And — the re-save sheds the field from the stored document
        assertThat(rawNotification.getList("commodities", Document.class)).singleElement()
            .satisfies(commodity -> assertThat(commodity).doesNotContainKey("typeOfCommodity"));
    }

    @Test
    void put_shouldAcceptTheSaveAndStoreNoConsignmentParty_whenAnOlderClientStillSendsOne() {
        String referenceNumber = createDraftReference(createNotificationDto("CH", "Live cattle"));
        Document storedNotification = saveRawAndReadStoredNotification(referenceNumber, Map.of(
            "origin", Map.of("countryCode", "CH", "requiresRegionCode", "no", "internalReference", "REF-123"),
            "consignment", Map.of("name", "Animal and Plant Health Agency")));

        assertThat(storedNotification.get("origin", Document.class))
            .containsEntry("internalReference", "REF-123");
        assertThat(storedNotification.keySet()).containsExactlyInAnyOrder("origin", "commodities");
    }

    @Test
    void amend_shouldReturn404_whenReferenceNumberDoesNotExist() {
        webClient("NoAuth")
            .post().uri(NOTIFICATION_ENDPOINT + "/{referenceNumber}/amend", NONEXISTENT_REF)
            .exchange()
            .expectStatus().isNotFound()
            .expectBody()
            .jsonPath("$.status").isEqualTo(404)
            .jsonPath("$.detail").value(Matchers.containsString(NONEXISTENT_REF));
    }

    @Test
    void amend_shouldReturn400_whenNotificationNotSubmitted() {
        // Given — draft notification
        String referenceNumber = createDraftReference();

        // When / Then
        webClient("NoAuth")
            .post().uri(NOTIFICATION_ENDPOINT + "/{referenceNumber}/amend", referenceNumber)
            .exchange()
            .expectStatus().isBadRequest()
            .expectBody()
            .jsonPath("$.detail").value(Matchers.containsString("DRAFT"));
    }

    @Test
    void cancelAmend_shouldRestoreBaselineAndRevertStatusInMongo() {
        // Given — submitted notification reloaded from Mongo as the golden baseline
        String referenceNumber = createAndSubmitNotificationWithFullContent();
        NotificationAggregate submittedInMongo = NotificationTestSupport.findByReferenceNumber(mongoTemplate, referenceNumber)
            .orElseThrow();
        assertThat(submittedInMongo.getStatus()).isEqualTo(NotificationStatus.SUBMITTED);

        // When — start amendment (baseline written to Mongo via the real amend path)
        webClient("NoAuth")
            .post().uri(NOTIFICATION_ENDPOINT + "/{referenceNumber}/amend", referenceNumber)
            .exchange().expectStatus().isOk();

        NotificationAggregate inAmendInMongo = NotificationTestSupport.findByReferenceNumber(mongoTemplate, referenceNumber)
            .orElseThrow();
        assertThat(inAmendInMongo.getStatus()).isEqualTo(NotificationStatus.AMEND);
        assertThat(inAmendInMongo.getPreAmendNotification()).isNotNull();
        assertAmendableContentMatches(submittedInMongo.getNotification(), inAmendInMongo.getPreAmendNotification());

        // Simulate trader edits persisted to Mongo during AMEND
        inAmendInMongo.getNotification().getOrigin().setInternalReference("EDITED-REF");
        inAmendInMongo.getNotification().getOrigin().setCountryCode("FR");
        inAmendInMongo.getNotification().getCommodities().getFirst().setName("Changed commodity");
        inAmendInMongo.getNotification().setReasonForImport("changedReason");
        inAmendInMongo.getNotification().setCphNumber("99/999/9999");
        notificationRepository.save(inAmendInMongo);

        NotificationAggregate editedInMongo = NotificationTestSupport.findByReferenceNumber(mongoTemplate, referenceNumber)
            .orElseThrow();
        assertThat(editedInMongo.getNotification().getOrigin().getInternalReference()).isEqualTo("EDITED-REF");
        assertThat(editedInMongo.getPreAmendNotification()).isNotNull();

        // When — cancel amendment via API
        webClient("NoAuth")
            .post().uri(NOTIFICATION_ENDPOINT + "/{referenceNumber}/cancel-amend", referenceNumber)
            .exchange().expectStatus().isOk();

        // Then — status reverted, pre-amend snapshot cleared, amendable fields restored
        NotificationAggregate restoredInMongo = NotificationTestSupport.findByReferenceNumber(mongoTemplate, referenceNumber)
            .orElseThrow();
        assertThat(restoredInMongo.getStatus()).isEqualTo(NotificationStatus.SUBMITTED);
        assertThat(restoredInMongo.getPreAmendNotification()).isNull();
        assertAmendableContentMatches(submittedInMongo.getNotification(), restoredInMongo.getNotification());
    }

    @Test
    void cancelAmend_shouldReturn404_whenReferenceNumberDoesNotExist() {
        webClient("NoAuth")
            .post().uri(NOTIFICATION_ENDPOINT + "/{referenceNumber}/cancel-amend", NONEXISTENT_REF)
            .exchange()
            .expectStatus().isNotFound()
            .expectBody()
            .jsonPath("$.status").isEqualTo(404)
            .jsonPath("$.detail").value(Matchers.containsString(NONEXISTENT_REF));
    }

    @Test
    void cancelAmend_shouldReturn400_whenNotificationNotInAmendStatus() {
        // Given — submitted notification (not in AMEND)
        String referenceNumber = createAndSubmitNotificationWithFullContent();

        // When / Then
        webClient("NoAuth")
            .post().uri(NOTIFICATION_ENDPOINT + "/{referenceNumber}/cancel-amend", referenceNumber)
            .exchange()
            .expectStatus().isBadRequest()
            .expectBody()
            .jsonPath("$.detail").value(Matchers.containsString("SUBMITTED"));
    }

    @Test
    void cancelAmend_shouldWriteAmendmentCancelledOutboxEvent() {
        String referenceNumber = createAndSubmitNotificationWithFullContent();

        webClient("NoAuth")
            .post().uri(NOTIFICATION_ENDPOINT + "/{referenceNumber}/amend", referenceNumber)
            .exchange().expectStatus().isOk();

        long eventsBeforeCancel = outboxEventRepository.count();

        // When
        webClient("NoAuth")
            .post().uri(NOTIFICATION_ENDPOINT + "/{referenceNumber}/cancel-amend", referenceNumber)
            .exchange().expectStatus().isOk();

        // Then — NOTIFICATION_AMENDMENT_CANCELLED event added
        assertThat(outboxEventRepository.count()).isEqualTo(eventsBeforeCancel + 1);
        OutboxEvent cancelEvent = outboxEventRepository.findAll().stream()
            .max(java.util.Comparator.comparingLong(OutboxEvent::getAggregateVersion))
            .orElseThrow();
        assertThat(cancelEvent.getEventType())
            .isEqualTo("uk.gov.defra.imports.notification.NotificationAmendmentCancelled");
    }

    @Test
    void submitFromAmend_shouldClearPreAmendSnapshot_andKeepEditedContent() {
        // Given — notification amended with edited content
        String referenceNumber = createAndSubmitNotificationWithFullContent();

        webClient("NoAuth")
            .post().uri(NOTIFICATION_ENDPOINT + "/{referenceNumber}/amend", referenceNumber)
            .exchange().expectStatus().isOk();

        NotificationAggregate inAmend = NotificationTestSupport.findByReferenceNumber(mongoTemplate, referenceNumber).orElseThrow();
        inAmend.getNotification().getOrigin().setInternalReference("EDITED-AND-KEPT");
        notificationRepository.save(inAmend);
        assertThat(inAmend.getPreAmendNotification()).isNotNull();

        // When — resubmit amended notification
        NotificationAggregate resubmitted = submitAndRead(referenceNumber);

        // Then — edited content kept, pre-amend snapshot cleared
        assertThat(resubmitted.getStatus()).isEqualTo(NotificationStatus.SUBMITTED);
        assertThat(resubmitted.getNotification().getOrigin().getInternalReference()).isEqualTo("EDITED-AND-KEPT");

        NotificationAggregate reloaded = NotificationTestSupport.findByReferenceNumber(mongoTemplate, referenceNumber).orElseThrow();
        assertThat(reloaded.getPreAmendNotification()).isNull();
        assertThat(reloaded.getNotification().getOrigin().getInternalReference()).isEqualTo("EDITED-AND-KEPT");

        OutboxEvent resubmitEvent = outboxEventRepository.findAll().stream()
            .max(java.util.Comparator.comparingLong(OutboxEvent::getAggregateVersion))
            .orElseThrow();
        assertThat(resubmitEvent.getEventType())
            .isEqualTo(OutboxEventType.NOTIFICATION_SUBMISSION_AMENDED.value());
        assertThat(resubmitEvent.getMetadata().getSchemaUrl())
            .isEqualTo(OutboxEventType.NOTIFICATION_SUBMISSION_AMENDED.schemaUrl());
    }

    @Test
    void submit_shouldReturn404_whenReferenceNumberDoesNotExist() {
        // When / Then
        submitRequest(webClient("NoAuth"), NONEXISTENT_REF, 0L)
            .exchange()
            .expectStatus().isNotFound()
            .expectBody()
            .jsonPath("$.status").isEqualTo(404)
            .jsonPath("$.detail").value(
                Matchers.containsString(NONEXISTENT_REF));
    }

    @Test
    void submit_shouldWriteOutboxEventWithCorrectEnvelope() {
        // Given — create a notification
        String referenceNumber = createDraftReference();

        // When — submit it with a trace ID
        submitRequest(referenceNumber)
            .header(traceIdHeader, "trace-outbox-001")
            .exchange()
            .expectStatus().isOk();

        // Then — NOTIFICATION_CREATED (v1) + NOTIFICATION_SUBMITTED (v2) exist; verify envelope of v2
        List<OutboxEvent> events = outboxEventRepository.findAll();
        assertThat(events).hasSize(2);
        OutboxEvent event = events.stream()
            .filter(e -> e.getEventType().endsWith("NotificationSubmitted"))
            .findFirst().orElseThrow();

        assertThat(event.getAggregateId())
            .isEqualTo(OutboxService.buildAggregateId(referenceNumber));
        assertThat(event.getAggregateType()).isEqualTo("Notification");
        assertThat(event.getSubType()).isEqualTo("GBN-AG");
        assertThat(event.getEventType())
            .isEqualTo("uk.gov.defra.imports.notification.NotificationSubmitted");
        assertThat(event.getAggregateVersion()).isEqualTo(2L);
        assertThat(event.getTimestamp()).isNotNull();
        assertThat(event.getEventId()).isNotNull();
        assertThat(event.getMetadata().getCorrelationId()).isEqualTo("trace-outbox-001");
        assertThat(event.getMetadata().getSchemaVersion()).isEqualTo("1");
        assertThat(event.getMetadata().getSchemaUrl()).isEqualTo(OutboxEventType.NOTIFICATION_SUBMITTED.schemaUrl());
        assertThat(gbnAgIdentifier(event)).isEqualTo(referenceNumber);
        assertThat(event.getActor()).isNull();
        assertThat(event.getStatusChanges()).hasSize(2);
        assertThat(event.getStatusChanges().getLast().getStatus()).isEqualTo(NotificationStatus.SUBMITTED);
        assertThat(event.getStatusChanges().getLast().getDateChanged()).isNotNull();
        assertThat(event.getStatusChanges().getLast().getActor()).isNull();
        // No accompanying documents: the key is omitted rather than sent as an empty array
        assertThat(gbnAgReferenceDocuments(event)).isNull();
    }

    @Test
    void submit_shouldReferenceOnlyTheScannedCleanDocumentsTheJourneyClaimed() {
        String referenceNumber = createDraftReference();
        saveClaimedCleanDocument(referenceNumber, "refdoc-clean",
            DocumentType.JOURNEY_LOG, "JL-778", LocalDate.parse("2026-09-01"));
        saveUnclaimedCleanDocument(referenceNumber, "refdoc-unclaimed",
            DocumentType.JOURNEY_LOG, "JL-ABANDONED", LocalDate.parse("2026-09-04"));
        saveClaimedPendingDocument(referenceNumber, "refdoc-pending",
            DocumentType.COMMERCIAL_INVOICE, "INV-9912", LocalDate.parse("2026-09-02"));
        saveClaimedRejectedDocument(referenceNumber, "refdoc-rejected",
            DocumentType.VETERINARY_HEALTH_CERTIFICATE, "VHC-REJ-1", LocalDate.parse("2026-09-03"));

        submit(referenceNumber);

        OutboxEvent event = outboxEventRepository.findAll().stream()
            .filter(e -> e.getEventType().endsWith("NotificationSubmitted"))
            .findFirst().orElseThrow();
        assertThat(gbnAgReferenceDocuments(event)).containsExactly(Map.of(
            "typeCode", "GBN3",
            "urlId", "https://refdata.tbc.defra.gov.uk/gbn-ag-document-types",
            "identifier", "JL-778",
            "issueDateTime", "2026-09-01"));
    }

    @Test
    void submit_shouldBeSubmittedWithTheSubmittedDateAndExactlyTheSubmittedNotificationFields_whenNoDocumentIsUploaded() {
        String referenceNumber = createDraftReference();

        NotificationAggregate submitted = submitAndRead(referenceNumber);

        assertStoredAsSubmitted(referenceNumber, submitted);
    }

    @Test
    void submit_shouldBeSubmittedWithTheSubmittedDateAndExactlyTheSubmittedNotificationFields_whenAClaimedCleanItahcIsUploaded() {
        String referenceNumber = createDraftReference();
        saveClaimedCleanDocument(referenceNumber, "itahc-clean",
            DocumentType.ITAHC, "ITAHC-1", LocalDate.parse("2026-09-01"));

        NotificationAggregate submitted = submitAndRead(referenceNumber);

        assertStoredAsSubmitted(referenceNumber, submitted);
    }

    @SuppressWarnings("unchecked")
    private void assertStoredAsSubmitted(String referenceNumber, NotificationAggregate submitted) {
        List<String> submittedNotificationStoredFields = List.of(
            "_id", "_class", "referenceNumber", "organisationId", "concurrencyToken", "status", "created",
            "updated", "submittedAt", "notification", "answersDifferFromSubmitted");
        assertThat(submitted.getReferenceNumber()).isEqualTo(referenceNumber);
        assertThat(submitted.getStatus()).isEqualTo(NotificationStatus.SUBMITTED);
        assertThat(submitted.getUpdated()).isNotNull();
        Document stored = NotificationTestSupport.storedDocument(mongoTemplate, referenceNumber);
        assertThat(stored.keySet()).containsExactlyInAnyOrderElementsOf(submittedNotificationStoredFields);
        assertThat(stored.get("status")).isEqualTo("SUBMITTED");
        assertThat(stored.get("submittedAt")).isNotNull();
        OutboxEvent event = submittedOutboxEvent();
        assertThat(event.getStatusChanges().getLast().getStatus()).isEqualTo(NotificationStatus.SUBMITTED);
        Map<String, Object> exchangedDocument = (Map<String, Object>) event.getData().get("exchangedDocument");
        assertThat(exchangedDocument.get("notificationStatusCode")).isEqualTo("SUBMITTED");
    }

    @Test
    void cancelAmend_shouldReturnToSubmittedWithTheOriginalSubmittedAt() {
        String referenceNumber = createAndSubmitNotificationWithFullContent();
        Instant submittedAt = NotificationTestSupport.findByReferenceNumber(mongoTemplate, referenceNumber)
            .orElseThrow().getSubmittedAt();
        webClient("NoAuth")
            .post().uri(NOTIFICATION_ENDPOINT + "/{referenceNumber}/amend", referenceNumber)
            .exchange().expectStatus().isOk();

        NotificationAggregate restored = webClient("NoAuth")
            .post().uri(NOTIFICATION_ENDPOINT + "/{referenceNumber}/cancel-amend", referenceNumber)
            .exchange().expectStatus().isOk()
            .expectBody(NotificationAggregate.class).returnResult().getResponseBody();

        assertThat(restored.getStatus()).isEqualTo(NotificationStatus.SUBMITTED);
        assertThat(restored.getSubmittedAt()).isEqualTo(submittedAt);
    }

    private Document saveRawAndReadStoredNotification(String referenceNumber,
                                                      Map<String, Object> notificationFieldOverrides) {
        NotificationAggregate stored = NotificationTestSupport.findByReferenceNumber(mongoTemplate, referenceNumber)
            .orElseThrow();
        Map<String, Object> notification = new HashMap<>(Map.of(
            "referenceNumber", referenceNumber,
            "concurrencyToken", stored.getConcurrencyToken(),
            "origin", Map.of("countryCode", "CH", "requiresRegionCode", "no"),
            "commodities", List.of(Map.of("name", "Live cattle"))));
        notification.putAll(notificationFieldOverrides);
        webClient("NoAuth")
            .put().uri(NOTIFICATION_ENDPOINT + "/{referenceNumber}", referenceNumber)
            .bodyValue(Map.of("notification", notification))
            .exchange().expectStatus().isOk();
        return NotificationTestSupport.storedDocument(mongoTemplate, referenceNumber)
            .get("notification", Document.class);
    }

    private String createDraftReference() {
        return createDraftReference(createNotificationDto("GB", "Live cattle"));
    }

    private String createDraftReference(NotificationDto dto) {
        return createAndRead(dto).getReferenceNumber();
    }

    private NotificationAggregate createAndRead(NotificationDto dto) {
        return createNotificationWith(webClient("NoAuth"), dto);
    }

    private NotificationAggregate copyAndRead(NotificationAggregate source) {
        return webClient("NoAuth")
            .post()
            .uri(uriBuilder -> uriBuilder
                .path(NOTIFICATION_ENDPOINT + "/{referenceNumber}/copy")
                .queryParam("concurrencyToken", source.getConcurrencyToken())
                .build(source.getReferenceNumber()))
            .exchange().expectStatus().isOk()
            .expectBody(NotificationAggregate.class).returnResult().getResponseBody();
    }

    private NotificationAggregate softDeleteAndRead(String referenceNumber) {
        return webClient("NoAuth")
            .post().uri(NOTIFICATION_ENDPOINT + "/{referenceNumber}/soft-delete", referenceNumber)
            .exchange()
            .expectStatus().isOk()
            .expectBody(NotificationAggregate.class)
            .returnResult().getResponseBody();
    }

    private static void assertSoftDeleted(NotificationAggregate result, String referenceNumber) {
        assertThat(result).isNotNull();
        assertThat(result.getReferenceNumber()).isEqualTo(referenceNumber);
        assertThat(result.getStatus()).isEqualTo(NotificationStatus.DELETED);
        assertThat(result.getUpdated()).isNotNull();
    }

    private NotificationAggregate submitAndRead(String referenceNumber) {
        return submitRequest(referenceNumber)
            .exchange().expectStatus().isOk()
            .expectBody(NotificationAggregate.class).returnResult().getResponseBody();
    }

    private void submit(String referenceNumber) {
        submitRequest(referenceNumber).exchange().expectStatus().isOk();
    }

    private WebTestClient.RequestBodySpec submitRequest(String referenceNumber) {
        return submitRequest(webClient("NoAuth"), referenceNumber, currentConcurrencyToken(referenceNumber));
    }

    private WebTestClient.RequestBodySpec submitRequest(
        WebTestClient client, String referenceNumber, Long concurrencyToken) {
        return client
            .post().uri(NOTIFICATION_ENDPOINT + "/{referenceNumber}/submit?concurrencyToken={token}", referenceNumber, concurrencyToken);
    }

    private void saveClaimedCleanDocument(String referenceNumber, String handle,
        DocumentType documentType, String documentReference, LocalDate dateOfIssue) {
        accompanyingDocumentRepository.save(
            documentFor(referenceNumber, handle, documentType, documentReference, dateOfIssue)
                .scanStatus(ScanStatus.COMPLETE)
                .claimed(true)
                .build());
    }

    private void saveUnclaimedCleanDocument(String referenceNumber, String handle,
        DocumentType documentType, String documentReference, LocalDate dateOfIssue) {
        accompanyingDocumentRepository.save(
            documentFor(referenceNumber, handle, documentType, documentReference, dateOfIssue)
                .scanStatus(ScanStatus.COMPLETE)
                .claimed(false)
                .build());
    }

    private void saveClaimedPendingDocument(String referenceNumber, String handle,
        DocumentType documentType, String documentReference, LocalDate dateOfIssue) {
        accompanyingDocumentRepository.save(
            documentFor(referenceNumber, handle, documentType, documentReference, dateOfIssue)
                .scanStatus(ScanStatus.PENDING)
                .claimed(true)
                .build());
    }

    private void saveClaimedRejectedDocument(String referenceNumber, String handle,
        DocumentType documentType, String documentReference, LocalDate dateOfIssue) {
        accompanyingDocumentRepository.save(
            documentFor(referenceNumber, handle, documentType, documentReference, dateOfIssue)
                .scanStatus(ScanStatus.REJECTED)
                .claimed(true)
                .build());
    }

    private static AccompanyingDocument.AccompanyingDocumentBuilder documentFor(
        String referenceNumber, String handle, DocumentType documentType,
        String documentReference, LocalDate dateOfIssue) {
        return AccompanyingDocument.builder()
            .notificationReferenceNumber(referenceNumber)
            .uploadId("upload-" + handle)
            .correlationId("correlation-" + handle)
            .documentType(documentType)
            .documentReference(documentReference)
            .dateOfIssue(dateOfIssue);
    }

    @Test
    void submit_shouldWriteActorAndStatusChanges_whenActorBodyProvided() {
        // Given — create a notification
        String referenceNumber = createDraftReference();

        var actorBody = Map.of(
            "id", "contact-guid-001",
            "source", "dynamics-contact",
            "userType", "B2C",
            "displayName", "Jane Farmer",
            "organisationId", "org-001"
        );

        // When — submit with actor body
        submitRequest(referenceNumber)
            .bodyValue(actorBody)
            .exchange()
            .expectStatus().isOk();

        List<OutboxEvent> events = outboxEventRepository.findAll();
        assertThat(events).hasSize(2);
        OutboxEvent event = events.stream()
            .filter(e -> e.getEventType().endsWith("NotificationSubmitted"))
            .findFirst().orElseThrow();

        assertThat(event.getActor()).isNotNull();
        assertThat(event.getActor().getId()).isEqualTo("contact-guid-001");
        assertThat(event.getActor().getSource()).isEqualTo("dynamics-contact");
        assertThat(event.getActor().getUserType()).isEqualTo("B2C");
        assertThat(event.getActor().getDisplayName()).isEqualTo("Jane Farmer");
        assertThat(event.getActor().getOrganisationId()).isEqualTo(DEFAULT_TRADER_ORG_ID);
        assertThat(event.getActor().getOnBehalfOfOrganisationId()).isNull();

        assertThat(event.getStatusChanges()).hasSize(2);
        assertThat(event.getStatusChanges().getLast().getStatus()).isEqualTo(NotificationStatus.SUBMITTED);
        assertThat(event.getStatusChanges().getLast().getActor()).isEqualTo(event.getActor());
    }

    @Test
    void submitThenAmend_shouldAccumulateStatusChanges() {
        // Given — create and submit (amend requires fulfilments on the stored notification)
        NotificationDto dto = createNotificationDto("GB", "Live cattle");
        dto.setFulfilments(sampleFulfilments());
        String referenceNumber = createDraftReference(dto);

        var submitActor = Map.of(
            "id", "contact-sub-001", "source", "dynamics-contact",
            "userType", "B2C", "displayName", "Alice", "organisationId", "org-001");
        var amendActor = Map.of(
            "id", "contact-sub-002", "source", "dynamics-contact",
            "userType", "B2C", "displayName", "Bob", "organisationId", "org-002");

        submitRequest(referenceNumber)
            .bodyValue(submitActor)
            .exchange().expectStatus().isOk();

        // When — amend
        webClient("NoAuth")
            .post().uri(NOTIFICATION_ENDPOINT + "/{referenceNumber}/amend", referenceNumber)
            .bodyValue(amendActor)
            .exchange().expectStatus().isOk();

        List<OutboxEvent> events = outboxEventRepository.findAll()
            .stream()
            .sorted(java.util.Comparator.comparingLong(OutboxEvent::getAggregateVersion))
            .toList();

        assertThat(events).hasSize(3);
        OutboxEvent amendEvent = events.get(2);
        assertThat(amendEvent.getStatusChanges()).hasSize(3);
        assertThat(amendEvent.getStatusChanges().get(1).getStatus()).isEqualTo(NotificationStatus.SUBMITTED);
        assertThat(amendEvent.getStatusChanges().get(1).getActor().getId()).isEqualTo("contact-sub-001");
        assertThat(amendEvent.getStatusChanges().get(2).getStatus()).isEqualTo(NotificationStatus.AMEND);
        assertThat(amendEvent.getStatusChanges().get(2).getActor().getId()).isEqualTo("contact-sub-002");
    }

    @SuppressWarnings("unchecked")
    private static Object gbnAgIdentifier(OutboxEvent event) {
        Map<String, Object> exchangedDocument =
            (Map<String, Object>) event.getData().get("exchangedDocument");
        return exchangedDocument.get("identifier");
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> gbnAgReferenceDocuments(OutboxEvent event) {
        Map<String, Object> exchangedDocument =
            (Map<String, Object>) event.getData().get("exchangedDocument");
        return (List<Map<String, Object>>) exchangedDocument.get("referenceDocument");
    }

    @SuppressWarnings("unchecked")
    private static Object gbnAgVersionId(OutboxEvent event) {
        Map<String, Object> exchangedDocument =
            (Map<String, Object>) event.getData().get("exchangedDocument");
        return exchangedDocument.get("versionId");
    }

    @Test
    void submit_shouldIncrementAggregateVersion_onSubsequentSubmissions() {
        // Given — create and submit a notification (version 1)
        String referenceNumber = createDraftReference();

        submit(referenceNumber);

        // Reset status to DRAFT so we can submit again (simulates re-submission scenario)
        NotificationAggregate notificationAggregate = NotificationTestSupport.findByReferenceNumber(mongoTemplate, referenceNumber).orElseThrow();
        notificationAggregate.setStatus(NotificationStatus.DRAFT);
        notificationRepository.save(notificationAggregate);

        // When — submit again (version 2)
        submit(referenceNumber);

        // Then — CREATED(v1) + SUBMITTED(v2) + SUBMITTED(v3) with incrementing versions
        List<OutboxEvent> events = outboxEventRepository.findAll()
            .stream()
            .sorted(java.util.Comparator.comparingLong(OutboxEvent::getAggregateVersion))
            .toList();

        assertThat(events).hasSize(3);
        assertThat(events.get(0).getAggregateVersion()).isEqualTo(1L);
        assertThat(events.get(1).getAggregateVersion()).isEqualTo(2L);
        assertThat(events.get(2).getAggregateVersion()).isEqualTo(3L);
    }

    @Test
    void submit_shouldNotWriteOutboxEvent_whenNotificationDoesNotExist() {
        // When
        submitRequest(webClient("NoAuth"), NONEXISTENT_REF, 0L)
            .exchange()
            .expectStatus().isNotFound();

        // Then — no outbox events written
        assertThat(outboxEventRepository.findAll()).isEmpty();
    }

    @Test
    void post_shouldWriteNotificationCreatedEvent_whenCreatingDraftNotification() {
        // When — create a draft notification
        webClient("NoAuth")
            .post().uri(NOTIFICATION_ENDPOINT)
            .bodyValue(SaveNotificationDto.of(createNotificationDto("GB", "Live cattle")))
            .exchange().expectStatus().isOk();

        // Then — NOTIFICATION_CREATED outbox event written at v1
        List<OutboxEvent> events = outboxEventRepository.findAll();
        assertThat(events).hasSize(1);
        assertThat(events.getFirst().getEventType())
            .isEqualTo("uk.gov.defra.imports.notification.NotificationCreated");
        assertThat(events.getFirst().getAggregateVersion()).isEqualTo(1L);
    }

    @Test
    void softDelete_shouldTransitionStatusToDeleted_whenNotificationIsDraft() {
        // Given — create a notification (starts as DRAFT)
        String referenceNumber = createDraftReference();

        // When — soft-delete the notification
        NotificationAggregate result = softDeleteAndRead(referenceNumber);

        // Then — status transitions to DELETED
        assertSoftDeleted(result, referenceNumber);
    }

    @Test
    void softDelete_shouldTransitionStatusToDeleted_whenNotificationIsSubmitted() {
        // Given — create and submit a notification
        String referenceNumber = createDraftReference();

        submit(referenceNumber);

        // When — soft-delete the submitted notification
        NotificationAggregate result = softDeleteAndRead(referenceNumber);

        // Then — status transitions to DELETED
        assertSoftDeleted(result, referenceNumber);
    }

    @Test
    void softDelete_shouldReturn404_whenReferenceNumberDoesNotExist() {
        // When / Then
        webClient("NoAuth")
            .post().uri(NOTIFICATION_ENDPOINT + "/{referenceNumber}/soft-delete", NONEXISTENT_REF)
            .exchange()
            .expectStatus().isNotFound()
            .expectBody()
            .jsonPath("$.status").isEqualTo(404)
            .jsonPath("$.detail").value(
                Matchers.containsString(NONEXISTENT_REF));
    }

    @Test
    void softDelete_shouldBeIdempotent_whenNotificationIsAlreadyDeleted() {
        // Given — create and soft-delete a notification
        String referenceNumber = createDraftReference();

        webClient("NoAuth")
            .post().uri(NOTIFICATION_ENDPOINT + "/{referenceNumber}/soft-delete", referenceNumber)
            .exchange().expectStatus().isOk();

        // When — a repeat soft-delete returns the already-DELETED notification unchanged (REST DELETE idempotency).
        webClient("NoAuth")
            .post().uri(NOTIFICATION_ENDPOINT + "/{referenceNumber}/soft-delete", referenceNumber)
            .exchange()
            .expectStatus().isOk()
            .expectBody(NotificationAggregate.class)
            .value(n -> assertThat(n.getStatus()).isEqualTo(NotificationStatus.DELETED));
    }

    @Test
    void softDelete_shouldWriteNotificationDeletedEvent_whenDraft() {
        // Given — create a DRAFT notification (NOTIFICATION_CREATED at v1)
        String referenceNumber = createDraftReference();

        // When — soft-delete the draft
        webClient("NoAuth")
            .post().uri(NOTIFICATION_ENDPOINT + "/{referenceNumber}/soft-delete", referenceNumber)
            .exchange().expectStatus().isOk();

        // Then — NOTIFICATION_DELETED emitted at v2 (DRAFT never submitted, no versionId)
        List<OutboxEvent> events = outboxEventRepository.findAll().stream()
            .sorted(java.util.Comparator.comparingLong(OutboxEvent::getAggregateVersion))
            .toList();
        assertThat(events).hasSize(2);
        OutboxEvent deleteEvent = events.get(1);
        assertThat(deleteEvent.getEventType())
            .isEqualTo("uk.gov.defra.imports.notification.NotificationDeleted");
        assertThat(deleteEvent.getAggregateVersion()).isEqualTo(2L);
        assertThat(gbnAgVersionId(deleteEvent)).isNull();
    }

    @Test
    void softDelete_shouldWriteNotificationSubmissionDeletedEvent_whenSubmitted() {
        // Given — create and submit (NOTIFICATION_CREATED v1, NOTIFICATION_SUBMITTED v2)
        String referenceNumber = createDraftReference();

        submit(referenceNumber);

        // When — soft-delete the submitted notification
        webClient("NoAuth")
            .post().uri(NOTIFICATION_ENDPOINT + "/{referenceNumber}/soft-delete", referenceNumber)
            .exchange().expectStatus().isOk();

        // Then — NOTIFICATION_SUBMISSION_DELETED emitted at v3, carrying versionId=1
        List<OutboxEvent> events = outboxEventRepository.findAll().stream()
            .sorted(java.util.Comparator.comparingLong(OutboxEvent::getAggregateVersion))
            .toList();
        assertThat(events).hasSize(3);
        OutboxEvent deleteEvent = events.get(2);
        assertThat(deleteEvent.getEventType())
            .isEqualTo("uk.gov.defra.imports.notification.NotificationSubmissionDeleted");
        assertThat(deleteEvent.getAggregateVersion()).isEqualTo(3L);
        assertThat(gbnAgVersionId(deleteEvent)).isEqualTo(1);
    }

    @Test
    void submit_shouldSetVersionIdToOne_onFirstSubmission() {
        // Given — create a notification
        String referenceNumber = createDraftReference();

        // When — submit
        submit(referenceNumber);

        // Then — NOTIFICATION_SUBMITTED carries versionId=1
        OutboxEvent submitEvent = outboxEventRepository.findAll().stream()
            .filter(e -> e.getEventType().endsWith("NotificationSubmitted"))
            .findFirst().orElseThrow();
        assertThat(gbnAgVersionId(submitEvent)).isEqualTo(1);
    }

    @Test
    void submit_shouldIncrementVersionId_onResubmission() {
        // Given — create, submit, force back to DRAFT, submit again
        String referenceNumber = createDraftReference();

        submit(referenceNumber);

        NotificationAggregate notificationAggregate =
            NotificationTestSupport.findByReferenceNumber(mongoTemplate, referenceNumber).orElseThrow();
        notificationAggregate.setStatus(NotificationStatus.DRAFT);
        notificationRepository.save(notificationAggregate);

        // When — resubmit
        submit(referenceNumber);

        // Then — second NOTIFICATION_SUBMITTED carries versionId=2
        List<OutboxEvent> submitEvents = outboxEventRepository.findAll().stream()
            .filter(e -> e.getEventType().endsWith("NotificationSubmitted"))
            .sorted(java.util.Comparator.comparingLong(OutboxEvent::getAggregateVersion))
            .toList();
        assertThat(submitEvents).hasSize(2);
        assertThat(gbnAgVersionId(submitEvents.get(0))).isEqualTo(1);
        assertThat(gbnAgVersionId(submitEvents.get(1))).isEqualTo(2);
    }

    @Test
    void findAllReferenceNumbers_shouldReturnEmptyPage_whenNoNotificationsExist() {
        // When
        ReferenceNumberPageResponse page = findAllReferenceNumbersPage();

        // Then
        assertThat(page.content()).isEmpty();
        assertThat(page.totalElements()).isZero();
        assertThat(page.totalPages()).isZero();
        assertThat(page.page()).isZero();
    }

    @Test
    void findAllReferenceNumbers_shouldPageOnlyReferenceNumbersAcrossPages() {
        // Given — create three notifications; page-size is 2 in integration profile
        String ref1 = createDraftReference();

        String ref2 = createDraftReference(createNotificationDto("IE", "Live sheep"));

        String ref3 = createDraftReference(createNotificationDto("FR", "Live pigs"));

        // When — fetch page 0 + page 1 + page 2
        ReferenceNumberPageResponse page0 = findAllReferenceNumbersPage(0);
        ReferenceNumberPageResponse page1 = findAllReferenceNumbersPage(1);
        ReferenceNumberPageResponse page2 = findAllReferenceNumbersPage(2);

        // Then
        assertThat(page0.totalElements()).isEqualTo(3);
        assertThat(page0.totalPages()).isEqualTo(3);
        assertThat(page0.content()).hasSize(1);
        assertThat(page1.content()).hasSize(1);
        assertThat(page2.content()).hasSize(1);
        assertThat(page0.content().size() + page1.content().size()
            + page2.content().size()).isEqualTo(3);
        
        // All three refs returned across the three pages, no duplicates
        List<String> allReferenceNumbers = Stream.of(page0, page1, page2)
            .map(ReferenceNumberPageResponse::content)
            .flatMap(Collection::stream)
            .toList();
        assertThat(allReferenceNumbers).containsExactlyInAnyOrder(ref1, ref2, ref3);
    }

    @Test
    void findAllReferenceNumbers_shouldReturnEmptyContentForOutOfRangePage() {
        // Given — one notification (page-size 2 ⇒ totalPages 1)
        webClient("NoAuth")
            .post().uri(NOTIFICATION_ENDPOINT)
            .bodyValue(SaveNotificationDto.of(createNotificationDto("GB", "Live cattle")))
            .exchange().expectStatus().isOk();

        // When — request a page beyond the last
        ReferenceNumberPageResponse page = findAllReferenceNumbersPage(5);

        // Then — empty content, but totals still reflect the real data
        assertThat(page.content()).isEmpty();
        assertThat(page.totalElements()).isEqualTo(1);
        assertThat(page.totalPages()).isEqualTo(1);
    }

    @Test
    void delete_shouldCascadeDeleteAccompanyingDocuments_whenNotificationDeleted() {
        // Given — create a notification
        String referenceNumber = createDraftReference(createNotificationDto("FR", "Live pigs"));

        saveClaimedCleanDocument(referenceNumber, "cascade-test-001",
            DocumentType.VETERINARY_HEALTH_CERTIFICATE, "VHC-CASCADE-1",
            LocalDate.parse("2026-09-05"));
        assertThat(accompanyingDocumentRepository.findAllByNotificationReferenceNumber(referenceNumber))
            .hasSize(1);

        // When — delete the notification
        webClient("NoAuth")
            .method(HttpMethod.DELETE).uri(NOTIFICATION_ENDPOINT)
            .header(ADMIN_SECRET_HEADER, VALID_ADMIN_SECRET)
            .header(traceIdHeader, "trace-cascade-001")
            .header("User-Id", "user-cascade-001")
            .bodyValue(List.of(referenceNumber))
            .exchange()
            .expectStatus().isNoContent();

        // Then — notification and its documents are both gone
        assertThat(NotificationTestSupport.findByReferenceNumber(mongoTemplate, referenceNumber)).isEmpty();
        assertThat(accompanyingDocumentRepository.findAllByNotificationReferenceNumber(referenceNumber))
            .isEmpty();
    }

    private ReferenceNumberPageResponse findAllReferenceNumbersPage() {
        return findAllReferenceNumbersPage(0);
    }

    private ReferenceNumberPageResponse findAllReferenceNumbersPage(int page) {
        return webClient("NoAuth")
            .get()
            .uri(NOTIFICATION_ENDPOINT + "/reference-numbers?page=" + page)
            .exchange()
            .expectStatus().isOk()
            .expectBody(ReferenceNumberPageResponse.class)
            .returnResult().getResponseBody();
    }

    private NotificationPageResponse findAllNotificationsPage() {
        return findAllNotificationsPage(1);
    }

    private NotificationPageResponse findAllNotificationsPage(int page) {
        return findAllNotificationsPage(page, null);
    }

    private NotificationPageResponse findAllNotificationsPage(int page, String sort) {
        return findAllNotificationsPage(page, sort, null);
    }

    private NotificationPageResponse findAllNotificationsPage(
        int page, String sort, String referenceNumber) {
        return findAllNotificationsPage(page, sort, referenceNumber, null);
    }

    private NotificationPageResponse findAllNotificationsPage(
        int page, String sort, String referenceNumber, String category) {
        String uri = NOTIFICATION_ENDPOINT + "?page=" + page;
        if (sort != null) {
            uri += "&sort=" + sort;
        }
        if (referenceNumber != null) {
            uri += "&referenceNumber=" + referenceNumber;
        }
        if (category != null) {
            uri += "&category=" + category;
        }
        return webClient("NoAuth")
            .get()
            .uri(uri)
            .exchange()
            .expectStatus().isOk()
            .expectBody(NotificationPageResponse.class)
            .returnResult().getResponseBody();
    }

    private List<NotificationView> findAllNotifications() {
        return findAllNotificationsPage().content();
    }

    private void assertNotificationMappedFields(NotificationAggregate notificationAggregate) {
        assertNotificationMappedFields(notificationAggregate, "REF-001");
    }

    private void assertNotificationMappedFields(NotificationAggregate notificationAggregate, String internalReference) {
        assertThat(notificationAggregate.getNotification().getOrigin())
            .extracting(Origin::getCountryCode, Origin::getRequiresRegionCode, Origin::getInternalReference)
            .containsExactly("GB", "true", internalReference);

        Commodity complement = notificationAggregate.getNotification().getCommodities().getFirst();
        assertThat(complement)
            .extracting(
                Commodity::getName,
                Commodity::getCommodityCode,
                Commodity::getDescription,
                Commodity::getTotalNoOfAnimals,
                Commodity::getTotalNoOfPackages)
            .containsExactly("Live bovine animals", "0102", "Live cattle", 10L, 5);

        Species species = complement.getSpecies().getFirst();
        assertThat(species)
            .extracting(
                Species::getValue,
                Species::getText,
                Species::getNoOfAnimals,
                Species::getNoOfPackages,
                Species::getEarTag,
                Species::getPassport,
                Species::getMicrochip)
            .containsExactly(
                "BOV", "Bovine", 10L, 5, "UK01234567890", "UK0123456700999", "900123456789012");

        assertThat(notificationAggregate.getNotification())
            .extracting(Notification::getReasonForImport, Notification::getCphNumber)
            .containsExactly("PERMANENT", "22/123/4567");

        assertThat(notificationAggregate.getNotification().getAdditionalDetails())
            .extracting(AdditionalDetails::getCertifiedFor, AdditionalDetails::getUnweanedAnimals)
            .containsExactly("HUMAN_CONSUMPTION", "true");

        assertThat(notificationAggregate.getNotification().getTransport())
            .extracting(
                Transport::getPortOfEntry,
                Transport::getArrivalDate,
                Transport::getMeansOfTransport,
                Transport::getTransportIdentification,
                Transport::getTransportDocumentReference,
                Transport::getTransitedCountries)
            .containsExactly(
                "GBFXT",
                LocalDate.parse("2026-04-22"),
                MeansOfTransport.RAILWAY,
                "Train 4471, wagon 12",
                "CIM-CONSIGNMENT-001",
                List.of("FR", "DE"));
    }

    private void assertCopiedNotificationDraft(NotificationAggregate copy, String sourceRef) {
        assertThat(copy).isNotNull();
        assertThat(copy.getReferenceNumber()).isNotEqualTo(sourceRef);
        assertThat(copy.getReferenceNumber()).matches(REF_FORMAT_REGEX);
        assertThat(copy.getStatus()).isEqualTo(NotificationStatus.DRAFT);
        assertThat(copy.getOrganisationId()).isEqualTo(DEFAULT_TRADER_ORG_ID);
    }

    private void assertSourceUnchangedAfterCopy(String sourceRef) {
        NotificationAggregate original = NotificationTestSupport.findByReferenceNumber(mongoTemplate, sourceRef).orElseThrow();
        assertThat(original.getNotification().getOrigin().getInternalReference()).isEqualTo("INTERNAL-DO-NOT-COPY");
        assertThat(original.getNotification().getAdditionalDetails().getUnweanedAnimals()).isEqualTo("yes");
        assertThat(original.getNotification().getTransport().getPortOfEntry()).isEqualTo("GBDVR");
    }

    private void assertAmendableContentMatches(Notification expected, Notification actual) {
        assertThat(actual.getOrigin()).isEqualTo(expected.getOrigin());
        assertThat(actual.getReasonForImport()).isEqualTo(expected.getReasonForImport());
        assertThat(actual.getCommodities()).isEqualTo(expected.getCommodities());
        assertThat(actual.getAdditionalDetails()).isEqualTo(expected.getAdditionalDetails());
        assertThat(actual.getPlaceOfOrigin()).isEqualTo(expected.getPlaceOfOrigin());
        assertThat(actual.getConsignor()).isEqualTo(expected.getConsignor());
        assertThat(actual.getConsignee()).isEqualTo(expected.getConsignee());
        assertThat(actual.getImporter()).isEqualTo(expected.getImporter());
        assertThat(actual.getDestination()).isEqualTo(expected.getDestination());
        assertThat(actual.getCphNumber()).isEqualTo(expected.getCphNumber());
        assertThat(actual.getTransport()).isEqualTo(expected.getTransport());
    }

    @Test
    void getOutboxEvents_shouldReturnEventsInChronologicalOrder() {
        // Given — create and submit a notification (version 1)
        String referenceNumber = createDraftReference();

        submit(referenceNumber);

        // Reset status to DRAFT so we can submit again
        NotificationAggregate notificationAggregate = NotificationTestSupport.findByReferenceNumber(mongoTemplate, referenceNumber).orElseThrow();
        notificationAggregate.setStatus(NotificationStatus.DRAFT);
        notificationRepository.save(notificationAggregate);

        // Submit again (version 2)
        submit(referenceNumber);

        // When
        List<OutboxEvent> events = webClient("NoAuth")
            .get().uri(NOTIFICATION_ENDPOINT + "/{referenceNumber}/outbox-events", referenceNumber)
            .exchange().expectStatus().isOk()
            .expectBodyList(OutboxEvent.class).returnResult()
            .getResponseBody();

        // Then — CREATED(v1) + SUBMITTED(v2) + SUBMITTED(v3) returned in ascending order
        assertThat(events).hasSize(3);
        assertThat(events.get(0).getAggregateVersion()).isEqualTo(1L);
        assertThat(events.get(1).getAggregateVersion()).isEqualTo(2L);
        assertThat(events.get(2).getAggregateVersion()).isEqualTo(3L);
        assertThat(events.get(0).getEventType())
            .isEqualTo("uk.gov.defra.imports.notification.NotificationCreated");
        assertThat(events.get(1).getEventType())
            .isEqualTo("uk.gov.defra.imports.notification.NotificationSubmitted");
    }

    @Test
    void getOutboxEvents_shouldReturnNotificationCreatedEvent_forUnsubmittedDraft() {
        // Given — create a notification but do not submit it
        String referenceNumber = createDraftReference();

        // When
        List<OutboxEvent> events = webClient("NoAuth")
            .get().uri(NOTIFICATION_ENDPOINT + "/{referenceNumber}/outbox-events", referenceNumber)
            .exchange().expectStatus().isOk()
            .expectBodyList(OutboxEvent.class).returnResult()
            .getResponseBody();

        // Then — NOTIFICATION_CREATED is the only event for an unsubmitted draft
        assertThat(events).hasSize(1);
        assertThat(events.getFirst().getEventType())
            .isEqualTo("uk.gov.defra.imports.notification.NotificationCreated");
    }

    @Test
    void copy_shouldCreateNewDraftCarryingTheSourceFulfilmentsPayloadWithEmptyContent() {
        // Given — a source notification with a full set of content fields and a fulfilments payload
        Document fulfilment = fulfilment("FR");
        NotificationDto sourceDto = sourceNotificationWithAllOperators();
        sourceDto.setFulfilments(List.of(fulfilment));

        NotificationAggregate source = webClient("NoAuth")
            .post()
            .uri(NOTIFICATION_ENDPOINT)
            .bodyValue(SaveNotificationDto.of(sourceDto))
            .exchange()
            .expectStatus().isOk()
            .expectBody(NotificationAggregate.class)
            .returnResult().getResponseBody();

        assertThat(source).isNotNull();
        String sourceRef = source.getReferenceNumber();

        // When — copy via the dedicated copy endpoint
        NotificationAggregate copy = webClient("NoAuth")
            .post()
            .uri(uriBuilder -> uriBuilder
                .path(NOTIFICATION_ENDPOINT + "/{referenceNumber}/copy")
                .queryParam("concurrencyToken", source.getConcurrencyToken())
                .build(sourceRef))
            .exchange()
            .expectStatus().isOk()
            .expectBody(NotificationAggregate.class)
            .returnResult().getResponseBody();

        assertCopiedNotificationDraft(copy, sourceRef);
        assertThat(copy.getFulfilments()).containsExactly(fulfilment);
        assertThat(copy.getNotification().getOrigin()).isNull();
        assertThat(copy.getNotification().getCommodities()).isEmpty();
        assertThat(copy.getNotification().getAdditionalDetails()).isNull();
        assertThat(copy.getNotification().getConsignor()).isNull();
        assertThat(copy.getNotification().getTransport()).isNull();

        // Then — the source's own content and fulfilments are unchanged
        assertSourceUnchangedAfterCopy(sourceRef);
        NotificationAggregate original = NotificationTestSupport.findByReferenceNumber(mongoTemplate, sourceRef).orElseThrow();
        assertThat(original.getNotification().getConsignor()).isEqualTo(NotificationTestData.consignors().getFirst());
        assertThat(original.getFulfilments()).containsExactly(fulfilment);
    }

    @Test
    void copy_shouldReturn400_whenSourceNotificationIsDeleted() {
        // Given — create a source notification and capture the version the user's browser
        // would have last seen. Someone else then soft-deletes it.
        NotificationAggregate source = webClient("NoAuth")
            .post().uri(NOTIFICATION_ENDPOINT)
            .bodyValue(SaveNotificationDto.of(createNotificationDto("DE", "Live cattle")))
            .exchange().expectStatus().isOk()
            .expectBody(NotificationAggregate.class).returnResult().getResponseBody();

        webClient("NoAuth")
            .post().uri(NOTIFICATION_ENDPOINT + "/{referenceNumber}/soft-delete", source.getReferenceNumber())
            .exchange().expectStatus().isOk();

        // When — the user with the stale copy clicks copy. 
        // Then — the status guard fires with 400.
        webClient("NoAuth")
            .post()
            .uri(uriBuilder -> uriBuilder
                .path(NOTIFICATION_ENDPOINT + "/{referenceNumber}/copy")
                .queryParam("concurrencyToken", source.getConcurrencyToken())
                .build(source.getReferenceNumber()))
            .exchange()
            .expectStatus().isBadRequest();
    }

    @Test
    void copy_shouldCreateNewDraftFromSubmittedNotification() {
        // Given — create a notification carrying a fulfilments payload and submit it
        Document fulfilment = fulfilment("IE");
        NotificationDto sourceDto = createNotificationDto("IE", "Live cattle");
        sourceDto.setFulfilments(List.of(fulfilment));
        String sourceRef = createDraftReference(sourceDto);

        submit(sourceRef);

        Long submittedVersion = NotificationTestSupport.findByReferenceNumber(mongoTemplate, sourceRef)
            .orElseThrow().getConcurrencyToken();

        // When — copy the submitted notification
        NotificationAggregate copy = webClient("NoAuth")
            .post()
            .uri(uriBuilder -> uriBuilder
                .path(NOTIFICATION_ENDPOINT + "/{referenceNumber}/copy")
                .queryParam("concurrencyToken", submittedVersion)
                .build(sourceRef))
            .exchange()
            .expectStatus().isOk()
            .expectBody(NotificationAggregate.class)
            .returnResult().getResponseBody();

        // Then — copy is a new DRAFT with a different reference number, carrying the source's payload
        assertThat(copy).isNotNull();
        assertThat(copy.getReferenceNumber()).isNotEqualTo(sourceRef);
        assertThat(copy.getReferenceNumber()).matches(REF_FORMAT_REGEX);
        assertThat(copy.getStatus()).isEqualTo(NotificationStatus.DRAFT);
        assertThat(copy.getFulfilments()).containsExactly(fulfilment);
    }

    @Test
    void copy_shouldCreateNewDraftFromThePreAmendFulfilmentsPayload_whenSourceIsAmending() {
        // Given — a submitted notification, amended, whose payload is then changed again
        Document submittedFulfilment = fulfilment("FR");
        Document inProgressFulfilment = fulfilment("DE");
        NotificationDto sourceDto = createNotificationDto("FR", "Live cattle");
        sourceDto.setFulfilments(List.of(submittedFulfilment));
        String referenceNumber = createDraftReference(sourceDto);
        submit(referenceNumber);

        webClient("NoAuth")
            .post().uri(NOTIFICATION_ENDPOINT + "/{referenceNumber}/amend", referenceNumber)
            .exchange().expectStatus().isOk();

        NotificationDto edit = createNotificationDto("FR", "Live cattle");
        edit.setFulfilments(List.of(inProgressFulfilment));
        putWhileAmending(referenceNumber, edit);

        Long amendVersion = currentConcurrencyToken(referenceNumber);

        // When — the amendment is copied
        NotificationAggregate copy = webClient("NoAuth")
            .post()
            .uri(uriBuilder -> uriBuilder
                .path(NOTIFICATION_ENDPOINT + "/{referenceNumber}/copy")
                .queryParam("concurrencyToken", amendVersion)
                .build(referenceNumber))
            .exchange()
            .expectStatus().isOk()
            .expectBody(NotificationAggregate.class)
            .returnResult().getResponseBody();

        // Then — the copy carries the submitted payload, not the edit in progress
        assertThat(copy).isNotNull();
        assertThat(copy.getFulfilments()).containsExactly(submittedFulfilment);
    }

    @Test
    void copy_shouldReturn409StaleConcurrencyToken_whenExpectedTokenDoesNotMatchSource() {
        // Given — source starts at version 0 after POST.
        NotificationAggregate oldVersion = webClient("NoAuth")
            .post().uri(NOTIFICATION_ENDPOINT)
            .bodyValue(SaveNotificationDto.of(createNotificationDto("GB", "Live cattle")))
            .exchange()
            .expectStatus().isOk()
            .expectBody(NotificationAggregate.class).returnResult().getResponseBody();

        // A PUT edit advances the source to version 1.
        NotificationDto newVersion = NotificationDto.builder()
            .referenceNumber(oldVersion.getReferenceNumber())
            .origin(Origin.builder().countryCode("GB").requiresRegionCode("no").internalReference("EDITED").build())
            .commodities(List.of(Commodity.builder().name("Live cattle").build()))
            .concurrencyToken(oldVersion.getConcurrencyToken())
            .build();
        webClient("NoAuth")
            .put().uri(NOTIFICATION_ENDPOINT + "/{referenceNumber}", oldVersion.getReferenceNumber())
            .bodyValue(SaveNotificationDto.of(newVersion))
            .exchange()
            .expectStatus().isOk();

        // When — copy with the stake version 0 (eg in another browser)
        // Then return CONFLICT to prevent non-WYSIWYG copies.
        webClient("NoAuth")
            .post()
            .uri(uriBuilder -> uriBuilder
                .path(NOTIFICATION_ENDPOINT + "/{referenceNumber}/copy")
                .queryParam("concurrencyToken", oldVersion.getConcurrencyToken())
                .build(oldVersion.getReferenceNumber()))
            .exchange()
            .expectStatus().isEqualTo(org.springframework.http.HttpStatus.CONFLICT)
            .expectBody()
            .jsonPath("$.status").isEqualTo(409)
            .jsonPath("$.code").isEqualTo("STALE_CONCURRENCY_TOKEN")
            .jsonPath("$.title").isEqualTo("Stale Concurrency Token");
    }

    @Test
    void copy_shouldReturn404_whenSourceNotificationDoesNotExist() {
        // When / Then
        webClient("NoAuth")
            .post()
            .uri(uriBuilder -> uriBuilder
                .path(NOTIFICATION_ENDPOINT + "/{referenceNumber}/copy")
                .queryParam("concurrencyToken", 0L)
                .build(NONEXISTENT_REF))
            .exchange()
            .expectStatus().isNotFound()
            .expectBody()
            .jsonPath("$.status").isEqualTo(404)
            .jsonPath("$.detail").value(Matchers.containsString(NONEXISTENT_REF));
    }

    @Test
    void copy_shouldWriteNotificationCreatedEvent_forNewNotification() {
        // Given — source notification
        NotificationAggregate source = createAndRead(createNotificationDto("GB", "Live cattle"));

        // When — copy it
        NotificationAggregate copy = copyAndRead(source);

        // Then — NOTIFICATION_CREATED written for the new notification (not for the source)
        List<OutboxEvent> allEvents = outboxEventRepository.findAll();
        List<OutboxEvent> createdEvents = allEvents.stream()
            .filter(e -> e.getEventType().endsWith("NotificationCreated"))
            .toList();
        // One NOTIFICATION_CREATED per notification (source + copy = 2 total)
        assertThat(createdEvents).hasSize(2);
        assertThat(createdEvents).anyMatch(
            e -> e.getAggregateId().equals(OutboxService.buildAggregateId(copy.getReferenceNumber())));
        // Source aggregate has exactly one event (its own NOTIFICATION_CREATED, not a second one from the copy)
        long sourceEventCount = allEvents.stream()
            .filter(e -> e.getAggregateId().equals(OutboxService.buildAggregateId(source.getReferenceNumber())))
            .count();
        assertThat(sourceEventCount).isEqualTo(1);
    }

    @Test
    void copy_shouldStoreTheSourceFulfilmentsPayloadWithEmptyContent_andEmitNotificationCreated_whenSourceIsSubmitted() {
        // Given — a submitted notification whose consignor is a literal copy and carries a fulfilments payload
        Document fulfilment = fulfilment("CH");
        NotificationDto sourceDto = createNotificationDto("CH", "Live cattle");
        sourceDto.setConsignor(literalConsignor());
        sourceDto.setFulfilments(List.of(fulfilment));
        String sourceRef = createDraftReference(sourceDto);
        submitAs(sourceRef, DEFAULT_TRADER_ORG_ID);

        NotificationAggregate source = NotificationTestSupport.findByReferenceNumber(mongoTemplate, sourceRef).orElseThrow();
        Long version = source.getConcurrencyToken();

        // When
        NotificationAggregate copy = webClient("NoAuth")
            .post()
            .uri(uriBuilder -> uriBuilder
                .path(NOTIFICATION_ENDPOINT + "/{referenceNumber}/copy")
                .queryParam("concurrencyToken", version)
                .build(sourceRef))
            .bodyValue(Map.of("organisationId", DEFAULT_TRADER_ORG_ID))
            .exchange().expectStatus().isOk()
            .expectBody(NotificationAggregate.class).returnResult()
            .getResponseBody();

        // Then
        assertThat(copy).isNotNull();
        NotificationAggregate stored = NotificationTestSupport.findByReferenceNumber(mongoTemplate, copy.getReferenceNumber())
            .orElseThrow();
        assertThat(stored.getFulfilments()).containsExactly(fulfilment);
        assertThat(stored.getNotification().getConsignor()).isNull();

        boolean createdEventWritten = outboxEventRepository.findAll().stream()
            .anyMatch(e -> e.getAggregateId().equals(OutboxService.buildAggregateId(copy.getReferenceNumber()))
                && e.getEventType().endsWith("NotificationCreated"));
        assertThat(createdEventWritten).isTrue();
    }

    @Test
    void findFulfilments_shouldReturnFulfilmentView_forExistingNotification() {
        // Given — create a notification carrying a fulfilments payload
        Document fulfilment = new Document("obligationId", "abc").append("value", "42");
        NotificationDto dto = createNotificationDto("GB", "Live cattle");
        dto.setFulfilments(List.of(fulfilment));

        String referenceNumber = createDraftReference(dto);

        // When / Then
        webClient("NoAuth")
            .get().uri(NOTIFICATION_ENDPOINT + "/{referenceNumber}/fulfilments", referenceNumber)
            .exchange()
            .expectStatus().isOk()
            .expectBody()
            .jsonPath("$.referenceNumber").isEqualTo(referenceNumber)
            .jsonPath("$.status").isEqualTo("DRAFT")
            .jsonPath("$.fulfilments[0].obligationId").isEqualTo("abc")
            .jsonPath("$.fulfilments[0].value").isEqualTo("42");
    }

    @Test
    void findFulfilments_shouldReturn404_whenReferenceNumberUnknown() {
        webClient("NoAuth")
            .get().uri(NOTIFICATION_ENDPOINT + "/{referenceNumber}/fulfilments", NONEXISTENT_REF)
            .exchange()
            .expectStatus().isNotFound()
            .expectBody()
            .jsonPath("$.status").isEqualTo(404)
            .jsonPath("$.detail").value(Matchers.containsString(NONEXISTENT_REF));
    }

    @Test
    void findFulfilments_shouldReportAnswersNotDiffering_whenAnAmendmentStarts() {
        String referenceNumber = startAmendment();

        assertThat(answersDifferFromSubmitted(referenceNumber)).isFalse();
    }

    @Test
    void findFulfilments_shouldReportAnswersDiffering_whenANotificationAnswerChangesDuringAmendment() {
        String referenceNumber = startAmendment();

        changeInternalReferenceWhileAmending(referenceNumber);

        assertThat(answersDifferFromSubmitted(referenceNumber)).isTrue();
    }

    @Test
    void findFulfilments_shouldReportAnswersNotDiffering_whenOnlyFulfilmentsChangeDuringAmendment() {
        String referenceNumber = startAmendment();
        NotificationDto fulfilmentsOnlyChange = sourceNotificationWithAllOperators();
        fulfilmentsOnlyChange.setFulfilments(List.of(new Document("obligationId", "edited")));

        putWhileAmending(referenceNumber, fulfilmentsOnlyChange);

        assertThat(answersDifferFromSubmitted(referenceNumber)).isFalse();
    }

    @Test
    void findFulfilments_shouldReportAnswersNotDiffering_whenTheChangedAnswerIsReverted() {
        String referenceNumber = startAmendment();
        changeInternalReferenceWhileAmending(referenceNumber);

        putWhileAmending(referenceNumber, sourceNotificationWithAllOperators());

        assertThat(answersDifferFromSubmitted(referenceNumber)).isFalse();
    }

    @Test
    void submit_shouldSetTheAnswersDifferFlagFalse_whenAnAmendmentIsResubmitted() {
        String referenceNumber = startAmendment();
        changeInternalReferenceWhileAmending(referenceNumber);

        submit(referenceNumber);

        NotificationAggregate resubmitted = NotificationTestSupport.findByReferenceNumber(mongoTemplate, referenceNumber).orElseThrow();
        assertThat(resubmitted.isAnswersDifferFromSubmitted()).isFalse();
    }

    @Test
    void cancelAmend_shouldReportAnswersNotDiffering_whenAChangedAmendmentIsCancelled() {
        String referenceNumber = startAmendment();
        changeInternalReferenceWhileAmending(referenceNumber);
        assertThat(answersDifferFromSubmitted(referenceNumber)).isTrue();

        webClient("NoAuth")
            .post().uri(NOTIFICATION_ENDPOINT + "/{referenceNumber}/cancel-amend", referenceNumber)
            .exchange().expectStatus().isOk();

        assertThat(answersDifferFromSubmitted(referenceNumber)).isFalse();
    }

    @Test
    void findFulfilments_shouldReportAnswersNotDiffering_forADraft() {
        String referenceNumber = createDraftReference();

        assertThat(answersDifferFromSubmitted(referenceNumber)).isFalse();
    }

    @Test
    void findFulfilments_shouldReportAnswersNotDiffering_forASubmittedNotification() {
        String referenceNumber = createAndSubmitNotificationWithFullContent();

        assertThat(answersDifferFromSubmitted(referenceNumber)).isFalse();
    }

    @Test
    void findFulfilments_shouldReportAnswersNotDiffering_whenTheStoredNotificationHasNoRecordOfIt() {
        String referenceNumber = createAndSubmitNotificationWithFullContent();
        NotificationTestSupport.unsetStoredField(mongoTemplate, referenceNumber, "answersDifferFromSubmitted");

        assertThat(NotificationTestSupport.storedDocument(mongoTemplate, referenceNumber))
            .doesNotContainKey("answersDifferFromSubmitted");
        assertThat(answersDifferFromSubmitted(referenceNumber)).isFalse();
    }

    @Test
    void put_shouldReturn409StaleConcurrencyToken_whenTokenIsStale() {
        // Given a notification with a version that has been progressed by an update.
        String ref = createDraftReference();
        Long staleVersion = currentConcurrencyToken(ref);

        NotificationDto firstEdit = NotificationDto.builder()
            .referenceNumber(ref)
            .origin(Origin.builder().countryCode("GB").requiresRegionCode("no").internalReference("FIRST").build())
            .commodities(List.of(Commodity.builder().name("Live cattle").build()))
            .concurrencyToken(staleVersion)
            .build();
        webClient("NoAuth")
            .put().uri(NOTIFICATION_ENDPOINT + "/{referenceNumber}", ref)
            .bodyValue(SaveNotificationDto.of(firstEdit))
            .exchange()
            .expectStatus().isOk();

        // When — a second PUT is attempted using the stale version
        NotificationDto staleEdit = NotificationDto.builder()
            .referenceNumber(ref)
            .origin(Origin.builder().countryCode("GB").requiresRegionCode("no").internalReference("STALE").build())
            .commodities(List.of(Commodity.builder().name("Live cattle").build()))
            .concurrencyToken(staleVersion)
            .build();

        // Then — the update is rejected with 409 STALE_CONCURRENCY_TOKEN
        webClient("NoAuth")
            .put().uri(NOTIFICATION_ENDPOINT + "/{referenceNumber}", ref)
            .bodyValue(SaveNotificationDto.of(staleEdit))
            .exchange()
            .expectStatus().isEqualTo(org.springframework.http.HttpStatus.CONFLICT)
            .expectBody()
            .jsonPath("$.status").isEqualTo(409)
            .jsonPath("$.code").isEqualTo("STALE_CONCURRENCY_TOKEN")
            .jsonPath("$.title").isEqualTo("Stale Concurrency Token");

        // And the stored notification reflects the first PUT's write, not the stale one.
        NotificationAggregate stored = NotificationTestSupport.findByReferenceNumber(mongoTemplate, ref).orElseThrow();
        assertThat(stored.getNotification().getOrigin().getInternalReference()).isEqualTo("FIRST");
    }

    @Test
    void submit_shouldReturn409StaleConcurrencyToken_whenNotificationChangedSinceTokenWasRead() {
        // Given — the submitter read the notification at its created version
        String ref = createDraftReference();
        Long reviewedToken = currentConcurrencyToken(ref);

        // And another tab or user then edits it
        webClient("NoAuth")
            .put().uri(NOTIFICATION_ENDPOINT + "/{referenceNumber}", ref)
            .bodyValue(SaveNotificationDto.of(NotificationDto.builder()
                .referenceNumber(ref)
                .origin(Origin.builder().countryCode("GB").requiresRegionCode("no").internalReference("EDITED").build())
                .commodities(List.of(Commodity.builder().name("Live cattle").build()))
                .concurrencyToken(reviewedToken)
                .build()))
            .exchange()
            .expectStatus().isOk();
        long eventsBeforeSubmit = outboxEventRepository.count();

        // When — submit at the token the submitter read
        webClient("NoAuth")
            .post()
            .uri(uriBuilder -> uriBuilder
                .path(NOTIFICATION_ENDPOINT + "/{referenceNumber}/submit")
                .queryParam("concurrencyToken", reviewedToken)
                .build(ref))
            .exchange()
            .expectStatus().isEqualTo(org.springframework.http.HttpStatus.CONFLICT)
            .expectBody()
            .jsonPath("$.status").isEqualTo(409)
            .jsonPath("$.code").isEqualTo("STALE_CONCURRENCY_TOKEN");

        // Then — it stays a draft and no submission event is written
        NotificationAggregate stored = NotificationTestSupport.findByReferenceNumber(mongoTemplate, ref).orElseThrow();
        assertThat(stored.getStatus()).isEqualTo(NotificationStatus.DRAFT);
        assertThat(stored.getSubmittedAt()).isNull();
        assertThat(outboxEventRepository.count()).isEqualTo(eventsBeforeSubmit);
    }

    @Test
    void submit_shouldReturn400_whenConcurrencyTokenMissing() {
        // Given — a draft notification
        String ref = createDraftReference();
        long eventsBeforeSubmit = outboxEventRepository.count();

        // When — submit without a concurrency token
        webClient("NoAuth")
            .post().uri(NOTIFICATION_ENDPOINT + "/{referenceNumber}/submit", ref)
            .exchange()
            .expectStatus().isBadRequest()
            .expectHeader().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON)
            .expectBody()
            .jsonPath("$.errors.concurrencyToken").exists();

        // Then — it stays a draft and no submission event is written
        assertThat(NotificationTestSupport.findByReferenceNumber(mongoTemplate, ref).orElseThrow().getStatus())
            .isEqualTo(NotificationStatus.DRAFT);
        assertThat(outboxEventRepository.count()).isEqualTo(eventsBeforeSubmit);
    }

    @Test
    void traderRequests_shouldRejectMissingOrganisationHeader() {
        webClient("NoAuth")
            .mutate()
            .defaultHeaders(headers -> headers.remove(TraderOrganisationHeaderFilter.ORGANISATION_ID_HEADER))
            .build()
            .post()
            .uri(NOTIFICATION_ENDPOINT)
            .bodyValue(SaveNotificationDto.of(createNotificationDto("GB", "Live cattle")))
            .exchange()
            .expectStatus().isBadRequest()
            .expectBody()
            .jsonPath("$.detail")
            .value(Matchers.containsString(TraderOrganisationHeaderFilter.ORGANISATION_ID_HEADER));
    }

    @Test
    void organisationScope_shouldHideNotificationFromOtherOrganisation() {
        NotificationDto dto = createNotificationDto("GB", "Live cattle");
        dto.setFulfilments(sampleFulfilments());
        String referenceNumber = createNotificationAs(dto, DEFAULT_TRADER_ORG_ID);
        String ownerCountryCode = "GB";

        submitAs(referenceNumber, DEFAULT_TRADER_ORG_ID);

        webClient("NoAuth", DEFAULT_TRADER_ORG_ID)
            .post()
            .uri(NOTIFICATION_ENDPOINT + "/{referenceNumber}/amend", referenceNumber)
            .exchange()
            .expectStatus().isOk();

        webClient("NoAuth", OTHER_ORG_ID)
            .get()
            .uri(NOTIFICATION_ENDPOINT)
            .exchange()
            .expectStatus().isOk()
            .expectBody(NotificationPageResponse.class)
            .value(page -> assertThat(page.content()).isEmpty());

        webClient("NoAuth", OTHER_ORG_ID)
            .get()
            .uri(NOTIFICATION_ENDPOINT + "?referenceNumber={referenceNumber}", referenceNumber)
            .exchange()
            .expectStatus().isOk()
            .expectBody(NotificationPageResponse.class)
            .value(page -> assertThat(page.content()).isEmpty());

        webClient("NoAuth", OTHER_ORG_ID)
            .post()
            .uri(NOTIFICATION_ENDPOINT + "/{referenceNumber}/amend", referenceNumber)
            .exchange()
            .expectStatus().isNotFound();

        Long concurrencyToken = currentConcurrencyToken(referenceNumber);

        webClient("NoAuth", OTHER_ORG_ID)
            .put()
            .uri(NOTIFICATION_ENDPOINT + "/{referenceNumber}", referenceNumber)
            .bodyValue(SaveNotificationDto.of(
                NotificationDto.builder().concurrencyToken(concurrencyToken).build()))
            .exchange()
            .expectStatus().isNotFound();

        submitRequest(webClient("NoAuth", OTHER_ORG_ID), referenceNumber, concurrencyToken)
            .exchange()
            .expectStatus().isNotFound();

        webClient("NoAuth", OTHER_ORG_ID)
            .post()
            .uri(uriBuilder -> uriBuilder
                .path(NOTIFICATION_ENDPOINT + "/{referenceNumber}/copy")
                .queryParam("concurrencyToken", concurrencyToken)
                .build(referenceNumber))
            .exchange()
            .expectStatus().isNotFound();

        webClient("NoAuth", OTHER_ORG_ID)
            .post()
            .uri(NOTIFICATION_ENDPOINT + "/{referenceNumber}/cancel-amend", referenceNumber)
            .exchange()
            .expectStatus().isNotFound();

        webClient("NoAuth", OTHER_ORG_ID)
            .post()
            .uri(NOTIFICATION_ENDPOINT + "/{referenceNumber}/soft-delete", referenceNumber)
            .exchange()
            .expectStatus().isNotFound();

        NotificationAggregate unchanged =
            NotificationTestSupport.findByReferenceNumber(mongoTemplate, referenceNumber).orElseThrow();
        assertThat(unchanged.getStatus()).isEqualTo(NotificationStatus.AMEND);
        assertThat(unchanged.getOrganisationId()).isEqualTo(DEFAULT_TRADER_ORG_ID);
        assertThat(unchanged.getNotification().getOrigin().getCountryCode()).isEqualTo(ownerCountryCode);
    }

    @Test
    void organisationScope_post_shouldTakeOrganisationFromHeader_notBodyActor() {
        NotificationDto dto = createNotificationDto("FR", "Live cattle");
        SaveNotificationDto body = SaveNotificationDto.builder()
            .notification(dto)
            .actor(uk.gov.defra.trade.imports.animals.notification.ActorRequest.builder()
                .organisationId(OTHER_ORG_ID)
                .build())
            .build();

        NotificationAggregate created = webClient("NoAuth", DEFAULT_TRADER_ORG_ID)
            .post()
            .uri(NOTIFICATION_ENDPOINT)
            .bodyValue(body)
            .exchange()
            .expectStatus().isOk()
            .expectBody(NotificationAggregate.class)
            .returnResult()
            .getResponseBody();

        assertThat(created.getOrganisationId()).isEqualTo(DEFAULT_TRADER_ORG_ID);
    }

    @Test
    void organisationScope_shouldReturn403ForFulfilmentsWhenOrganisationDiffers() {
        NotificationDto dto = createNotificationDto("GB", "Live cattle");
        dto.setFulfilments(sampleFulfilments());
        String referenceNumber = createNotificationAs(dto, DEFAULT_TRADER_ORG_ID);

        submitAs(referenceNumber, DEFAULT_TRADER_ORG_ID);

        webClient("NoAuth", OTHER_ORG_ID)
            .get()
            .uri(NOTIFICATION_ENDPOINT + "/{referenceNumber}/fulfilments", referenceNumber)
            .exchange()
            .expectStatus().isForbidden();
    }

    private Long currentConcurrencyToken(String referenceNumber) {
        return NotificationTestSupport.findByReferenceNumber(mongoTemplate, referenceNumber).orElseThrow().getConcurrencyToken();
    }

    private String createAndSubmitNotificationWithFullContent() {
        String referenceNumber = createDraftReference(sourceNotificationWithAllOperators());

        submit(referenceNumber);

        return referenceNumber;
    }

    private NotificationDto createNotificationDto(String countryCode, String commodity) {
        Origin origin = Origin.builder().build();
        origin.setCountryCode(countryCode);

        return NotificationDto.builder()
            .origin(origin)
            .commodities(List.of(Commodity.builder().name(commodity).build()))
            .build();
    }

    /** The consignor as the frontend stores it: a literal copy of the picked address. */
    private static ConsignmentParty literalConsignor() {
        return ConsignmentParty.builder()
            .name("Astra Rosales")
            .phone("+41 22 000 0000")
            .email("astra@example.com")
            .address(Address.builder()
                .addressLine1("43 East Hague Extension")
                .townOrCity("Vernier")
                .postcode("30055")
                .countryCode("CH")
                .build())
            .build();
    }

    private String createNotificationWithLiteralConsignor() {
        NotificationDto dto = createNotificationDto("CH", "Live cattle");
        dto.setConsignor(literalConsignor());
        return createDraftReference(dto);
    }

    private void submitAs(String referenceNumber, String organisationId) {
        submitRequest(webClient("NoAuth", organisationId), referenceNumber, currentConcurrencyToken(referenceNumber))
            .exchange().expectStatus().isOk();
    }

    private String createNotificationAs(NotificationDto dto, String organisationId) {
        return createNotificationWith(webClient("NoAuth", organisationId), dto).getReferenceNumber();
    }

    private NotificationAggregate createNotificationWith(WebTestClient client, NotificationDto dto) {
        return client
            .post().uri(NOTIFICATION_ENDPOINT)
            .bodyValue(SaveNotificationDto.of(dto))
            .exchange().expectStatus().isOk()
            .expectBody(NotificationAggregate.class).returnResult().getResponseBody();
    }

    private OutboxEvent submittedOutboxEvent() {
        return outboxEventRepository.findAll().stream()
            .filter(e -> e.getEventType().endsWith("NotificationSubmitted"))
            .findFirst()
            .orElseThrow(() -> new AssertionError("No NotificationSubmitted event found"));
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> outboxConsignorParty(OutboxEvent event) {
        Map<String, Object> consignment =
            (Map<String, Object>) event.getData().get("specifiedConsignment");
        return (Map<String, Object>) consignment.get("consignorParty");
    }

    private NotificationDto notificationDtoWithArrivalDate(String countryCode, LocalDate arrivalDate) {
        return NotificationDto.builder()
            .origin(Origin.builder().countryCode(countryCode).build())
            .commodities(List.of(Commodity.builder().name("Live animals").build()))
            .transport(Transport.builder().arrivalDate(arrivalDate).build())
            .build();
    }

    private NotificationDto notificationDtoWithTransportButNoArrivalDate(String countryCode) {
        return NotificationDto.builder()
            .origin(Origin.builder().countryCode(countryCode).build())
            .commodities(List.of(Commodity.builder().name("Live animals").build()))
            .transport(Transport.builder().portOfEntry("GBFXT").build())
            .build();
    }

    private List<Document> sampleFulfilments() {
        return List.of(new Document("obligationId", "it-obligation").append("value", "1"));
    }

    private static final String FULFILMENT_OBLIGATION_ID = "a01b2c3d-4e5f-4a6b-8c7d-9e0f1a2b3c4d";

    private static Document fulfilment(String obligationId, String value) {
        return new Document("obligationId", obligationId).append("value", value);
    }

    private static Document fulfilment(String value) {
        return fulfilment(FULFILMENT_OBLIGATION_ID, value);
    }

    private NotificationDto sourceNotificationWithAllOperators() {
        Commodity complement = Commodity.builder()
            .name("Live bovine animals")
            .totalNoOfAnimals(10L)
            .totalNoOfPackages(5)
            .species(List.of(NotificationTestData.species()))
            .build();
        return NotificationDto.builder()
            .origin(Origin.builder().countryCode("DE").requiresRegionCode("yes").internalReference("INTERNAL-DO-NOT-COPY").build())
            .commodities(List.of(complement))
            .reasonForImport("internalMarket")
            .additionalDetails(new AdditionalDetails("Breeding", "yes"))
            .placeOfOrigin(NotificationTestData.placesOfOrigin().getFirst())
            .consignor(NotificationTestData.consignors().getFirst())
            .consignee(NotificationTestData.consignees().getFirst())
            .importer(NotificationTestData.importers().getFirst())
            .destination(NotificationTestData.destinations().getFirst())
            .cphNumber("12/345/6789")
            .transport(Transport.builder()
                .portOfEntry("GBDVR")
                .arrivalDate(LocalDate.parse("2026-06-01"))
                .build())
            .fulfilments(sampleFulfilments())
            .build();
    }

    private LocalDate extractArrivalDate(NotificationView notification) {
        if (notification.getTransport() == null) {
            return null;
        }
        return notification.getTransport().getArrivalDate();
    }

    private String startAmendment() {
        String referenceNumber = createAndSubmitNotificationWithFullContent();
        webClient("NoAuth")
            .post().uri(NOTIFICATION_ENDPOINT + "/{referenceNumber}/amend", referenceNumber)
            .exchange().expectStatus().isOk();
        return referenceNumber;
    }

    private void putWhileAmending(String referenceNumber, NotificationDto dto) {
        dto.setReferenceNumber(referenceNumber);
        dto.setConcurrencyToken(currentConcurrencyToken(referenceNumber));
        webClient("NoAuth")
            .put().uri(NOTIFICATION_ENDPOINT + "/{referenceNumber}", referenceNumber)
            .bodyValue(SaveNotificationDto.of(dto))
            .exchange().expectStatus().isOk();
    }

    private void changeInternalReferenceWhileAmending(String referenceNumber) {
        NotificationDto internalReferenceChange = sourceNotificationWithAllOperators();
        internalReferenceChange.getOrigin().setInternalReference("EDITED-REF");
        putWhileAmending(referenceNumber, internalReferenceChange);
    }

    private boolean answersDifferFromSubmitted(String referenceNumber) {
        Map<?, ?> fulfilmentsView = webClient("NoAuth")
            .get().uri(NOTIFICATION_ENDPOINT + "/{referenceNumber}/fulfilments", referenceNumber)
            .exchange()
            .expectStatus().isOk()
            .expectBody(Map.class)
            .returnResult()
            .getResponseBody();
        assertThat(fulfilmentsView).isNotNull();
        assertThat(fulfilmentsView.get("answersDifferFromSubmitted")).isInstanceOf(Boolean.class);
        return (Boolean) fulfilmentsView.get("answersDifferFromSubmitted");
    }

    @Test
    void post_shouldStoreTheCategoryAtTheRootOfTheRecord() {
        NotificationAggregate germinal = createInCategory(NotificationCategory.GERMINAL_PRODUCTS);
        NotificationAggregate live = createInCategory(NotificationCategory.LIVE_ANIMALS);

        assertThat(storedCategory(germinal.getReferenceNumber())).isEqualTo("GERMINAL_PRODUCTS");
        assertThat(storedCategory(live.getReferenceNumber())).isEqualTo("LIVE_ANIMALS");
        assertThat(germinal.getCategory()).isEqualTo(NotificationCategory.GERMINAL_PRODUCTS);
    }

    @Test
    void writes_shouldLeaveTheStoredCategoryAsItWasCreated() {
        String referenceNumber = createInCategory(NotificationCategory.GERMINAL_PRODUCTS).getReferenceNumber();

        NotificationDto replacement = sourceNotificationWithAllOperators();
        replacement.setCategory(NotificationCategory.LIVE_ANIMALS);
        putWhileAmending(referenceNumber, replacement);
        assertThat(storedCategory(referenceNumber)).isEqualTo("GERMINAL_PRODUCTS");

        submit(referenceNumber);
        assertThat(storedCategory(referenceNumber)).isEqualTo("GERMINAL_PRODUCTS");

        webClient("NoAuth")
            .post().uri(NOTIFICATION_ENDPOINT + "/{referenceNumber}/amend", referenceNumber)
            .exchange().expectStatus().isOk();
        assertThat(storedCategory(referenceNumber)).isEqualTo("GERMINAL_PRODUCTS");

        webClient("NoAuth")
            .post().uri(NOTIFICATION_ENDPOINT + "/{referenceNumber}/cancel-amend", referenceNumber)
            .exchange().expectStatus().isOk();
        assertThat(storedCategory(referenceNumber)).isEqualTo("GERMINAL_PRODUCTS");
    }

    @Test
    void copy_shouldKeepTheSourceCategory() {
        NotificationAggregate source = createInCategory(NotificationCategory.GERMINAL_PRODUCTS);

        NotificationAggregate copy = copyAndRead(source);

        assertThat(storedCategory(copy.getReferenceNumber())).isEqualTo("GERMINAL_PRODUCTS");
    }

    @Test
    void findFulfilments_shouldReturnTheCategoryAndCountARecordWithNoneAsLiveAnimals() {
        String germinalReference = createInCategory(NotificationCategory.GERMINAL_PRODUCTS).getReferenceNumber();
        String uncategorisedReference = createDraftReference();

        assertThat(storedCategory(uncategorisedReference)).isNull();
        assertThat(fulfilmentsCategory(germinalReference)).isEqualTo("germinal-products");
        assertThat(fulfilmentsCategory(uncategorisedReference)).isEqualTo("live-animals");
    }

    @Test
    void save_shouldSaveAndSubmitARecordWithNoCategoryAsLiveAnimals() {
        String referenceNumber = createDraftReference();

        NotificationDto replacement = sourceNotificationWithAllOperators();
        putWhileAmending(referenceNumber, replacement);
        submit(referenceNumber);

        assertThat(fulfilmentsCategory(referenceNumber)).isEqualTo("live-animals");
        assertThat(findNotificationsIn("live-animals", null).content())
            .extracting(NotificationView::getReferenceNumber).containsExactly(referenceNumber);
        assertThat(findAllNotificationsPage().content())
            .extracting(NotificationView::getStatus).containsExactly(NotificationStatus.SUBMITTED);
    }

    @Test
    void findAll_shouldListEachCategoryOnItsOwn() {
        String germinalReference = createInCategory(NotificationCategory.GERMINAL_PRODUCTS).getReferenceNumber();
        String liveReference = createInCategory(NotificationCategory.LIVE_ANIMALS).getReferenceNumber();
        String uncategorisedReference = createDraftReference();

        assertThat(findNotificationsIn("germinal-products", null).content())
            .extracting(NotificationView::getReferenceNumber).containsExactly(germinalReference);
        assertThat(findNotificationsIn("live-animals", null).content())
            .extracting(NotificationView::getReferenceNumber)
            .containsExactlyInAnyOrder(liveReference, uncategorisedReference);
        assertThat(findAllNotificationsPage().content())
            .extracting(NotificationView::getReferenceNumber)
            .containsExactlyInAnyOrder(liveReference, uncategorisedReference);
        assertThat(findNotificationsIn("live-animals", germinalReference).content()).isEmpty();
        assertThat(findNotificationsIn("germinal-products", germinalReference).content()).hasSize(1);
    }

    @Test
    void findAll_shouldRefuseAnUnknownCategory() {
        webClient("NoAuth")
            .get().uri(NOTIFICATION_ENDPOINT + "?category=plants")
            .exchange()
            .expectStatus().isBadRequest();
    }

    @Test
    void post_shouldRefuseAnUnknownCategory() {
        webClient("NoAuth")
            .post().uri(NOTIFICATION_ENDPOINT)
            .bodyValue(Map.of("notification", Map.of("category", "plants")))
            .exchange()
            .expectStatus().isBadRequest();
    }

    @Test
    void post_shouldWriteTheSameCreatedEventEnvelopeForEachCategory() {
        createInCategory(NotificationCategory.GERMINAL_PRODUCTS);
        createInCategory(NotificationCategory.LIVE_ANIMALS);

        List<OutboxEvent> events = outboxEventRepository.findAll();

        assertThat(events).hasSize(2);
        assertThat(envelopeKeys(events.get(0))).isEqualTo(envelopeKeys(events.get(1)));
        assertThat(events).allSatisfy(event -> {
            assertThat(event.getAggregateType()).isEqualTo("Notification");
            assertThat(event.getSubType()).isEqualTo("GBN-AG");
            assertThat(event.getAggregateVersion()).isEqualTo(1L);
            assertThat(event.getEventId()).isNotNull();
            assertThat(event.getAggregateId()).isNotNull();
            assertThat(event.getTimestamp()).isNotNull();
            assertThat(event.getMetadata()).isNotNull();
            assertThat(event.getStatusChanges()).hasSize(1);
        });
    }

    @Test
    void post_shouldReadBackAGerminalNotificationsQuantityPackagesWeightAndTemperature() {
        NotificationAggregate saved = createGerminalWithQuantities();

        List<Commodity> commodities = saved.getNotification().getCommodities();

        assertThat(commodities).extracting(Commodity::getTemperature).containsExactly("chilled", "chilled");
        Species semen = commodities.getFirst().getSpecies().getFirst();
        assertThat(semen.getQuantity()).isEqualTo(40);
        assertThat(semen.getNoOfPackages()).isEqualTo(2);
        assertThat(semen.getTotalGrossWeight()).isEqualByComparingTo("24.50");
        assertThat(semen.getTotalGrossWeight().scale()).isEqualTo(2);
    }

    @Test
    void submit_shouldPublishAGerminalNotificationAsAGbnAgSubmittedEventWithEachSpeciesQuantityAsItsTradeLineQuantity() {
        String referenceNumber = createGerminalWithQuantities().getReferenceNumber();

        submit(referenceNumber);

        OutboxEvent event = submittedOutboxEvent();
        assertThat(event.getSubType()).isEqualTo("GBN-AG");
        assertThat(event.getEventType()).isEqualTo("uk.gov.defra.imports.notification.NotificationSubmitted");
        assertThat(event.getAggregateVersion()).isEqualTo(2L);
        assertThat(gbnAgTradeLineQuantities(event)).containsExactly(40L, 7L);
    }

    @Test
    void submit_shouldPublishATradeLineQuantityAboveTheLargestInteger() {
        NotificationDto dto = createNotificationDto("GB", "Germinal products");
        dto.setCategory(NotificationCategory.GERMINAL_PRODUCTS);
        dto.setCommodities(NotificationTestData.germinalCommodityOfAnimals(3_000_000_000L));
        String referenceNumber = createAndRead(dto).getReferenceNumber();

        submit(referenceNumber);

        assertThat(gbnAgTradeLineQuantities(submittedOutboxEvent())).containsExactly(3_000_000_000L);
    }

    @Test
    void save_shouldKeepANumberOfAnimalsUpToTheLargestLongExactly() {
        String referenceNumber = createDraftReference();
        String largestLong = String.valueOf(Long.MAX_VALUE);

        saveRawAndReadStoredNotification(referenceNumber, Map.of("commodities", List.of(Map.of(
            "name", "Live cattle",
            "totalNoOfAnimals", largestLong,
            "species", List.of(Map.of("value", "BOV", "noOfAnimals", largestLong))))));

        Commodity commodity = NotificationTestSupport.findByReferenceNumber(mongoTemplate, referenceNumber)
            .orElseThrow().getNotification().getCommodities().getFirst();
        assertThat(commodity.getTotalNoOfAnimals()).isEqualTo(Long.MAX_VALUE);
        assertThat(commodity.getSpecies().getFirst().getNoOfAnimals()).isEqualTo(Long.MAX_VALUE);
    }

    @Test
    @SuppressWarnings("unchecked")
    void save_shouldKeepAGerminalSpeciesIdentificationAnswersWithDateOnlyDates() {
        String referenceNumber = createDraftReference();

        Document storedNotification = saveRawAndReadStoredNotification(referenceNumber, Map.of("commodities", List.of(Map.of(
            "name", "05111000",
            "species", List.of(Map.of(
                "value", "1148346",
                "donorNameOrId", "Donor-7731",
                "collectionDate", "2026-03-27",
                "productionDate", "2026-04-02",
                "identificationMark", "MARK-5521"))))));

        Species storedSpecies = NotificationTestSupport.findByReferenceNumber(mongoTemplate, referenceNumber)
            .orElseThrow().getNotification().getCommodities().getFirst().getSpecies().getFirst();
        assertThat(storedSpecies)
            .extracting(Species::getDonorNameOrId, Species::getCollectionDate, Species::getProductionDate,
                Species::getIdentificationMark)
            .containsExactly("Donor-7731", LocalDate.parse("2026-03-27"), LocalDate.parse("2026-04-02"), "MARK-5521");
        Document rawSpecies = ((List<Document>) storedNotification.getList("commodities", Document.class)
            .getFirst().get("species")).getFirst();
        assertThat(rawSpecies.get("collectionDate")).isEqualTo("2026-03-27");
        assertThat(rawSpecies.get("productionDate")).isEqualTo("2026-04-02");
    }

    @SuppressWarnings("unchecked")
    private static List<Long> gbnAgTradeLineQuantities(OutboxEvent event) {
        Map<String, Object> consignment = (Map<String, Object>) event.getData().get("specifiedConsignment");
        List<Map<String, Object>> items = (List<Map<String, Object>>) consignment.get("includedConsignmentItem");
        return items.stream()
            .flatMap(item -> ((List<Map<String, Object>>) item.get("includedTradeLineItem")).stream())
            .map(line -> ((List<Map<String, Object>>) line.get("specifiedLineTradeDelivery")).getFirst())
            .map(delivery -> ((Number) ((Map<String, Object>) delivery.get("productUnitQuantity")).get("content")).longValue())
            .toList();
    }

    private NotificationAggregate createGerminalWithQuantities() {
        NotificationDto dto = createNotificationDto("GB", "Germinal products");
        dto.setCategory(NotificationCategory.GERMINAL_PRODUCTS);
        dto.setCommodities(NotificationTestData.germinalCommodities());
        return createAndRead(dto);
    }

    private List<String> envelopeKeys(OutboxEvent event) {
        return objectMapper
            .convertValue(event, new TypeReference<Map<String, Object>>() { })
            .keySet().stream().sorted().toList();
    }

    private NotificationAggregate createInCategory(NotificationCategory category) {
        NotificationDto dto = createNotificationDto("GB", "Live cattle");
        dto.setCategory(category);
        return createAndRead(dto);
    }

    private String storedCategory(String referenceNumber) {
        return NotificationTestSupport.storedDocument(mongoTemplate, referenceNumber).getString("category");
    }

    private String fulfilmentsCategory(String referenceNumber) {
        Map<?, ?> view = webClient("NoAuth")
            .get().uri(NOTIFICATION_ENDPOINT + "/{referenceNumber}/fulfilments", referenceNumber)
            .exchange().expectStatus().isOk()
            .expectBody(Map.class).returnResult().getResponseBody();
        return (String) view.get("category");
    }

    private NotificationPageResponse findNotificationsIn(String category, String referenceNumber) {
        return findAllNotificationsPage(1, null, referenceNumber, category);
    }

}
