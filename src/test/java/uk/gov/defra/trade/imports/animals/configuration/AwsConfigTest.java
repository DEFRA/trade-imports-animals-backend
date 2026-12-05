package uk.gov.defra.trade.imports.animals.configuration;

import static org.assertj.core.api.Assertions.assertThat;
import static uk.gov.defra.trade.imports.animals.testsupport.CapturedLogs.keyValues;
import static uk.gov.defra.trade.imports.animals.testsupport.CapturedLogs.loggedBy;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.spi.ILoggingEvent;
import java.util.List;
import org.junit.jupiter.api.Test;

class AwsConfigTest {

    private static final String ENDPOINT = "http://floci.example:4566";

    private AwsConfig awsConfigWith(AppAwsConfig appAwsConfig) {
        return new AwsConfig("eu-west-2", "audience", 300, appAwsConfig, null);
    }

    @Test
    void s3Client_withEndpointOverride_logsTheEndpointOnce() {
        AwsConfig awsConfig = awsConfigWith(new AppAwsConfig(ENDPOINT, "key", "secret"));

        List<ILoggingEvent> events = loggedBy(AwsConfig.class, () -> awsConfig.s3Client().close());

        assertThat(events).singleElement().satisfies(event -> {
            assertThat(event.getLevel()).isEqualTo(Level.INFO);
            assertThat(event.getFormattedMessage()).isEqualTo("Using S3 endpoint override");
            assertThat(keyValues(event).get("tenant.message")).isEqualTo("endpoint " + ENDPOINT);
        });
    }

    @Test
    void snsClient_withEndpointOverride_logsTheEndpointOnce() {
        AwsConfig awsConfig = awsConfigWith(new AppAwsConfig(ENDPOINT, "key", "secret"));

        List<ILoggingEvent> events = loggedBy(AwsConfig.class, () -> awsConfig.snsClient().close());

        assertThat(events).singleElement().satisfies(event -> {
            assertThat(event.getLevel()).isEqualTo(Level.INFO);
            assertThat(event.getFormattedMessage()).isEqualTo("Using SNS endpoint override");
            assertThat(keyValues(event).get("tenant.message")).isEqualTo("endpoint " + ENDPOINT);
        });
    }

    @Test
    void s3Client_withoutEndpointOverride_logsNothing() {
        AwsConfig awsConfig = awsConfigWith(new AppAwsConfig("", "", ""));

        List<ILoggingEvent> events = loggedBy(AwsConfig.class, () -> awsConfig.s3Client().close());

        assertThat(events).isEmpty();
    }
}
