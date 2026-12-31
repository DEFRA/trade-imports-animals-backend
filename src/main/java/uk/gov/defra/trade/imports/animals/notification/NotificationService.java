package uk.gov.defra.trade.imports.animals.notification;

import io.micrometer.core.annotation.Timed;
import java.time.Clock;
import java.time.Duration;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import lombok.extern.slf4j.Slf4j;
import net.javacrumbs.shedlock.core.LockConfiguration;
import net.javacrumbs.shedlock.core.LockingTaskExecutor;
import org.apache.commons.lang3.StringUtils;
import org.bson.Document;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.data.domain.Sort.Direction;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import uk.gov.defra.trade.imports.animals.accompanyingdocument.DocumentService;
import uk.gov.defra.trade.imports.animals.audit.Action;
import uk.gov.defra.trade.imports.animals.audit.Audit;
import uk.gov.defra.trade.imports.animals.audit.AuditRepository;
import uk.gov.defra.trade.imports.animals.audit.Result;
import uk.gov.defra.trade.imports.animals.configuration.NotificationTtlConfig;
import uk.gov.defra.trade.imports.animals.exceptions.BadRequestException;
import uk.gov.defra.trade.imports.animals.exceptions.ForbiddenException;
import uk.gov.defra.trade.imports.animals.exceptions.NotFoundException;
import uk.gov.defra.trade.imports.animals.exceptions.OutboxWriteException;
import uk.gov.defra.trade.imports.animals.logging.LogFields;
import uk.gov.defra.trade.imports.animals.logging.NamedValuesText;
import uk.gov.defra.trade.imports.animals.outbox.Actor;
import uk.gov.defra.trade.imports.animals.outbox.OutboxAggregateIds;
import uk.gov.defra.trade.imports.animals.outbox.OutboxEventType;
import uk.gov.defra.trade.imports.animals.outbox.OutboxService;

@Service
@Slf4j
public class NotificationService {

    private static final String CANNOT_FIND_NOTIFICATION_WITH_REFERENCE_NUMBER = "Cannot find notification with reference number: ";
    private static final Duration LOCK_AT_MOST_FOR = Duration.ofSeconds(10);
    private static final int MAX_LOCK_RETRIES = 2;

    private final NotificationRepository notificationRepository;
    private final AuditRepository auditRepository;
    private final DocumentService documentService;
    private final OutboxService outboxService;
    private final LockingTaskExecutor lockingTaskExecutor;
    private final NotificationContentMapper notificationContentMapper;
    private final ReferenceNumberGenerator referenceNumberGenerator;
    private final NotificationTtlConfig ttlConfig;
    private final Clock clock;
    private final Duration lockAtLeastFor;
    private final int listPageSize;
    private final int adminPageSize;

    public NotificationService(
        NotificationRepository notificationRepository,
        AuditRepository auditRepository,
        DocumentService documentService,
        OutboxService outboxService,
        LockingTaskExecutor lockingTaskExecutor,
        NotificationContentMapper notificationContentMapper,
        ReferenceNumberGenerator referenceNumberGenerator,
        NotificationTtlConfig ttlConfig,
        Clock clock,
        @Value("${notification.submit.lock-at-least-for}") Duration lockAtLeastFor,
        @Value("${notification.list.page-size}") int listPageSize,
        @Value("${notification.admin.page-size}") int adminPageSize) {
        this.notificationRepository = notificationRepository;
        this.auditRepository = auditRepository;
        this.documentService = documentService;
        this.outboxService = outboxService;
        this.lockingTaskExecutor = lockingTaskExecutor;
        this.notificationContentMapper = notificationContentMapper;
        this.referenceNumberGenerator = referenceNumberGenerator;
        this.ttlConfig = ttlConfig;
        this.clock = clock;
        this.lockAtLeastFor = lockAtLeastFor;
        this.listPageSize = listPageSize;
        this.adminPageSize = adminPageSize;
    }

    @Timed("service.postNotification.time")
    public NotificationAggregate saveNotification(
        NotificationDto notificationDto, String correlationId, Actor actor, String organisationId) {
        if (StringUtils.isBlank(notificationDto.getReferenceNumber())) {
            return createNotification(notificationDto, correlationId, actor, organisationId);
        } else {
            return replaceContent(
                notificationDto.getReferenceNumber(), notificationDto, correlationId, actor, organisationId);
        }
    }

