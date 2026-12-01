package uk.gov.defra.trade.imports.animals.notification;

import io.micrometer.core.annotation.Timed;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Pattern;
import java.util.List;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import uk.gov.defra.trade.imports.animals.filter.RequestTracingFilter;
import uk.gov.defra.trade.imports.animals.filter.TraderOrganisationHeaderFilter;
import uk.gov.defra.trade.imports.animals.outbox.Actor;
import uk.gov.defra.trade.imports.animals.outbox.OutboxEvent;
import uk.gov.defra.trade.imports.animals.outbox.OutboxReplayService;
import uk.gov.defra.trade.imports.animals.outbox.OutboxService;

@RestController
@RequestMapping("/notifications")
@Tag(name = "Notification API", description = "CRUD operations for the notification in the animals journey")
@Slf4j
@RequiredArgsConstructor
@Validated
public class NotificationController {

    public static final String HEADER_USER_ID = "User-Id";

    private final NotificationService notificationService;
    private final OutboxService outboxService;
    private final OutboxReplayService outboxReplayService;

    @PostMapping
    @Operation(summary = "Save notification", description = "Creates or updates a notification")
    @Timed("controller.postNotification.time")
    public ResponseEntity<NotificationAggregate> post(
        @Valid @RequestBody SaveNotificationDto saveNotificationDto,
        @RequestHeader(value = RequestTracingFilter.TRACE_ID_HEADER_PROPERTY, required = false, defaultValue = "") String traceId,
        @RequestHeader(value = TraderOrganisationHeaderFilter.ORGANISATION_ID_HEADER) String organisationId) {
        NotificationDto notificationDto = saveNotificationDto.getNotification();
        Actor actor = resolveActor(saveNotificationDto.getActor(), organisationId);
        log.info("POST /notifications - referenceNumber={} userId={} organisationId={}",
            notificationDto.getReferenceNumber(), userIdOf(actor), organisationId);
        return ResponseEntity.ok(
            notificationService.saveNotification(notificationDto, traceId, actor, organisationId));
    }

    @PutMapping("/{referenceNumber}")
    @Operation(summary = "Replace notification content",
        description = "Replaces the notification content (notification-shape fields + opaque fulfilments payload) at the given reference. Requires DRAFT or AMEND status. Emits a NotificationEdited outbox event on every save.")
    @ApiResponse(responseCode = "200", description = "Notification content replaced",
        content = @Content(schema = @Schema(implementation = NotificationAggregate.class)))
    @ApiResponse(responseCode = "400", description = "Notification not in a replaceable state", content = @Content)
    @ApiResponse(responseCode = "404", description = "Notification not found", content = @Content)
    @Timed("controller.replaceNotification.time")
    public ResponseEntity<NotificationAggregate> replace(
        @Pattern(regexp = ReferenceNumberGenerator.REFERENCE_NUMBER_PATTERN) @PathVariable String referenceNumber,
        @Valid @RequestBody SaveNotificationDto saveNotificationDto,
        @RequestHeader(value = RequestTracingFilter.TRACE_ID_HEADER_PROPERTY, required = false, defaultValue = "") String traceId,
        @RequestHeader(value = TraderOrganisationHeaderFilter.ORGANISATION_ID_HEADER) String organisationId) {
        Actor actor = resolveActor(saveNotificationDto.getActor(), organisationId);
        log.info("PUT /notifications/{} - Replacing notification content userId={}",
            referenceNumber, userIdOf(actor));
        return ResponseEntity.ok(notificationService.replace(
            referenceNumber, saveNotificationDto.getNotification(), traceId, actor, organisationId));
    }

    @PostMapping("/{referenceNumber}/copy")
    @Operation(summary = "Copy notification",
        description = "Creates a new DRAFT notification carrying the answer payload of the existing "
            + "notification's submitted version. The new draft's notification content starts empty.")
    @ApiResponse(responseCode = "200", description = "New DRAFT notification created",
        content = @Content(schema = @Schema(implementation = NotificationAggregate.class)))
    @ApiResponse(responseCode = "400", description = "Source notification is not in a copyable status", content = @Content)
    @ApiResponse(responseCode = "404", description = "Source notification not found", content = @Content)
    @ApiResponse(responseCode = "409", description = "concurrencyToken does not match the current source notification", content = @Content)
    @Timed("controller.copyNotification.time")
    public ResponseEntity<NotificationAggregate> copy(
        @Pattern(regexp = ReferenceNumberGenerator.REFERENCE_NUMBER_PATTERN) @PathVariable String referenceNumber,
        @RequestParam Long concurrencyToken,
        @RequestHeader(value = RequestTracingFilter.TRACE_ID_HEADER_PROPERTY, required = false, defaultValue = "") String traceId,
        @RequestBody(required = false) ActorRequest actorRequest,
        @RequestHeader(value = TraderOrganisationHeaderFilter.ORGANISATION_ID_HEADER) String organisationId) {
        Actor actor = resolveActor(actorRequest, organisationId);
        log.info("POST /notifications/{}/copy - Copying notification at expectedConcurrencyToken={} userId={}",
            referenceNumber, concurrencyToken, userIdOf(actor));
        return ResponseEntity.ok(
            notificationService.copyNotification(referenceNumber, concurrencyToken, traceId, actor, organisationId));
    }

