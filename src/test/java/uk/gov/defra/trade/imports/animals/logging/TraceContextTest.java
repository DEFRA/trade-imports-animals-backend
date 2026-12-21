package uk.gov.defra.trade.imports.animals.logging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;
import static uk.gov.defra.trade.imports.animals.logging.LogFields.TRACE_ID;
import static uk.gov.defra.trade.imports.animals.logging.LogFields.URL_PATH;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;

class TraceContextTest {

  @AfterEach
  void clearMdc() {
    MDC.clear();
  }

  @Test
  void runWithTraceId_shouldSetTheTraceIdWhileTheWorkRuns_andReturnWhatTheWorkReturns() {
    String traceIdSeenByTheWork = TraceContext.runWithTraceId("trace-1", () -> MDC.get(TRACE_ID));

    assertThat(traceIdSeenByTheWork).isEqualTo("trace-1");
  }

  @Test
  void runWithTraceId_shouldRemoveTheTraceIdAfterwards_whenThereWasNone() {
    TraceContext.runWithTraceId("trace-1", () -> null);

    assertThat(MDC.get(TRACE_ID)).isNull();
  }

  @Test
  void runWithTraceId_shouldLeaveTheTraceIdAsItIs_whenTheTraceIdIsBlank() {
    MDC.put(TRACE_ID, "enclosing-trace");

    String traceIdSeenByTheWork = TraceContext.runWithTraceId(" ", () -> MDC.get(TRACE_ID));

    assertThat(traceIdSeenByTheWork).isEqualTo("enclosing-trace");
    assertThat(MDC.get(TRACE_ID)).isEqualTo("enclosing-trace");
  }

  @Test
  void runWithTraceId_shouldPutBackTheEnclosingTraceIdAndLeaveOtherKeys_whenTheWorkThrows() {
    MDC.put(TRACE_ID, "enclosing-trace");
    MDC.put(URL_PATH, "/notifications");

    assertThatIllegalStateException()
        .isThrownBy(
            () ->
                TraceContext.runWithTraceId(
                    "trace-1",
                    () -> {
                      throw new IllegalStateException("work failed");
                    }));

    assertThat(MDC.get(TRACE_ID)).isEqualTo("enclosing-trace");
    assertThat(MDC.get(URL_PATH)).isEqualTo("/notifications");
  }
}
