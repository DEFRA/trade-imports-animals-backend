package uk.gov.defra.trade.imports.animals.outbox;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class OutboxAggregateIdsTest {

    @Test
    void aggregateIdOf_prefixesTheReferenceNumber() {
        assertThat(OutboxAggregateIds.aggregateIdOf("GBN-AG-26-ABC123"))
            .isEqualTo("Imports.Notification.GBN-AG.GBN-AG-26-ABC123");
    }

    @Test
    void referenceNumberOf_returnsTheBareReferenceForAnAggregateId() {
        String aggregateId = OutboxAggregateIds.aggregateIdOf("GBN-AG-26-ABC123");

        assertThat(OutboxAggregateIds.referenceNumberOf(aggregateId)).isEqualTo("GBN-AG-26-ABC123");
    }

    @Test
    void referenceNumberOf_returnsTheValueUnchangedWhenItHasNoPrefix() {
        assertThat(OutboxAggregateIds.referenceNumberOf("GBN-AG-26-ABC123")).isEqualTo("GBN-AG-26-ABC123");
    }
}