    @PostMapping("/{referenceNumber}/submit")
    @Operation(summary = "Submit notification",
        description = "Transitions notification status to SUBMITTED. Accepts DRAFT or AMEND as the source state. "
            + "Submits only if the notification is still at concurrencyToken, so the submitted content is exactly "
            + "what the caller last read.")
    @ApiResponse(responseCode = "200", description = "Notification submitted",
        content = @Content(schema = @Schema(implementation = NotificationAggregate.class)))
    @ApiResponse(responseCode = "400",
        description = "Notification not in a submittable state, or concurrencyToken missing",
        content = @Content(
            mediaType = "application/problem+json",
            schema = @Schema(implementation = ProblemDetail.class)))
    @ApiResponse(responseCode = "401", description = "Unauthorised", content = @Content)
    @ApiResponse(responseCode = "404", description = "Notification not found", content = @Content)
    @ApiResponse(responseCode = "409", description = "concurrencyToken does not match the current notification",
        content = @Content(
            mediaType = "application/problem+json",
            schema = @Schema(implementation = ProblemDetail.class)))
    @ApiResponse(responseCode = "500", description = "Submission failed", content = @Content)
    @Timed("controller.submitNotification.time")
    public ResponseEntity<NotificationAggregate> submit(
        @Pattern(regexp = ReferenceNumberGenerator.REFERENCE_NUMBER_PATTERN) @PathVariable String referenceNumber,
        @RequestParam Long concurrencyToken,
        @RequestHeader(value = RequestTracingFilter.TRACE_ID_HEADER_PROPERTY, required = false, defaultValue = "") String traceId,
        @RequestBody(required = false) ActorRequest actorRequest,
        @RequestHeader(value = TraderOrganisationHeaderFilter.ORGANISATION_ID_HEADER) String organisationId) {
        Actor actor = resolveActor(actorRequest, organisationId);
        log.info("POST /notifications/{}/submit - Submitting notification at expectedConcurrencyToken={} userId={}",
            referenceNumber, concurrencyToken, userIdOf(actor));
        return ResponseEntity.ok(
            notificationService.submitNotification(
                referenceNumber, concurrencyToken, traceId, actor, organisationId));
    }

    @PostMapping("/{referenceNumber}/amend")
    @Operation(summary = "Amend notification",
        description = "Transitions notification status from SUBMITTED to AMEND. Emits an outbox event.")
    @ApiResponse(responseCode = "200", description = "Notification moved to AMEND",
        content = @Content(schema = @Schema(implementation = NotificationAggregate.class)))
    @ApiResponse(responseCode = "400", description = "Notification not in an amendable state", content = @Content)
    @ApiResponse(responseCode = "401", description = "Unauthorised", content = @Content)
    @ApiResponse(responseCode = "404", description = "Notification not found", content = @Content)
    @ApiResponse(responseCode = "500", description = "Amend failed", content = @Content)
    @Timed("controller.amendNotification.time")
    public ResponseEntity<NotificationAggregate> amend(
        @Pattern(regexp = ReferenceNumberGenerator.REFERENCE_NUMBER_PATTERN) @PathVariable String referenceNumber,
        @RequestHeader(value = RequestTracingFilter.TRACE_ID_HEADER_PROPERTY, required = false, defaultValue = "") String traceId,
        @RequestBody(required = false) ActorRequest actorRequest,
        @RequestHeader(value = TraderOrganisationHeaderFilter.ORGANISATION_ID_HEADER) String organisationId) {
        Actor actor = resolveActor(actorRequest, organisationId);
        log.info("POST /notifications/{}/amend - Amending notification userId={}", referenceNumber, userIdOf(actor));
        return ResponseEntity.ok(
            notificationService.amendNotification(referenceNumber, traceId, actor, organisationId));
    }