    @Transactional
    @Timed("service.replaceNotification.time")
    public NotificationAggregate replace(String referenceNumber, NotificationDto dto,
        String correlationId, Actor actor, String organisationId) {
        return replaceContent(referenceNumber, dto, correlationId, actor, organisationId);
    }

    private NotificationAggregate replaceContent(String referenceNumber, NotificationDto dto,
        String correlationId, Actor actor, String organisationId) {
        NotificationAggregate notificationAggregate =
            requireTraderNotification(referenceNumber, organisationId);
        if (notificationAggregate.getStatus() != NotificationStatus.DRAFT
            && notificationAggregate.getStatus() != NotificationStatus.AMEND) {
            throw new BadRequestException(
                "Cannot replace notification content with status: " + notificationAggregate.getStatus());
        }
        if (dto.getConcurrencyToken() == null) {
            throw new BadRequestException("concurrencyToken is required to replace a notification");
        }
        notificationAggregate.setConcurrencyToken(dto.getConcurrencyToken());
        LogFields.withReference(log.atInfo(), referenceNumber).log("Updating notification");
        setNotificationDetails(dto, notificationAggregate);
        return saveWithStatusAndOutboxEventWhereCategoryWritesOne(notificationAggregate, referenceNumber, correlationId,
            notificationAggregate.getStatus(), OutboxEventType.NOTIFICATION_EDITED, actor);
    }

    @Transactional
    @Timed("service.copyNotification.time")
    public NotificationAggregate copyNotification(String referenceNumber, Long expectedConcurrencyToken,
        String correlationId, Actor actor, String organisationId) {
        NotificationAggregate source = requireTraderNotification(referenceNumber, organisationId);
        if (source.getStatus() != NotificationStatus.DRAFT
            && source.getStatus() != NotificationStatus.SUBMITTED
            && source.getStatus() != NotificationStatus.AMEND) {
            throw new BadRequestException("Cannot copy notification with status: " + source.getStatus());
        }
        if (expectedConcurrencyToken == null || source.getConcurrencyToken() == null) {
            throw new IllegalStateException(
                "Cannot check copy source concurrencyToken for " + referenceNumber
                    + ": expectedConcurrencyToken=" + expectedConcurrencyToken
                    + ", source.concurrencyToken=" + source.getConcurrencyToken());
        }
        if (!source.getConcurrencyToken().equals(expectedConcurrencyToken)) {
            throw new org.springframework.dao.OptimisticLockingFailureException(
                "Copy source " + referenceNumber + " has advanced from expected concurrencyToken "
                    + expectedConcurrencyToken + " to " + source.getConcurrencyToken());
        }
        boolean copyingPreAmendSnapshot = source.getStatus() == NotificationStatus.AMEND;
        List<Document> fulfilmentsToCopy = copyingPreAmendSnapshot
            ? source.getPreAmendFulfilments()
            : source.getFulfilments();
        LogFields.withTenantMessage(
                LogFields.withReference(log.atInfo(), referenceNumber),
                NamedValuesText.of(
                    "status", source.getStatus(),
                    "answers", copyingPreAmendSnapshot ? "pre-amendment" : "own"))
            .log("Copying notification");
        NotificationDto copyDto = NotificationDto.builder()
            .category(source.getCategory())
            .fulfilments(fulfilmentsToCopy == null ? null : deepCopyFulfilments(fulfilmentsToCopy))
            .build();
        return createNotification(copyDto, correlationId, actor, organisationId);
    }

    @Timed("service.getFulfilments.time")
    public NotificationFulfilmentsView findFulfilmentsView(String referenceNumber, String organisationId) {
        Optional<NotificationAggregate> scoped =
            notificationRepository.findFulfilmentFieldsByReferenceNumberAndOrganisationId(
                referenceNumber, organisationId);
        if (scoped.isPresent()) {
            return NotificationFulfilmentsView.from(scoped.get());
        }
        if (notificationRepository.existsByReferenceNumber(referenceNumber)) {
            logAccessDenied(referenceNumber);
            throw new ForbiddenException(
                "Cannot read fulfilments for notification with reference number: "
                    + referenceNumber + " organisationId: " + organisationId);
        }
        logNotFound(referenceNumber);
        throw new NotFoundException(CANNOT_FIND_NOTIFICATION_WITH_REFERENCE_NUMBER + referenceNumber);
    }

