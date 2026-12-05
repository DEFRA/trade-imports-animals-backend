package uk.gov.defra.trade.imports.animals.notification;

import java.util.Optional;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import uk.gov.defra.trade.imports.animals.configuration.NotificationTtlConfig;
import uk.gov.defra.trade.imports.animals.logging.LogFields;
import uk.gov.defra.trade.imports.animals.logging.NamedValuesText;

@Slf4j
@Component
public class NotificationExpiryStampingLog {

    private static final String ENVIRONMENT = "environment";

    private final NotificationTtlConfig ttlConfig;

    public NotificationExpiryStampingLog(NotificationTtlConfig ttlConfig) {
        this.ttlConfig = ttlConfig;
    }

    /**
     * Logs once the application is ready whether new notifications get an expiry stamped in this
     * environment and, when they do not, why.
     */
    @EventListener(ApplicationReadyEvent.class)
    public void logExpiryStamping() {
        String environment = ttlConfig.environment();
        Optional<Integer> daysToStamp = ttlConfig.daysToStamp();
        if (daysToStamp.isPresent()) {
            LogFields.withContext(
                    log.atInfo(),
                    null,
                    NamedValuesText.of("days", daysToStamp.get(), ENVIRONMENT, environment))
                .log("Notification expiry stamping is on");
        } else if (ttlConfig.isProd()) {
            LogFields.withContext(log.atInfo(), null, NamedValuesText.of(ENVIRONMENT, environment))
                .log("Notification expiry stamping is off, environment is prod");
        } else {
            LogFields.withContext(log.atInfo(), null, NamedValuesText.of(ENVIRONMENT, environment))
                .log("Notification expiry stamping is off, no days set");
        }
    }
}
