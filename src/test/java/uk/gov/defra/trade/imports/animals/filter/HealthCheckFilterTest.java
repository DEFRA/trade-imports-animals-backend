package uk.gov.defra.trade.imports.animals.filter;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.spi.FilterReply;
import java.util.Map;
import org.junit.jupiter.api.Test;
import uk.gov.defra.trade.imports.animals.logging.LogFields;

class HealthCheckFilterTest {

  private final HealthCheckFilter filter = new HealthCheckFilter();

  private static ILoggingEvent eventWithMdc(Map<String, String> mdc) {
    ILoggingEvent event = mock(ILoggingEvent.class);
    when(event.getMDCPropertyMap()).thenReturn(mdc);
    return event;
  }

  @Test
  void decide_deniesALineWhoseUrlPathIsTheHealthCheck() {
    assertThat(filter.decide(eventWithMdc(Map.of(LogFields.URL_PATH, "/health"))))
        .isEqualTo(FilterReply.DENY);
  }

  @Test
  void decide_isNeutralForALineWhoseUrlPathIsAnotherEndpoint() {
    assertThat(filter.decide(eventWithMdc(Map.of(LogFields.URL_PATH, "/notifications"))))
        .isEqualTo(FilterReply.NEUTRAL);
  }

  @Test
  void decide_isNeutralForALineWithNoUrlPath() {
    assertThat(filter.decide(eventWithMdc(Map.of()))).isEqualTo(FilterReply.NEUTRAL);
  }

  @Test
  void decide_isNeutralForALineWithNoMdc() {
    assertThat(filter.decide(eventWithMdc(null))).isEqualTo(FilterReply.NEUTRAL);
  }
}