    @Timed("service.findDashboardPage.time")
    public NotificationPageResponse findDashboardPage(
        int page, String sort, String referenceNumber, NotificationCategory category, String organisationId) {
        List<NotificationStatus> dashboardStatuses = List.of(
            NotificationStatus.DRAFT, NotificationStatus.SUBMITTED, NotificationStatus.AMEND);
        List<NotificationCategory> categories = NotificationCategory.countedAs(category).storedValuesMatched();
        var pageable = PageRequest.of(page - 1, listPageSize, NotificationSort.toSort(sort));

        String trimmedReferenceNumber = StringUtils.trimToNull(referenceNumber);
        if (trimmedReferenceNumber != null) {
            LogFields.withReference(log.atDebug(), trimmedReferenceNumber)
                .log("Fetching notification by reference for dashboard");
            Page<NotificationView> matched = notificationRepository
                .findViewByReferenceNumberAndStatusInAndOrganisationIdAndCategoryIn(
                    trimmedReferenceNumber, dashboardStatuses, organisationId, categories)
                .<Page<NotificationView>>map(notification ->
                    new PageImpl<>(List.of(notification), pageable, 1))
                .orElseGet(() -> Page.empty(pageable));
            LogFields.withTenantMessage(
                    LogFields.withReference(log.atDebug(), trimmedReferenceNumber),
                    NamedValuesText.of(NotificationLogFields.NOTIFICATION_COUNT, matched.getNumberOfElements()))
                .log("Found notifications for reference");
            return NotificationPageResponse.from(matched);
        }

        LogFields.withTenantMessage(
                log.atDebug(), NamedValuesText.of("page", page, "pageSize", listPageSize, "sort", sort))
            .log("Fetching notifications page");
        Page<NotificationView> result = notificationRepository.findAllViewByStatusInAndOrganisationIdAndCategoryIn(
            dashboardStatuses, organisationId, categories, pageable);
        LogFields.withTenantMessage(
                log.atDebug(), NamedValuesText.of(
                    NotificationLogFields.NOTIFICATION_COUNT, result.getNumberOfElements(),
                    "page", result.getNumber() + 1,
                    "totalPages", result.getTotalPages()))
            .log("Found notifications on page");
        return NotificationPageResponse.from(result);
    }

    @Transactional
    @Timed("service.submitNotification.time")
    public NotificationAggregate submitNotification(String referenceNumber, Long expectedConcurrencyToken,
        String correlationId, Actor actor, String organisationId) {
        NotificationAggregate notificationAggregate =
            requireTraderNotification(referenceNumber, organisationId);

        if (notificationAggregate.getStatus() != NotificationStatus.DRAFT
            && notificationAggregate.getStatus() != NotificationStatus.AMEND) {
            throw new BadRequestException(
                "Cannot submit notification with status: " + notificationAggregate.getStatus());
        }
        if (expectedConcurrencyToken == null) {
            throw new BadRequestException("concurrencyToken is required to submit a notification");
        }
        notificationAggregate.setConcurrencyToken(expectedConcurrencyToken);

        OutboxEventType eventType = notificationAggregate.getStatus() == NotificationStatus.AMEND
            ? OutboxEventType.NOTIFICATION_SUBMISSION_AMENDED
            : OutboxEventType.NOTIFICATION_SUBMITTED;

        return saveWithStatusAndOutboxEventWhereCategoryWritesOne(
            notificationAggregate,
            referenceNumber,
            correlationId,
            NotificationStatus.SUBMITTED,
            eventType,
            actor);
    }

    @Transactional
    @Timed("service.amendNotification.time")
    public NotificationAggregate amendNotification(
        String referenceNumber, String correlationId, Actor actor, String organisationId) {
        NotificationAggregate notificationAggregate =
            requireTraderNotification(referenceNumber, organisationId);

        if (notificationAggregate.getStatus() != NotificationStatus.SUBMITTED) {
            throw new BadRequestException(
                "Cannot amend notification with status: " + notificationAggregate.getStatus());
        }

        notificationAggregate.setPreAmendNotification(
            notificationContentMapper.deepClone(notificationAggregate.getNotification()));
        List<Document> currentFulfilments = notificationAggregate.getFulfilments();
        if (currentFulfilments == null) {
            throw new IllegalStateException(
                "Cannot amend notification: fulfilments payload is missing");
        }
        notificationAggregate.setPreAmendFulfilments(deepCopyFulfilments(currentFulfilments));

        return saveWithStatusAndOutboxEventWhereCategoryWritesOne(
            notificationAggregate,
            referenceNumber,
            correlationId,
            NotificationStatus.AMEND,
            OutboxEventType.NOTIFICATION_AMENDMENT_REQUESTED,
            actor);
    }

