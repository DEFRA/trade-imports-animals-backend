package uk.gov.defra.trade.imports.animals.outbox;

import lombok.Builder;
import lombok.Value;
import lombok.extern.jackson.Jacksonized;

@Value
@Builder
@Jacksonized
public class OutboxEventMetadata {

    String correlationId;
    String schemaVersion;
    String schemaUri;
}
