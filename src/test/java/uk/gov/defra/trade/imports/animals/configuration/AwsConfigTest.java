package uk.gov.defra.trade.imports.animals.configuration;

import static org.assertj.core.api.Assertions.assertThat;
import static uk.gov.defra.trade.imports.animals.testsupport.CapturedLogs.assertOneLineWithFields;
import static uk.gov.defra.trade.imports.animals.testsupport.CapturedLogs.loggedBy;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.spi.ILoggingEvent;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class AwsConfigTest {

    private static final String ENDPOINT = "http://floci.example:4566";

    private AwsConfig awsConfigWith(AppAwsConfig appAwsConfig) {
        return new AwsConfig("eu-west-2", appAwsConfig, null, new ProxyConfig(""));
    }

    @Test
    void s3Client_withEndpointOverride_logsTheEndpointOnce() {
        AwsConfig awsConfig = awsConfigWith(new AppAwsConfig(ENDPOINT, "key", "secret"));

        List<ILoggingEvent> events = loggedBy(AwsConfig.class, () -> awsConfig.s3Client().close());

        assertOneLineWithFields(
            events,
            Level.INFO,
            "Using S3 endpoint override",
            Map.of("tenant.message", "endpoint " + ENDPOINT));
    }

    @Test
    void snsClient_withEndpointOverride_logsTheEndpointOnce() {
        AwsConfig awsConfig = awsConfigWith(new AppAwsConfig(ENDPOINT, "key", "secret"));

        List<ILoggingEvent> events = loggedBy(AwsConfig.class, () -> awsConfig.snsClient().close());

        assertOneLineWithFields(
            events,
            Level.INFO,
            "Using SNS endpoint override",
            Map.of("tenant.message", "endpoint " + ENDPOINT));
    }

    @Test
    void s3Client_withoutEndpointOverride_logsNothing() {
        AwsConfig awsConfig = awsConfigWith(new AppAwsConfig("", "", ""));

        List<ILoggingEvent> events = loggedBy(AwsConfig.class, () -> awsConfig.s3Client().close());

        assertThat(events).isEmpty();
    }

}