    @Transactional
    @Timed("service.cancelAmendNotification.time")
    public NotificationAggregate cancelAmendNotification(
        String referenceNumber, String correlationId, Actor actor, String organisationId) {
        NotificationAggregate notificationAggregate =
            requireTraderNotification(referenceNumber, organisationId);

        if (notificationAggregate.getStatus() != NotificationStatus.AMEND) {
            throw new BadRequestException(
                "Cannot cancel amendment for notification with status: " + notificationAggregate.getStatus());
        }
        if (notificationAggregate.getPreAmendNotification() == null) {
            throw new BadRequestException(
                "Cannot cancel amendment: no pre-amend snapshot stored for notification");
        }

        notificationAggregate.setNotification(
            notificationContentMapper.deepClone(notificationAggregate.getPreAmendNotification()));
        List<Document> priorFulfilments = notificationAggregate.getPreAmendFulfilments();
        notificationAggregate.setFulfilments(
            priorFulfilments == null ? null : deepCopyFulfilments(priorFulfilments));
        notificationAggregate.setPreAmendFulfilments(null);
        notificationAggregate.setPreAmendNotification(null);
        notificationAggregate.setAnswersDifferFromSubmitted(false);
        return saveWithStatusAndOutboxEventWhereCategoryWritesOne(
            notificationAggregate,
            referenceNumber,
            correlationId,
            NotificationStatus.SUBMITTED,
            OutboxEventType.NOTIFICATION_AMENDMENT_CANCELLED,
            actor);
    }

    private NotificationAggregate saveWithStatusAndOutboxEventWhereCategoryWritesOne(
        NotificationAggregate notification,
        String referenceNumber,
        String correlationId,
        NotificationStatus targetStatus,
        OutboxEventType eventType,
        Actor actor) {
        return executeWithOutboxLock(
            OutboxAggregateIds.aggregateIdOf(referenceNumber), correlationId, eventType.name(), () -> {
                if (OutboxEventType.SUBMISSION_EVENTS.contains(eventType)) {
                    applySubmission(notification);
                }
                NotificationStatus previousStatus = notification.getStatus();
                notification.setStatus(targetStatus);
                notification.setUpdated(clock.instant());
                NotificationAggregate saved = notificationRepository.save(notification);
                appendOutboxEventWhereCategoryWritesOne(saved, eventType, correlationId, actor);
                if (previousStatus != null && previousStatus != targetStatus) {
                    LogFields.withTenantMessage(
                            LogFields.withReference(log.atInfo(), saved.getReferenceNumber()),
                            NamedValuesText.of("fromStatus", previousStatus, "toStatus", targetStatus))
                        .log("Notification status changed");
                }
                return saved;
            });
    }

    private void appendOutboxEventWhereCategoryWritesOne(
        NotificationAggregate saved,
        OutboxEventType eventType,
        String correlationId,
        Actor actor) {
        if (NotificationCategory.writesOutboxEvents(saved.getCategory())) {
            outboxService.appendEvent(saved, eventType, correlationId, actor);
            return;
        }
        LogFields.withTenantMessage(
                LogFields.withReference(log.atInfo(), saved.getReferenceNumber()),
                NamedValuesText.of(
                    "category", NotificationCategory.countedAsSetId(saved.getCategory()),
                    "eventType", eventType.name()))
            .log("Notification category writes no outbox event");
    }

    private void applySubmission(NotificationAggregate notification) {
        if (notification.getStatus() == NotificationStatus.AMEND) {
            notification.setPreAmendFulfilments(null);
            notification.setPreAmendNotification(null);
            notification.setAnswersDifferFromSubmitted(false);
        }
        notification.setSubmittedAt(clock.instant());
    }