    @PostMapping("/{referenceNumber}/cancel-amend")
    @Operation(summary = "Cancel notification amendment",
        description = "Restores the submitted notification content and transitions status from AMEND back to SUBMITTED.")
    @ApiResponse(responseCode = "200", description = "Amendment cancelled",
        content = @Content(schema = @Schema(implementation = NotificationAggregate.class)))
    @ApiResponse(responseCode = "400", description = "Notification not in AMEND status or baseline missing", content = @Content)
    @ApiResponse(responseCode = "401", description = "Unauthorised", content = @Content)
    @ApiResponse(responseCode = "404", description = "Notification not found", content = @Content)
    @Timed("controller.cancelAmendNotification.time")
    public ResponseEntity<NotificationAggregate> cancelAmend(
        @Pattern(regexp = ReferenceNumberGenerator.REFERENCE_NUMBER_PATTERN) @PathVariable String referenceNumber,
        @RequestHeader(value = RequestTracingFilter.TRACE_ID_HEADER_PROPERTY, required = false, defaultValue = "") String traceId,
        @RequestBody(required = false) ActorRequest actorRequest,
        @RequestHeader(value = TraderOrganisationHeaderFilter.ORGANISATION_ID_HEADER) String organisationId) {
        Actor actor = resolveActor(actorRequest, organisationId);
        log.info("POST /notifications/{}/cancel-amend - Cancelling amendment userId={}",
            referenceNumber, userIdOf(actor));
        return ResponseEntity.ok(
            notificationService.cancelAmendNotification(referenceNumber, traceId, actor, organisationId));
    }

    @GetMapping
    @Operation(summary = "List notifications",
        description = "Returns a paginated list of import notifications. "
            + "Optional sort: arrivalDate,desc (default), arrivalDate,asc, createdAt,desc, createdAt,asc. "
            + "Optional referenceNumber: exact match against a complete notification reference number. "
            + "Optional category: live-animals (default) or germinal-products.")
    @ApiResponse(responseCode = "200", description = "Paginated notifications returned",
        content = @Content(schema = @Schema(implementation = NotificationPageResponse.class)))
    @Timed("controller.findDashboardPage.time")
    public NotificationPageResponse findDashboardPage(
        @RequestParam(defaultValue = "1") @Min(1) int page,
        @RequestParam(required = false) String sort,
        @RequestParam(required = false) String referenceNumber,
        @RequestParam(required = false) NotificationCategory category,
        @RequestHeader(value = TraderOrganisationHeaderFilter.ORGANISATION_ID_HEADER) String organisationId) {
        log.debug("GET /notifications?page={}&sort={}&referenceNumber={}&category={}",
            page, sort, referenceNumber, NotificationCategory.countedAsSetId(category));
        return notificationService.findDashboardPage(page, sort, referenceNumber, category, organisationId);
    }

    @GetMapping("/{referenceNumber}/fulfilments")
    @Operation(summary = "Get fulfilment view by reference number",
        description = "Returns the fulfilment-view projection (referenceNumber, concurrencyToken, status, category, created and submitted dates, opaque fulfilments payload, and whether an open amendment's answers differ from the submitted version) of the notification at the given reference.")
    @ApiResponse(responseCode = "200", description = "Fulfilment view returned",
        content = @Content(schema = @Schema(implementation = NotificationFulfilmentsView.class)))
    @ApiResponse(responseCode = "404", description = "Notification not found", content = @Content)
    @ApiResponse(responseCode = "403", description = "Notification belongs to another organisation", content = @Content)
    @Timed("controller.getFulfilments.time")
    public ResponseEntity<NotificationFulfilmentsView> findFulfilments(
        @Pattern(regexp = ReferenceNumberGenerator.REFERENCE_NUMBER_PATTERN) @PathVariable String referenceNumber,
        @RequestHeader(value = TraderOrganisationHeaderFilter.ORGANISATION_ID_HEADER) String organisationId) {
        log.debug("GET /notifications/{}/fulfilments - Fetching fulfilment view", referenceNumber);
        return ResponseEntity.ok(notificationService.findFulfilmentsView(referenceNumber, organisationId));
    }

    @GetMapping("/reference-numbers")
    @Operation(summary = "List notification reference numbers",
        description = "Returns a paginated list of notification reference numbers without loading full documents")
    @ApiResponse(responseCode = "200", description = "Paginated reference numbers returned",
        content = @Content(schema = @Schema(implementation = ReferenceNumberPageResponse.class)))
    @ApiResponse(responseCode = "401", description = "Unauthorised", content = @Content)
    @Timed("controller.getAllReferenceNumbers.time")
    public ReferenceNumberPageResponse findAllReferenceNumbers(
        @RequestParam(defaultValue = "0") @Min(0) int page) {
        log.debug("GET /notifications/reference-numbers?page={}", page);
        return notificationService.findAllReferenceNumbers(page);
    }

    @GetMapping("/{referenceNumber}/outbox-events")
    @Operation(summary = "Get outbox events for a notification",
        description = "Returns all outbox events for a notification reference number in chronological write order (aggregateVersion ascending)")
    @ApiResponse(responseCode = "200", description = "Events returned", content = @Content)
    @ApiResponse(responseCode = "401", description = "Unauthorised", content = @Content)
    @Timed("controller.getOutboxEvents.time")
    public List<OutboxEvent> getOutboxEvents(
        @Pattern(regexp = ReferenceNumberGenerator.REFERENCE_NUMBER_PATTERN) @PathVariable String referenceNumber) {
        log.debug("GET /notifications/{}/outbox-events - Fetching outbox events", referenceNumber);
        return outboxService.findByReferenceNumber(referenceNumber);
    }

