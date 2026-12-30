package uk.gov.defra.trade.imports.animals.outbox;

import java.util.EnumSet;
import java.util.Set;

/**
 * Names of the outbox event types emitted by the notification lifecycle, each carrying the
 * wire value downstream consumers see and the file name of its governing event schema in
 * {@code DEFRA/trade-imports-schemas}.
 */
public enum OutboxEventType {

    NOTIFICATION_SUBMITTED(
        "NotificationSubmitted",
        "gbn-ag-event-notification-submitted-v1.schema.json"),
    NOTIFICATION_SUBMISSION_AMENDED(
        "NotificationSubmissionAmended",
        "gbn-ag-event-notification-submission-amended-v1.schema.json"),
    NOTIFICATION_EDITED(
        "NotificationEdited",
        "gbn-ag-event-notification-edited-v1.schema.json"),
    NOTIFICATION_CREATED(
        "NotificationCreated",
        "gbn-ag-event-notification-created-v1.schema.json"),
    NOTIFICATION_AMENDMENT_REQUESTED(
        "NotificationAmendmentRequested",
        "gbn-ag-event-notification-amendment-requested-v1.schema.json"),
    NOTIFICATION_AMENDMENT_CANCELLED(
        "NotificationAmendmentCancelled",
        "gbn-ag-event-notification-amendment-cancelled-v1.schema.json"),
    NOTIFICATION_DELETED(
        "NotificationDeleted",
        "gbn-ag-event-notification-deleted-v1.schema.json"),
    NOTIFICATION_SUBMISSION_DELETED(
        "NotificationSubmissionDeleted",
        "gbn-ag-event-notification-submission-deleted-v1.schema.json");

    /** Event types that represent a submission and therefore increment versionId. */
    public static final Set<OutboxEventType> SUBMISSION_EVENTS = EnumSet.of(
        NOTIFICATION_SUBMITTED,
        NOTIFICATION_SUBMISSION_AMENDED);

    private final String value;
    private final String schemaFileName;

    OutboxEventType(String value, String schemaFileName) {
        this.value = "uk.gov.defra.imports.notification." + value;
        this.schemaFileName = schemaFileName;
    }

    public String value() {
        return value;
    }

    public String schemaFileName() {
        return schemaFileName;
    }
}
