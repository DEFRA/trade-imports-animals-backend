package uk.gov.defra.trade.imports.animals.integration;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.time.LocalDate;
import java.util.Collection;
import java.util.List;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import org.hamcrest.Matchers;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpMethod;
import org.springframework.test.web.reactive.server.WebTestClient;
import uk.gov.defra.trade.imports.animals.accompanyingdocument.DocumentType;
import uk.gov.defra.trade.imports.animals.accompanyingdocument.ScanStatus;
import uk.gov.defra.trade.imports.animals.accompanyingdocument.UploadSessionRepository;
import uk.gov.defra.trade.imports.animals.audit.Action;
import uk.gov.defra.trade.imports.animals.audit.Audit;
import uk.gov.defra.trade.imports.animals.audit.AuditRepository;
import uk.gov.defra.trade.imports.animals.audit.Result;
import uk.gov.defra.trade.imports.animals.notification.NotificationAggregate;
import uk.gov.defra.trade.imports.animals.notification.NotificationRepository;
import uk.gov.defra.trade.imports.animals.notification.NotificationStatus;
import uk.gov.defra.trade.imports.animals.notification.NotificationTestSupport;
import uk.gov.defra.trade.imports.animals.notification.NotificationView;
import uk.gov.defra.trade.imports.animals.notification.ReferenceNumberPageResponse;
import uk.gov.defra.trade.imports.animals.notification.SaveNotificationDto;
import uk.gov.defra.trade.imports.animals.outbox.OutboxEvent;
import uk.gov.defra.trade.imports.animals.outbox.OutboxEventRepository;

/**
 * The notification endpoints only the administration service calls, end to end:
 * the hard delete, the clear, the reference-number listing and the outbox-event listing.
 */
class AdminNotificationIT extends IntegrationBase {

    private static final String ADMIN_SECRET_HEADER = "Trade-Imports-Animals-Admin-Secret";
    private static final String VALID_ADMIN_SECRET = "test-admin-secret";
    private static final String NONEXISTENT_REF = "GBN-AG-00-000000";

    @Autowired
    private NotificationRepository notificationRepository;

    @Autowired
    private AuditRepository auditRepository;

    @Autowired
    private UploadSessionRepository uploadSessionRepository;

    @Autowired
    private OutboxEventRepository outboxEventRepository;

