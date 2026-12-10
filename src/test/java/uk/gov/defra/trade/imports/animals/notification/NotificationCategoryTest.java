package uk.gov.defra.trade.imports.animals.notification;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Arrays;
import org.junit.jupiter.api.Test;

class NotificationCategoryTest {

    @Test
    void fromSetId_shouldReturnTheCategoryEachSetIdNames() {
        assertThat(NotificationCategory.fromSetId("live-animals")).isEqualTo(NotificationCategory.LIVE_ANIMALS);
        assertThat(NotificationCategory.fromSetId("germinal-products"))
            .isEqualTo(NotificationCategory.GERMINAL_PRODUCTS);
    }

    @Test
    void fromSetId_shouldRefuseAnUnknownSetId() {
        assertThatThrownBy(() -> NotificationCategory.fromSetId("plants"))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("plants");
    }

    @Test
    void setId_shouldReturnTheIdFromSetIdAcceptsForEveryCategory() {
        for (NotificationCategory category : NotificationCategory.values()) {
            assertThat(NotificationCategory.fromSetId(category.setId())).isEqualTo(category);
        }
    }

    @Test
    void countedAs_shouldCountAMissingCategoryAsLiveAnimalsAndKeepAStoredOne() {
        assertThat(NotificationCategory.countedAs(null)).isEqualTo(NotificationCategory.LIVE_ANIMALS);
        assertThat(NotificationCategory.countedAs(NotificationCategory.LIVE_ANIMALS))
            .isEqualTo(NotificationCategory.LIVE_ANIMALS);
        assertThat(NotificationCategory.countedAs(NotificationCategory.GERMINAL_PRODUCTS))
            .isEqualTo(NotificationCategory.GERMINAL_PRODUCTS);
    }

    @Test
    void writesOutboxEvents_shouldBeTrueForLiveAnimalsAndAMissingCategoryAndFalseForGerminalProducts() {
        assertThat(NotificationCategory.writesOutboxEvents(NotificationCategory.LIVE_ANIMALS)).isTrue();
        assertThat(NotificationCategory.writesOutboxEvents(null)).isTrue();
        assertThat(NotificationCategory.writesOutboxEvents(NotificationCategory.GERMINAL_PRODUCTS)).isFalse();
    }

    @Test
    void storedValuesMatched_shouldMatchNoCategoryOnlyForLiveAnimals() {
        assertThat(NotificationCategory.LIVE_ANIMALS.storedValuesMatched())
            .isEqualTo(Arrays.asList(NotificationCategory.LIVE_ANIMALS, null));
        assertThat(NotificationCategory.GERMINAL_PRODUCTS.storedValuesMatched())
            .containsExactly(NotificationCategory.GERMINAL_PRODUCTS);
    }
}
