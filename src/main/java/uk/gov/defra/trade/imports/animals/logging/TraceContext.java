package uk.gov.defra.trade.imports.animals.logging;

import static uk.gov.defra.trade.imports.animals.logging.LogFields.TRACE_ID;

import java.util.function.Supplier;
import org.slf4j.MDC;

public final class TraceContext {

  private TraceContext() {}

  /**
   * Runs the work with the trace id on its log lines, then puts back the trace id there was before.
   *
   * @param traceId the trace id to log under; when blank, the work runs with the trace id as it is
   * @param work the work to run
   * @return what the work returns
   */
  public static <T> T runWithTraceId(String traceId, Supplier<T> work) {
    if (traceId == null || traceId.isBlank()) {
      return work.get();
    }
    String enclosingTraceId = MDC.get(TRACE_ID);
    MDC.put(TRACE_ID, traceId);
    try {
      return work.get();
    } finally {
      if (enclosingTraceId == null) {
        MDC.remove(TRACE_ID);
      } else {
        MDC.put(TRACE_ID, enclosingTraceId);
      }
    }
  }
}
