package uk.gov.defra.trade.imports.animals.outbox;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class OutboxEventTypeTest {

    @Test
    void notificationSubmitted_schemaFileName_matchesGoverningSchema() {
        assertThat(OutboxEventType.NOTIFICATION_SUBMITTED.schemaFileName())
            .isEqualTo("gbn-ag-event-notification-submitted-v1.schema.json");
    }

    @Test
    void notificationSubmissionAmended_schemaFileName_matchesGoverningSchema() {
        assertThat(OutboxEventType.NOTIFICATION_SUBMISSION_AMENDED.schemaFileName())
            .isEqualTo("gbn-ag-event-notification-submission-amended-v1.schema.json");
    }

    @Test
    void notificationEdited_schemaFileName_matchesGoverningSchema() {
        assertThat(OutboxEventType.NOTIFICATION_EDITED.schemaFileName())
            .isEqualTo("gbn-ag-event-notification-edited-v1.schema.json");
    }

    @Test
    void notificationCreated_schemaFileName_matchesGoverningSchema() {
        assertThat(OutboxEventType.NOTIFICATION_CREATED.schemaFileName())
            .isEqualTo("gbn-ag-event-notification-created-v1.schema.json");
    }

    @Test
    void notificationAmendmentRequested_schemaFileName_matchesGoverningSchema() {
        assertThat(OutboxEventType.NOTIFICATION_AMENDMENT_REQUESTED.schemaFileName())
            .isEqualTo("gbn-ag-event-notification-amendment-requested-v1.schema.json");
    }

    @Test
    void notificationAmendmentCancelled_schemaFileName_matchesGoverningSchema() {
        assertThat(OutboxEventType.NOTIFICATION_AMENDMENT_CANCELLED.schemaFileName())
            .isEqualTo("gbn-ag-event-notification-amendment-cancelled-v1.schema.json");
    }

    @Test
    void notificationDeleted_schemaFileName_matchesGoverningSchema() {
        assertThat(OutboxEventType.NOTIFICATION_DELETED.schemaFileName())
            .isEqualTo("gbn-ag-event-notification-deleted-v1.schema.json");
    }

    @Test
    void notificationSubmissionDeleted_schemaFileName_matchesGoverningSchema() {
        assertThat(OutboxEventType.NOTIFICATION_SUBMISSION_DELETED.schemaFileName())
            .isEqualTo("gbn-ag-event-notification-submission-deleted-v1.schema.json");
    }

    @Test
    void allEventTypes_haveCorrectNamespacePrefix() {
        String expectedPrefix = "uk.gov.defra.imports.notification.";
        for (OutboxEventType type : OutboxEventType.values()) {
            assertThat(type.value())
                .as("wire value for %s", type)
                .startsWith(expectedPrefix);
        }
    }
}
