package uk.gov.defra.trade.imports.animals.outbox;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.spi.ILoggingEvent;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import uk.gov.defra.trade.imports.animals.testsupport.CapturedLogs;

class OutboxEventLogTest {

  private static final Logger LOG = LoggerFactory.getLogger(OutboxEventLogTest.class);

  @Test
  void about_carriesTheReferenceNumberAndTheEventIdAndVersionOnTheLine() {
    OutboxEvent event =
        OutboxEvent.builder()
            .aggregateId(OutboxAggregateIds.aggregateIdOf("GBN-AG-26-ABC123"))
            .eventId("event-1")
            .aggregateVersion(3L)
            .build();

    List<ILoggingEvent> lines =
        CapturedLogs.loggedBy(
            OutboxEventLogTest.class,
            Level.INFO,
            () -> OutboxEventLog.about(LOG.atInfo(), event).log("Outbox event published"));

    CapturedLogs.assertOneLineWithFields(
        lines,
        Level.INFO,
        "Outbox event published",
        Map.of(
            "event.reference", "GBN-AG-26-ABC123",
            "tenant.message", "eventId event-1, version 3"));
  }
}
