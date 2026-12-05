package uk.gov.defra.trade.imports.animals.outbox;

public final class OutboxAggregateIds {

    private static final String AGGREGATE_ID_PREFIX = "Imports.Notification.GBN-AG.";

    private OutboxAggregateIds() {
    }

    public static String aggregateIdOf(String referenceNumber) {
        return AGGREGATE_ID_PREFIX + referenceNumber;
    }

    public static String referenceNumberOf(String aggregateId) {
        return aggregateId.startsWith(AGGREGATE_ID_PREFIX)
            ? aggregateId.substring(AGGREGATE_ID_PREFIX.length())
            : aggregateId;
    }
}