    private <T> T executeWithOutboxLock(
        String aggregateId,
        String correlationId,
        String operationLabel,
        LockingTaskExecutor.TaskWithResult<T> task) {
        String lockName = "outbox-write:" + aggregateId;
        for (int attempt = 0; attempt <= MAX_LOCK_RETRIES; attempt++) {
            if (attempt > 0) {
                LogFields.withTenantMessage(
                        LogFields.withReference(log.atWarn(), OutboxAggregateIds.referenceNumberOf(aggregateId)),
                        NamedValuesText.of(
                            "operation", operationLabel,
                            "retry", attempt + "/" + MAX_LOCK_RETRIES))
                    .log("Outbox lock busy");
                try {
                    Thread.sleep(lockAtLeastFor.toMillis());
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    throw new OutboxWriteException(
                        "Interrupted waiting for outbox lock for " + operationLabel,
                        aggregateId, null, correlationId, ie);
                }
            }
            LockConfiguration lockConfig = new LockConfiguration(
                clock.instant(), lockName, LOCK_AT_MOST_FOR, lockAtLeastFor);
            try {
                LockingTaskExecutor.TaskResult<T> result =
                    lockingTaskExecutor.executeWithLock(task, lockConfig);
                if (result.wasExecuted()) {
                    return result.getResult();
                }
            } catch (RuntimeException e) {
                throw e;
            } catch (Throwable e) {
                throw new OutboxWriteException(
                    "Outbox write failed during " + operationLabel,
                    aggregateId, null, correlationId, e);
            }
        }
        throw new OutboxWriteException(
            "Could not acquire outbox lock for " + operationLabel,
            aggregateId, null, correlationId);
    }

    @Transactional
    @Timed("service.softDeleteNotification.time")
    public NotificationAggregate softDeleteNotification(
        String referenceNumber, String correlationId, Actor actor, String organisationId) {
        NotificationAggregate notificationAggregate =
            requireTraderNotification(referenceNumber, organisationId);
        if (notificationAggregate.getStatus() == NotificationStatus.DELETED) {
            LogFields.withReference(log.atInfo(), referenceNumber)
                .log("Notification is already DELETED, nothing changed");
            return notificationAggregate;
        }
        if (notificationAggregate.getStatus() != NotificationStatus.DRAFT
            && notificationAggregate.getStatus() != NotificationStatus.SUBMITTED
            && notificationAggregate.getStatus() != NotificationStatus.AMEND) {
            throw new BadRequestException(
                "Cannot delete notification with status: " + notificationAggregate.getStatus());
        }
        OutboxEventType eventType = notificationAggregate.getStatus() == NotificationStatus.DRAFT
            ? OutboxEventType.NOTIFICATION_DELETED
            : OutboxEventType.NOTIFICATION_SUBMISSION_DELETED;
        return saveWithStatusAndOutboxEventWhereCategoryWritesOne(
            notificationAggregate,
            referenceNumber,
            correlationId,
            NotificationStatus.DELETED,
            eventType,
            actor);
    }

    @Timed("service.getAllReferenceNumbers.time")
    public ReferenceNumberPageResponse findAllReferenceNumbers(int page) {
        LogFields.withTenantMessage(
                log.atDebug(), NamedValuesText.of("page", page, "pageSize", adminPageSize))
            .log("Fetching notification reference numbers page");
        Page<NotificationReferenceOnly> result = notificationRepository.findAllReferencesBy(
            PageRequest.of(page, adminPageSize, Sort.by(Direction.DESC, "created")));
        LogFields.withTenantMessage(
                log.atDebug(), NamedValuesText.of(
                    "referenceCount", result.getNumberOfElements(),
                    "page", result.getNumber() + 1,
                    "totalPages", result.getTotalPages()))
            .log("Found reference numbers on page");
        return ReferenceNumberPageResponse.from(result);
    }

    @Transactional(noRollbackFor = NotFoundException.class)
    @Timed("service.deleteNotifications.time")
    public void deleteByReferenceNumbers(List<String> referenceNumbers, AuditContext auditContext) {
        if (referenceNumbers == null || referenceNumbers.isEmpty()) {
            return;
        }
        List<NotificationReferenceOnly> found = notificationRepository.findAllReferencesByReferenceNumberIn(
            referenceNumbers);
        Set<String> foundReferenceNumbers = found.stream()
            .map(NotificationReferenceOnly::getReferenceNumber)
            .collect(Collectors.toSet());
        List<String> missingReferenceNumbers = referenceNumbers.stream()
            .filter(referenceNumber -> !foundReferenceNumbers.contains(referenceNumber))
            .toList();
        if (!missingReferenceNumbers.isEmpty()) {
            createNotificationAuditRecord(referenceNumbers, auditContext, Result.FAILURE);
            LogFields.withTenantMessage(
                    log.atWarn(), NamedValuesText.of("missingReferenceNumbers", missingReferenceNumbers))
                .addKeyValue(LogFields.EVENT_REASON, "notification-not-found")
                .log("Notifications to delete not found");
            throw new NotFoundException(
                "Cannot find notifications with reference numbers: "
                    + String.join(", ", missingReferenceNumbers));
        }
        LogFields.withTenantMessage(
                log.atInfo(),
                NamedValuesText.of(
                    NotificationLogFields.NOTIFICATION_COUNT, found.size(), "referenceNumbers", referenceNumbers))
            .log("Deleting notifications");
        deleteNotificationsAndDocuments(referenceNumbers);
        createNotificationAuditRecord(referenceNumbers, auditContext, Result.SUCCESS);
    }

