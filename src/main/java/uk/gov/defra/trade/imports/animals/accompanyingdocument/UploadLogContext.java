package uk.gov.defra.trade.imports.animals.accompanyingdocument;

import java.util.Arrays;
import java.util.stream.Stream;
import org.slf4j.spi.LoggingEventBuilder;
import uk.gov.defra.trade.imports.animals.logging.LogFields;
import uk.gov.defra.trade.imports.animals.logging.NamedValuesText;

final class UploadLogContext {

  static final String UPLOAD_ID = "uploadId";
  static final String CORRELATION_ID = "correlationId";

  private UploadLogContext() {}

  static LoggingEventBuilder of(
      LoggingEventBuilder line,
      String referenceNumber,
      String uploadId,
      String correlationId,
      Object... namesAndValues) {
    Object[] named =
        Stream.concat(
                Stream.of(UPLOAD_ID, uploadId, CORRELATION_ID, correlationId),
                Arrays.stream(namesAndValues))
            .toArray();
    return LogFields.withTenantMessage(
        LogFields.withReference(line, referenceNumber), NamedValuesText.of(named));
  }
}
