package uk.gov.defra.trade.imports.animals.outbox;

import org.slf4j.spi.LoggingEventBuilder;
import uk.gov.defra.trade.imports.animals.logging.LogFields;
import uk.gov.defra.trade.imports.animals.logging.NamedValuesText;

final class OutboxEventLog {

    private OutboxEventLog() {
    }

    static LoggingEventBuilder about(LoggingEventBuilder line, OutboxEvent event) {
        return LogFields.withTenantMessage(
            LogFields.withReference(line, OutboxAggregateIds.referenceNumberOf(event.getAggregateId())),
            NamedValuesText.of(
                "eventId", event.getEventId(), "version", event.getAggregateVersion()));
    }
}