    @PostMapping("/{referenceNumber}/replay")
    @Operation(summary = "Replay outbox events",
        description = "Re-publishes all outbox events for a notification to SNS FIFO in aggregate version order. "
            + "The outbox is read-only — no data is mutated. Each event is re-published with the same "
            + "MessageGroupId (aggregateId) and MessageDeduplicationId (eventId) as the original publish.")
    @ApiResponse(responseCode = "200", description = "Replay complete",
        content = @Content(schema = @Schema(implementation = ReplayResponse.class)))
    @ApiResponse(responseCode = "404", description = "No outbox events found for this notification", content = @Content)
    @ApiResponse(responseCode = "401", description = "Unauthorised", content = @Content)
    @Timed("controller.replayOutboxEvents.time")
    public ResponseEntity<ReplayResponse> replay(
        @Pattern(regexp = ReferenceNumberGenerator.REFERENCE_NUMBER_PATTERN) @PathVariable String referenceNumber,
        @RequestHeader(value = RequestTracingFilter.TRACE_ID_HEADER_PROPERTY, required = false, defaultValue = "") String traceId,
        @RequestHeader(value = HEADER_USER_ID, required = true) String userId) {
        log.info("POST /notifications/{}/replay - userId={}", referenceNumber, userId);
        int count = outboxReplayService.replay(referenceNumber, new AuditContext(traceId, userId));
        return ResponseEntity.ok(new ReplayResponse(count));
    }

    @PostMapping("/{referenceNumber}/soft-delete")
    @Operation(summary = "Soft-delete notification",
        description = "Transitions notification status to DELETED (soft delete). Only DRAFT, SUBMITTED and AMEND notifications can be deleted.")
    @ApiResponse(responseCode = "200", description = "Notification soft-deleted",
        content = @Content(schema = @Schema(implementation = NotificationAggregate.class)))
    @ApiResponse(responseCode = "400", description = "Notification not in a deletable state", content = @Content)
    @ApiResponse(responseCode = "401", description = "Unauthorised", content = @Content)
    @ApiResponse(responseCode = "404", description = "Notification not found", content = @Content)
    @Timed("controller.softDeleteNotification.time")
    public ResponseEntity<NotificationAggregate> softDelete(
        @Pattern(regexp = ReferenceNumberGenerator.REFERENCE_NUMBER_PATTERN) @PathVariable String referenceNumber,
        @RequestHeader(value = RequestTracingFilter.TRACE_ID_HEADER_PROPERTY, required = false, defaultValue = "") String traceId,
        @RequestBody(required = false) ActorRequest actorRequest,
        @RequestHeader(value = TraderOrganisationHeaderFilter.ORGANISATION_ID_HEADER) String organisationId) {
        Actor actor = resolveActor(actorRequest, organisationId);
        log.info("POST /notifications/{}/soft-delete - Soft deleting notification userId={}",
            referenceNumber, userIdOf(actor));
        return ResponseEntity.ok(
            notificationService.softDeleteNotification(referenceNumber, traceId, actor, organisationId));
    }

    private static Actor resolveActor(ActorRequest actorRequest, String organisationId) {
        if (actorRequest == null) {
            return null;
        }
        Actor actor = actorRequest.toActor();
        return Actor.builder()
            .id(actor.getId())
            .source(actor.getSource())
            .userType(actor.getUserType())
            .displayName(actor.getDisplayName())
            .organisationId(organisationId)
            .onBehalfOfOrganisationId(actor.getOnBehalfOfOrganisationId())
            .build();
    }

    private static String userIdOf(Actor actor) {
        return actor != null ? actor.getId() : null;
    }

    @DeleteMapping
    @Operation(summary = "Delete notifications", description = "Deletes notifications by reference numbers")
    @Timed("controller.deleteNotifications.time")
    public ResponseEntity<Void> delete(@RequestBody List<String> referenceNumbers,
        @RequestHeader(value = RequestTracingFilter.TRACE_ID_HEADER_PROPERTY, required = true) String traceId,
        @RequestHeader(value = NotificationController.HEADER_USER_ID, required = true) String userId) {
        if (referenceNumbers == null || referenceNumbers.isEmpty()) {
            return ResponseEntity.badRequest().build();
        }
        log.info("DELETE /notifications - Deleting notifications referenceNumbers={} userId={}",
            referenceNumbers, userId);
        notificationService.deleteByReferenceNumbers(referenceNumbers, new AuditContext(traceId, userId));
        return ResponseEntity.noContent().build();
    }
}
