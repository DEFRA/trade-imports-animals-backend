package uk.gov.defra.trade.imports.animals.testsupport;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;

public final class ExternalCallLines {

  private ExternalCallLines() {}

  public static Map<String, Object> untimedFailureLineFields(String action, Throwable cause) {
    Map<String, Object> fields = new LinkedHashMap<>();
    fields.put("event.category", "external-call");
    fields.put("event.action", action);
    fields.put("event.outcome", "failure");
    fields.put("error.type", cause.getClass().getName());
    if (cause.getMessage() != null) {
      fields.put("error.message", cause.getMessage());
    }
    return fields;
  }

  public static Map<String, Object> timedFailureLineFields(
      String action, Duration elapsed, Throwable cause) {
    Map<String, Object> fields = untimedFailureLineFields(action, cause);
    fields.put("event.duration", elapsed.toNanos());
    return fields;
  }
}
