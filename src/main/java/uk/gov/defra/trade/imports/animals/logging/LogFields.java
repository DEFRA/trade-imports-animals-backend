package uk.gov.defra.trade.imports.animals.logging;

import org.slf4j.spi.LoggingEventBuilder;

/**
 * The keys of the key-value pairs a log line carries its context in, each a field CDP keeps.
 */
public final class LogFields {

  public static final String EVENT_REFERENCE = "event.reference";
  public static final String EVENT_REASON = "event.reason";
  public static final String USER_ID = "user.id";
  public static final String TENANT_MESSAGE = "tenant.message";
  public static final String UPLOAD_ID = "uploadId";
  public static final String CORRELATION_ID = "correlationId";

  private LogFields() {}

  /**
   * Adds the notification reference and the named values a line decided on, leaving out whichever
   * is null.
   *
   * @param line the line being built
   * @param referenceNumber the notification reference, or null
   * @param tenantMessage the text {@link NamedValuesText#of} wrote, or null
   * @return the line
   */
  public static LoggingEventBuilder withContext(
      LoggingEventBuilder line, String referenceNumber, String tenantMessage) {
    LoggingEventBuilder described = line;
    if (referenceNumber != null) {
      described = described.addKeyValue(EVENT_REFERENCE, referenceNumber);
    }
    if (tenantMessage != null) {
      described = described.addKeyValue(TENANT_MESSAGE, tenantMessage);
    }
    return described;
  }
}
