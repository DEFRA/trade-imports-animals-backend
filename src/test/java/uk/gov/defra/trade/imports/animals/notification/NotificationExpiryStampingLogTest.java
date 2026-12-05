package uk.gov.defra.trade.imports.animals.notification;

import static org.assertj.core.api.Assertions.assertThat;
import static uk.gov.defra.trade.imports.animals.testsupport.CapturedLogs.loggedBy;
import static uk.gov.defra.trade.imports.animals.testsupport.CapturedLogs.keyValues;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import uk.gov.defra.trade.imports.animals.configuration.NotificationTtlConfig;

class NotificationExpiryStampingLogTest {

    private static List<String> linesLoggedBy(NotificationTtlConfig ttlConfig) {
        return loggedBy(NotificationExpiryStampingLog.class,
                new NotificationExpiryStampingLog(ttlConfig)::logExpiryStamping)
            .stream()
            .map(event -> event.getFormattedMessage() + " | " + keyValues(event).get("tenant.message"))
            .toList();
    }

    @Test
    void logExpiryStamping_shouldGiveDaysAndEnvironment_whenStampingIsOn() {
        assertThat(linesLoggedBy(new NotificationTtlConfig(7, "dev")))
            .containsExactly("Notification expiry stamping is on | days 7, environment dev");
    }

    @Test
    void logExpiryStamping_shouldNameProdAsTheReason_whenDaysAreSetInProd() {
        assertThat(linesLoggedBy(new NotificationTtlConfig(7, "prod")))
            .containsExactly("Notification expiry stamping is off, environment is prod | environment prod");
    }

    @Test
    void logExpiryStamping_shouldNameMissingDaysAsTheReason_whenNoDaysAreSetOutsideProd() {
        assertThat(linesLoggedBy(new NotificationTtlConfig(null, "dev")))
            .containsExactly("Notification expiry stamping is off, no days set | environment dev");
    }

    @Test
    void logExpiryStamping_shouldListenForTheApplicationBeingReady() throws NoSuchMethodException {
        EventListener listener = NotificationExpiryStampingLog.class
            .getMethod("logExpiryStamping")
            .getAnnotation(EventListener.class);

        assertThat(listener.value()).containsExactly(ApplicationReadyEvent.class);
    }
}
