package uk.gov.defra.trade.imports.animals.configuration;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.validation.ValidationAutoConfiguration;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;

class OutboxConfigTest {

    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
        .withConfiguration(AutoConfigurations.of(ValidationAutoConfiguration.class))
        .withUserConfiguration(OutboxProperties.class)
        .withPropertyValues(
            "outbox.poller.interval-ms=2000",
            "outbox.poller.batch-size=10",
            "outbox.poller.max-events-per-run=500",
            "outbox.poller.enabled=true",
            "outbox.sns.topic-arn=arn:aws:sns:eu-west-2:000000000000:test-topic.fifo");

    @Test
    void outboxConfig_shouldBind_whenTheSchemasReleaseTagIsSet() {
        contextRunner
            .withPropertyValues("outbox.schemas.release-tag=release-gbn-ag-20261216-01")
            .run(context -> assertThat(context.getBean(OutboxConfig.class).schemas().releaseTag())
                .isEqualTo("release-gbn-ag-20261216-01"));
    }

    @Test
    void outboxConfig_shouldBindTheShippedReleaseTag_whenNoEnvironmentValueIsSet() {
        contextRunner
            .withInitializer(new ConfigDataApplicationContextInitializer())
            .run(context -> assertThat(context.getBean(OutboxConfig.class).schemas().releaseTag())
                .isEqualTo("release-gbn-ag-20261216-01"));
    }

    @Test
    void outboxConfig_shouldFailToStart_whenTheSchemasReleaseTagIsBlank() {
        contextRunner
            .withPropertyValues("outbox.schemas.release-tag=")
            .run(context -> assertThat(context)
                .getFailure()
                .rootCause()
                .hasMessageContaining("schemas.releaseTag")
                .hasMessageContaining("must not be blank"));
    }

    @Test
    void outboxConfig_shouldFailToStart_whenNoSchemasReleaseIsConfigured() {
        contextRunner.run(context -> assertThat(context)
            .getFailure()
            .rootCause()
            .hasMessageContaining("'schemas'")
            .hasMessageContaining("must not be null"));
    }

    @Test
    void rawContentUrl_shouldAddressTheFileOnTheRawContentHostAtTheConfiguredTag() {
        OutboxConfig.Schemas schemas = new OutboxConfig.Schemas("release-gbn-ag-20261216-01");

        assertThat(schemas.rawContentUrl("schemas/profiles/imports/gb/gbn-ag-v1.schema.json"))
            .isEqualTo("https://raw.githubusercontent.com/DEFRA/trade-imports-schemas/"
                + "release-gbn-ag-20261216-01/schemas/profiles/imports/gb/gbn-ag-v1.schema.json");
    }

    @Configuration
    @EnableConfigurationProperties(OutboxConfig.class)
    static class OutboxProperties {}
}