    /**
     * Hard-deletes every notification, whatever its status, along with every accompanying document
     * and upload session, and records one audit entry carrying the number of notifications deleted
     * and no reference numbers.
     *
     * @param auditContext who asked, for the audit record
     * @return the number of notifications deleted
     */
    @Transactional
    @Timed("service.deleteAllNotifications.time")
    public int deleteAll(AuditContext auditContext) {
        int numberOfNotifications = Math.toIntExact(notificationRepository.count());
        LogFields.withTenantMessage(
                log.atInfo(), NamedValuesText.of(NotificationLogFields.NOTIFICATION_COUNT, numberOfNotifications))
            .log("Deleting all notifications");
        notificationRepository.deleteAll();
        documentService.deleteAll();
        createDeleteAllAuditRecord(numberOfNotifications, auditContext);
        return numberOfNotifications;
    }

    private void createDeleteAllAuditRecord(int numberOfNotifications, AuditContext auditContext) {
        Audit auditRecord = Audit.builder()
            .action(Action.DELETE_ALL_NOTIFICATIONS)
            .result(Result.SUCCESS)
            .numberOfNotifications(numberOfNotifications)
            .traceId(auditContext.traceId())
            .userId(auditContext.userId())
            .timestamp(clock.instant())
            .build();

        auditRepository.save(auditRecord);
    }

    private void deleteNotificationsAndDocuments(List<String> referenceNumbers) {
        notificationRepository.deleteAllByReferenceNumberIn(referenceNumbers);
        documentService.deleteForNotificationReferenceNumbers(referenceNumbers);
    }

    private void stampExpiry(NotificationAggregate notificationAggregate) {
        ttlConfig.daysToStamp().ifPresent(days ->
            notificationAggregate.setExpireAt(notificationAggregate.getCreated().plus(days, ChronoUnit.DAYS)));
    }

    @Timed("service.requireTraderAccess.time")
    public void requireTraderAccess(String referenceNumber, String organisationId) {
        requireTraderNotification(referenceNumber, organisationId);
    }

    private NotificationAggregate requireTraderNotification(String referenceNumber, String organisationId) {
        Optional<NotificationAggregate> scoped =
            notificationRepository.findByReferenceNumberAndOrganisationId(referenceNumber, organisationId);
        if (scoped.isPresent()) {
            return scoped.get();
        }
        if (notificationRepository.existsByReferenceNumber(referenceNumber)) {
            logAccessDenied(referenceNumber);
        } else {
            logNotFound(referenceNumber);
        }
        throw new NotFoundException(CANNOT_FIND_NOTIFICATION_WITH_REFERENCE_NUMBER + referenceNumber);
    }

    private static void logAccessDenied(String referenceNumber) {
        LogFields.withReference(log.atWarn(), referenceNumber)
            .addKeyValue(LogFields.EVENT_REASON, "notification-belongs-to-another-organisation")
            .log("Trader notification access denied");
    }

    private static void logNotFound(String referenceNumber) {
        LogFields.withReference(log.atWarn(), referenceNumber)
            .addKeyValue(LogFields.EVENT_REASON, "notification-not-found")
            .log("Trader notification not found");
    }

