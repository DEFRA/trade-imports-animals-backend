package uk.gov.defra.trade.imports.animals.notification;

import io.micrometer.core.annotation.Timed;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Pattern;
import java.util.List;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import uk.gov.defra.trade.imports.animals.filter.RequestTracingFilter;
import uk.gov.defra.trade.imports.animals.logging.LogFields;
import uk.gov.defra.trade.imports.animals.logging.NamedValuesText;
import uk.gov.defra.trade.imports.animals.outbox.OutboxEvent;
import uk.gov.defra.trade.imports.animals.outbox.OutboxReplayService;
import uk.gov.defra.trade.imports.animals.outbox.OutboxService;

/**
 * The notification endpoints the administration service calls, which act across organisations
 * rather than within one. Every route declared here is named by {@code AdminNotificationRoutes}.
 */
@RestController
@RequestMapping("/notifications")
@Tag(name = "Notification admin API",
    description = "Privileged notification operations for the animals journey")
@Slf4j
@RequiredArgsConstructor
@Validated
public class AdminNotificationController {

    private final NotificationService notificationService;
    private final OutboxService outboxService;
    private final OutboxReplayService outboxReplayService;

    @GetMapping("/reference-numbers")
    @Operation(summary = "List notification reference numbers",
        description = "Returns a paginated list of notification reference numbers without loading full documents")
    @ApiResponse(responseCode = "200", description = "Paginated reference numbers returned",
        content = @Content(schema = @Schema(implementation = ReferenceNumberPageResponse.class)))
    @ApiResponse(responseCode = "401", description = "Unauthorised", content = @Content)
    @Timed("controller.getAllReferenceNumbers.time")
    public ReferenceNumberPageResponse findAllReferenceNumbers(
        @RequestParam(defaultValue = "0") @Min(0) int page) {
        LogFields.withTenantMessage(log.atDebug(), NamedValuesText.of("page", page))
            .log("Reference numbers page requested");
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
        LogFields.withReference(log.atDebug(), referenceNumber).log("Outbox events requested");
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
    @ApiResponse(responseCode = "500", description = "An event could not be published; the replay is recorded as failed", content = @Content)
    @Timed("controller.replayOutboxEvents.time")
    public ResponseEntity<ReplayResponse> replay(
        @Pattern(regexp = ReferenceNumberGenerator.REFERENCE_NUMBER_PATTERN) @PathVariable String referenceNumber,
        @RequestHeader(value = RequestTracingFilter.TRACE_ID_HEADER_PROPERTY, required = false, defaultValue = "") String traceId,
        @RequestHeader(value = NotificationController.HEADER_USER_ID) String userId) {
        LogFields.withUserId(LogFields.withReference(log.atInfo(), referenceNumber), userId)
            .log("Outbox replay requested");
        int count = outboxReplayService.replay(referenceNumber, new AuditContext(traceId, userId));
        return ResponseEntity.ok(new ReplayResponse(count));
    }

    @DeleteMapping
    @Operation(summary = "Delete notifications", description = "Deletes notifications by reference numbers")
    @ApiResponse(responseCode = "204", description = "Notifications deleted")
    @ApiResponse(responseCode = "400", description = "No reference numbers supplied", content = @Content)
    @ApiResponse(responseCode = "401", description = "Unauthorised", content = @Content)
    @ApiResponse(responseCode = "404", description = "At least one reference number does not exist", content = @Content)
    @Timed("controller.deleteNotifications.time")
    public ResponseEntity<Void> delete(@RequestBody List<String> referenceNumbers,
        @RequestHeader(value = RequestTracingFilter.TRACE_ID_HEADER_PROPERTY, required = true) String traceId,
        @RequestHeader(value = NotificationController.HEADER_USER_ID, required = true) String userId) {
        if (referenceNumbers == null || referenceNumbers.isEmpty()) {
            return ResponseEntity.badRequest().build();
        }
        LogFields.withUserId(
                LogFields.withTenantMessage(
                    log.atInfo(), NamedValuesText.of(NotificationLogFields.NOTIFICATION_COUNT, referenceNumbers.size())),
                userId)
            .log("Delete of notifications requested");
        notificationService.deleteByReferenceNumbers(referenceNumbers, new AuditContext(traceId, userId));
        return ResponseEntity.noContent().build();
    }

    @DeleteMapping("/all")
    @Operation(summary = "Delete every notification",
        description = "Deletes every notification in the journey, whatever its status, along with every accompanying document and upload session, and answers with how many notifications went")
    @ApiResponse(responseCode = "200", description = "Notifications deleted",
        content = @Content(schema = @Schema(implementation = DeleteAllResponse.class)))
    @ApiResponse(responseCode = "401", description = "Unauthorised", content = @Content)
    @Timed("controller.deleteAllNotifications.time")
    public ResponseEntity<DeleteAllResponse> deleteAll(
        @RequestHeader(value = RequestTracingFilter.TRACE_ID_HEADER_PROPERTY, required = true) String traceId,
        @RequestHeader(value = NotificationController.HEADER_USER_ID, required = true) String userId) {
        LogFields.withUserId(log.atInfo(), userId).log("Delete of all notifications requested");
        int notificationsDeleted = notificationService.deleteAll(new AuditContext(traceId, userId));
        return ResponseEntity.ok(new DeleteAllResponse(notificationsDeleted));
    }
}
