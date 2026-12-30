package uk.gov.defra.trade.imports.animals.testsupport;

import uk.gov.defra.trade.imports.animals.configuration.OutboxConfig;
import uk.gov.defra.trade.imports.animals.outbox.OutboxService;

public final class PublishedEventSchemaUris {

    private PublishedEventSchemaUris() {}

    public static String publishedEventSchemaUri(OutboxConfig outboxConfig, String schemaFileName) {
        return outboxConfig.schemas()
            .rawContentUrl(OutboxService.EVENT_SCHEMA_DIRECTORY + schemaFileName);
    }
}