    private NotificationAggregate createNotification(
        NotificationDto dto, String correlationId, Actor actor, String organisationId) {
        NotificationAggregate notificationAggregate = new NotificationAggregate();
        notificationAggregate.setCreated(clock.instant());
        notificationAggregate.setOrganisationId(organisationId);
        notificationAggregate.setCategory(dto.getCategory());
        stampExpiry(notificationAggregate);
        setNotificationDetails(dto, notificationAggregate);
        int maxAttempts = 3;
        DuplicateKeyException lastCollision = null;
        for (int attempt = 1; attempt <= maxAttempts; attempt++) {
            notificationAggregate.setReferenceNumber(referenceNumberGenerator.generate());
            try {
                NotificationAggregate saved = saveWithStatusAndOutboxEventWhereCategoryWritesOne(
                    notificationAggregate,
                    notificationAggregate.getReferenceNumber(),
                    correlationId,
                    NotificationStatus.DRAFT,
                    OutboxEventType.NOTIFICATION_CREATED,
                    actor);
                LogFields.withTenantMessage(
                        LogFields.withReference(log.atInfo(), saved.getReferenceNumber()),
                        NamedValuesText.of("category", NotificationCategory.countedAsSetId(saved.getCategory())))
                    .log("NotificationAggregate saved");
                return saved;
            } catch (DuplicateKeyException collision) {
                LogFields.withTenantMessage(
                        LogFields.withReference(log.atWarn(), notificationAggregate.getReferenceNumber()),
                        NamedValuesText.of("attempt", attempt + "/" + maxAttempts))
                    .setCause(collision)
                    .log("Reference number collided on persistence");
                lastCollision = collision;
            }
        }
        throw new IllegalStateException(
            "Failed to generate a unique reference number after " + maxAttempts + " attempts", lastCollision);
    }

    private void setNotificationDetails(NotificationDto dto, NotificationAggregate notificationAggregate) {
        if (notificationAggregate.getNotification() == null) {
            notificationAggregate.setNotification(new Notification());
        }
        Notification notification = notificationAggregate.getNotification();
        notification.setOrigin(dto.getOrigin());
        notification.setCommodities(commoditiesFromDto(dto.getCommodities()));
        notification.setReasonForImport(dto.getReasonForImport());
        notification.setAdditionalDetails(dto.getAdditionalDetails());
        notification.setPlaceOfOrigin(dto.getPlaceOfOrigin());
        notification.setConsignor(dto.getConsignor());
        notification.setConsignee(dto.getConsignee());
        notification.setImporter(dto.getImporter());
        notification.setDestination(dto.getDestination());
        notification.setCphNumber(dto.getCphNumber());
        notification.setTransport(dto.getTransport());
        notification.setPurposeInInternalMarket(dto.getPurposeInInternalMarket());
        notification.setDestinationCountry(dto.getDestinationCountry());
        notification.setPortOfExit(dto.getPortOfExit());
        notification.setExitDate(dto.getExitDate());
        notificationAggregate.setFulfilments(dto.getFulfilments());
        if (notificationAggregate.getStatus() == NotificationStatus.AMEND) {
            notificationAggregate.setAnswersDifferFromSubmitted(
                answersDifferFromSubmitted(notificationAggregate));
        }
    }

    private boolean answersDifferFromSubmitted(NotificationAggregate notificationAggregate) {
        Notification submittedNotification = notificationAggregate.getPreAmendNotification();
        if (submittedNotification == null) {
            LogFields.withReference(log.atWarn(), notificationAggregate.getReferenceNumber())
                .log("Amendment has no submitted snapshot, answers reported as not differing");
            return false;
        }
        return !notificationContentMapper.deepClone(submittedNotification)
            .equals(notificationContentMapper.deepClone(notificationAggregate.getNotification()));
    }

    private List<Commodity> commoditiesFromDto(List<Commodity> fromDto) {
        if (fromDto == null || fromDto.isEmpty()) {
            return new ArrayList<>();
        }
        return fromDto.stream()
            .map(entry -> entry.getSpecies() != null
                ? entry
                : entry.toBuilder().species(new ArrayList<>()).build())
            .collect(Collectors.toCollection(ArrayList::new));
    }

    private void createNotificationAuditRecord(
        List<String> referenceNumbers, AuditContext auditContext, Result result) {
        Audit auditRecord = Audit.builder()
            .action(Action.DELETE_NOTIFICATIONS)
            .result(result)
            .notificationReferenceNumbers(referenceNumbers)
            .numberOfNotifications(referenceNumbers.size())
            .traceId(auditContext.traceId())
            .userId(auditContext.userId())
            .timestamp(clock.instant())
            .build();

        auditRepository.save(auditRecord);
    }

    static List<Document> deepCopyFulfilments(List<Document> source) {
        return source.stream()
            .map(d -> Document.parse(d.toJson()))
            .collect(Collectors.toCollection(ArrayList::new));
    }
}
