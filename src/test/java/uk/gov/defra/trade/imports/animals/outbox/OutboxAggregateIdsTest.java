package uk.gov.defra.trade.imports.animals.outbox;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class OutboxAggregateIdsTest {

    @Test
    void aggregateIdOf_shouldPrefixTheReferenceNumber() {
        assertThat(OutboxAggregateIds.aggregateIdOf("GBN-AG-26-ABC123"))
            .isEqualTo("Imports.Notification.GBN-AG.GBN-AG-26-ABC123");
    }

    @Test
    void referenceNumberOf_shouldReturnTheReferenceNumber_whenGivenAnAggregateId() {
        String aggregateId = OutboxAggregateIds.aggregateIdOf("GBN-AG-26-ABC123");

        assertThat(OutboxAggregateIds.referenceNumberOf(aggregateId)).isEqualTo("GBN-AG-26-ABC123");
    }
}