    @BeforeEach
    void setUp() {
        notificationRepository.deleteAll();
        auditRepository.deleteAll();
        accompanyingDocumentRepository.deleteAll();
        uploadSessionRepository.deleteAll();
        outboxEventRepository.deleteAll();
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
    void deleteAll_shouldRemoveEveryNotificationAndAnswerWithTheCount() {
        createDraftReference();
        createDraftReference(createNotificationDto("IE", "Live sheep"));

        clearAllNotifications("trace-clear-001", "user-clear-001")
            .expectStatus().isOk()
            .expectBody()
            .jsonPath("$.notificationsDeleted").isEqualTo(2);

        assertThat(findAllNotifications()).isEmpty();
    }

    @Test
    void deleteAll_shouldRemoveTheAccompanyingDocumentsAndUploadSessions() {
        String referenceNumber = createDraftReference(createNotificationDto("FR", "Live pigs"));
        accompanyingDocumentRepository.save(documentFor(referenceNumber, "clear-all-001",
            DocumentType.VETERINARY_HEALTH_CERTIFICATE, "VHC-CLEAR-1", LocalDate.parse("2026-09-05"))
            .scanStatus(ScanStatus.COMPLETE).claimed(true).build());
        assertThat(accompanyingDocumentRepository.count()).isEqualTo(1);

        clearAllNotifications("trace-clear-002", "user-clear-002")
            .expectStatus().isOk();

        assertThat(accompanyingDocumentRepository.count()).isZero();
        assertThat(uploadSessionRepository.count()).isZero();
    }

    @Test
    void deleteAll_shouldRemoveEveryNotification_whenThereIsMoreThanOnePageOfThem() {
        int moreThanOnePage = 51;
        notificationRepository.saveAll(IntStream.rangeClosed(1, moreThanOnePage)
            .mapToObj(AdminNotificationIT::storedDraft)
            .toList());

        clearAllNotifications("trace-clear-003", "user-clear-003")
            .expectStatus().isOk()
            .expectBody()
            .jsonPath("$.notificationsDeleted").isEqualTo(moreThanOnePage);

        assertThat(notificationRepository.count()).isZero();
    }

    @Test
    void deleteAll_shouldWriteOneAuditRecordNamingTheCountAndCaller() {
        createDraftReference();

        clearAllNotifications("trace-clear-audit", "user-clear-audit")
            .expectStatus().isOk();

        List<Audit> audits = auditRepository.findAll();
        assertThat(audits).hasSize(1);
        Audit audit = audits.getFirst();
        assertThat(audit.getAction()).isEqualTo(Action.DELETE_ALL_NOTIFICATIONS);
        assertThat(audit.getResult()).isEqualTo(Result.SUCCESS);
        assertThat(audit.getNumberOfNotifications()).isEqualTo(1);
        assertThat(audit.getNotificationReferenceNumbers()).isNull();
        assertThat(audit.getTraceId()).isEqualTo("trace-clear-audit");
        assertThat(audit.getUserId()).isEqualTo("user-clear-audit");
        assertThat(audit.getTimestamp()).isNotNull();
    }

    @Test
    void deleteAll_shouldAnswerWithZero_whenThereIsNothingToDelete() {
        clearAllNotifications("trace-clear-empty", "user-clear-empty")
            .expectStatus().isOk()
            .expectBody()
            .jsonPath("$.notificationsDeleted").isEqualTo(0);
    }

    @Test
    void deleteAll_shouldReturn401AndKeepEverything_whenAdminSecretHeaderIsMissing() {
        String referenceNumber = createDraftReference();

        webClient("NoAuth")
            .method(HttpMethod.DELETE).uri(NOTIFICATION_ENDPOINT + "/all")
            .header(traceIdHeader, "trace-clear-401")
            .header("User-Id", "user-clear-401")
            .exchange()
            .expectStatus().isUnauthorized();

        assertThat(NotificationTestSupport.findByReferenceNumber(mongoTemplate, referenceNumber)).isPresent();
        assertThat(auditRepository.findAll()).isEmpty();
    }

    @Test
    void deleteAll_shouldReturn401AndKeepEverything_whenAdminSecretHeaderIsIncorrect() {
        String referenceNumber = createDraftReference();

        webClient("NoAuth")
            .method(HttpMethod.DELETE).uri(NOTIFICATION_ENDPOINT + "/all")
            .header(ADMIN_SECRET_HEADER, "wrong-secret")
            .header(traceIdHeader, "trace-clear-401b")
            .header("User-Id", "user-clear-401b")
            .exchange()
            .expectStatus().isUnauthorized();

        assertThat(NotificationTestSupport.findByReferenceNumber(mongoTemplate, referenceNumber)).isPresent();
        assertThat(auditRepository.findAll()).isEmpty();
    }

    private WebTestClient.ResponseSpec clearAllNotifications(String traceId, String userId) {
        return webClient("NoAuth")
            .method(HttpMethod.DELETE).uri(NOTIFICATION_ENDPOINT + "/all")
            .header(ADMIN_SECRET_HEADER, VALID_ADMIN_SECRET)
            .header(traceIdHeader, traceId)
            .header("User-Id", userId)
            .exchange();
    }

    private static NotificationAggregate storedDraft(int sequence) {
        return NotificationAggregate.builder()
            .referenceNumber("GBN-AG-26-%06d".formatted(sequence))
            .organisationId(DEFAULT_TRADER_ORG_ID)
            .status(NotificationStatus.DRAFT)
            .created(Instant.parse("2026-07-14T10:30:15Z"))
            .build();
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

        accompanyingDocumentRepository.save(documentFor(referenceNumber, "cascade-test-001",
            DocumentType.VETERINARY_HEALTH_CERTIFICATE, "VHC-CASCADE-1", LocalDate.parse("2026-09-05"))
            .scanStatus(ScanStatus.COMPLETE).claimed(true).build());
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
}
