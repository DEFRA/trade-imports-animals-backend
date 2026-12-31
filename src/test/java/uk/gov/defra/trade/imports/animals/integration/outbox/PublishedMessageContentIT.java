package uk.gov.defra.trade.imports.animals.integration.outbox;

import static org.assertj.core.api.Assertions.assertThat;

import com.jayway.jsonpath.JsonPath;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.json.JsonAssert;
import org.springframework.test.json.JsonCompareMode;
import uk.gov.defra.trade.imports.animals.notification.NotificationStatus;
import uk.gov.defra.trade.imports.animals.outbox.Actor;
import uk.gov.defra.trade.imports.animals.outbox.OutboxAggregateIds;
import uk.gov.defra.trade.imports.animals.outbox.OutboxEvent;
import uk.gov.defra.trade.imports.animals.outbox.OutboxEventMetadata;
import uk.gov.defra.trade.imports.animals.outbox.OutboxEventType;
import uk.gov.defra.trade.imports.animals.outbox.OutboxPublishService;
import uk.gov.defra.trade.imports.animals.outbox.StatusChange;

class PublishedMessageContentIT extends OutboxIntegrationBase {

    @Autowired
    private OutboxPublishService outboxPublishService;

    @Test
    void publishUnpublishedEvents_shouldSendEveryEventFieldButPublishedAtWithItsStoredValue() {
        Actor trader = Actor.builder()
            .id("user-0001")
            .source("DEFRA_ID")
            .userType("TRADER")
            .displayName("Astra Rosales")
            .organisationId("5900002")
            .build();
        outboxEventRepository.save(OutboxEvent.builder()
            .eventId("event-content-0001")
            .aggregateId(OutboxAggregateIds.aggregateIdOf("GBN-AG-26-000777"))
            .aggregateType("Notification")
            .subType("GBN-AG")
            .aggregateVersion(2L)
            .eventType(OutboxEventType.NOTIFICATION_SUBMITTED.value())
            .timestamp(Instant.parse("2026-12-31T10:15:30.120Z"))
            .data(Map.of(
                "exchangedDocument", Map.of("identifier", "GBN-AG-26-000777", "versionId", "2"),
                "quantity", 40,
                "chilled", true,
                "lines", List.of("first", "second")))
            .metadata(OutboxEventMetadata.builder()
                .correlationId("trace-content-0001")
                .schemaVersion("1.0.0")
                .schemaUri("https://example.test/schemas/submitted.schema.json")
                .build())
            .actor(trader)
            .statusChanges(List.of(StatusChange.builder()
                .status(NotificationStatus.SUBMITTED)
                .dateChanged(Instant.parse("2026-12-31T10:15:30Z"))
                .actor(trader)
                .build()))
            .organisationId("5900002")
            .build());

        assertThat(outboxPublishService.publishUnpublishedEvents()).isEqualTo(1);

        String publishedMessage = JsonPath.read(awaitSqsMessage().body(), "$.Message");
        JsonAssert.comparator(JsonCompareMode.STRICT).assertIsMatch("""
            {
              "eventId": "event-content-0001",
              "aggregateId": "Imports.Notification.GBN-AG.GBN-AG-26-000777",
              "aggregateType": "Notification",
              "subType": "GBN-AG",
              "aggregateVersion": 2,
              "eventType": "uk.gov.defra.imports.notification.NotificationSubmitted",
              "timestamp": "2026-12-31T10:15:30.120Z",
              "data": {
                "exchangedDocument": {"identifier": "GBN-AG-26-000777", "versionId": "2"},
                "quantity": 40,
                "chilled": true,
                "lines": ["first", "second"]
              },
              "metadata": {
                "correlationId": "trace-content-0001",
                "schemaVersion": "1.0.0",
                "schemaUri": "https://example.test/schemas/submitted.schema.json"
              },
              "actor": {
                "id": "user-0001",
                "source": "DEFRA_ID",
                "userType": "TRADER",
                "displayName": "Astra Rosales",
                "organisationId": "5900002"
              },
              "statusChanges": [
                {
                  "status": "SUBMITTED",
                  "dateChanged": "2026-12-31T10:15:30Z",
                  "actor": {
                    "id": "user-0001",
                    "source": "DEFRA_ID",
                    "userType": "TRADER",
                    "displayName": "Astra Rosales",
                    "organisationId": "5900002"
                  }
                }
              ],
              "organisationId": "5900002"
            }
            """, publishedMessage);
    }
}
