package uk.gov.defra.trade.imports.animals.accompanyingdocument;

import java.util.Arrays;
import java.util.stream.Stream;
import org.slf4j.spi.LoggingEventBuilder;
import uk.gov.defra.trade.imports.animals.logging.LogFields;
import uk.gov.defra.trade.imports.animals.logging.NamedValuesText;

record UploadLogFields(String referenceNumber, String uploadId, String correlationId) {

  static UploadLogFields forNotification(String referenceNumber) {
    return new UploadLogFields(referenceNumber, null, null);
  }

  static UploadLogFields forUpload(String uploadId) {
    return new UploadLogFields(null, uploadId, null);
  }

  static UploadLogFields forCorrelationId(String correlationId) {
    return new UploadLogFields(null, null, correlationId);
  }

  static UploadLogFields of(UploadSession session) {
    return new UploadLogFields(
        session.getNotificationReferenceNumber(),
        session.getUploadId(),
        session.getCorrelationId());
  }

  static UploadLogFields of(AccompanyingDocument document) {
    return new UploadLogFields(
        document.getNotificationReferenceNumber(),
        document.getUploadId(),
        document.getCorrelationId());
  }

  UploadLogFields withUploadId(String uploadId) {
    return new UploadLogFields(referenceNumber, uploadId, correlationId);
  }

  UploadLogFields withCorrelationId(String correlationId) {
    return new UploadLogFields(referenceNumber, uploadId, correlationId);
  }

  LoggingEventBuilder addTo(LoggingEventBuilder line, Object... namesAndValues) {
    Object[] named =
        Stream.concat(
                Stream.of("uploadId", uploadId, "correlationId", correlationId),
                Arrays.stream(namesAndValues))
            .toArray();
    return LogFields.withTenantMessage(
        LogFields.withReference(line, referenceNumber), NamedValuesText.of(named));
  }
}
