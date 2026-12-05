package uk.gov.defra.trade.imports.animals.outbox;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.spi.ILoggingEvent;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import uk.gov.defra.trade.imports.animals.testsupport.CapturedLogs;

class OutboxEventLogTest {

  private static final Logger LOG = LoggerFactory.getLogger(OutboxEventLogTest.class);

  @Test
  void about_carriesTheBareReferenceAndTheEventIdAndVersionOnTheLine() {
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

    ILoggingEvent line = CapturedLogs.assertOneLine(lines, Level.INFO, "Outbox event published");
    assertThat(CapturedLogs.keyValues(line))
        .containsEntry("event.reference", "GBN-AG-26-ABC123")
        .containsEntry("tenant.message", "eventId event-1, version 3")
        .hasSize(2);
  }
}
