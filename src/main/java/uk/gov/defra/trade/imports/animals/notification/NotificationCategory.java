package uk.gov.defra.trade.imports.animals.notification;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonValue;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * The kind of import a notification is. A notification stored with no category counts as
 * {@link #LIVE_ANIMALS}.
 */
public enum NotificationCategory {

    LIVE_ANIMALS("live-animals"),
    GERMINAL_PRODUCTS("germinal-products");

    private final String setId;

    NotificationCategory(String setId) {
        this.setId = setId;
    }

    @JsonCreator
    public static NotificationCategory fromSetId(String setId) {
        return Arrays.stream(values())
            .filter(category -> category.setId.equals(setId))
            .findFirst()
            .orElseThrow(() -> new IllegalArgumentException("Unknown notification category: " + setId));
    }

    @JsonValue
    public String setId() {
        return setId;
    }

    /** Returns the category a stored value counts as; a record with none counts as live animals. */
    public static NotificationCategory countedAs(NotificationCategory stored) {
        return stored == null ? LIVE_ANIMALS : stored;
    }

    /** Returns the set id a stored value counts as; a record with none counts as live animals. */
    public static String countedAsSetId(NotificationCategory stored) {
        return countedAs(stored).setId();
    }

    /** Returns whether a notification stored with this value writes outbox events; a record with none counts as live animals. */
    public static boolean writesOutboxEvents(NotificationCategory stored) {
        return countedAs(stored) == LIVE_ANIMALS;
    }

    /** Returns the stored values a list of this category matches; live animals also matches none. */
    public List<NotificationCategory> storedValuesMatched() {
        return this == LIVE_ANIMALS
            ? Arrays.asList(LIVE_ANIMALS, null)
            : Collections.singletonList(this);
    }
}
