package uk.gov.defra.trade.imports.animals.configuration;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/** Configuration for the transactional outbox SNS relay. */
@Validated
@ConfigurationProperties(prefix = "outbox")
public record OutboxConfig(
    @Valid @NotNull Poller poller,
    @Valid @NotNull Sns sns,
    @Valid @NotNull Schemas schemas) {

    public record Poller(
        @Positive long intervalMs,
        @Positive int batchSize,
        @Positive int maxEventsPerRun,
        Duration lockAtLeastFor,
        Duration lockAtMostFor,
        boolean enabled) {

        public Poller {
            if (intervalMs <= 0) {
                throw new IllegalArgumentException("outbox.poller.interval-ms must be positive");
            }
            if (batchSize <= 0) {
                batchSize = 10;
            }
            if (maxEventsPerRun <= 0) {
                maxEventsPerRun = 500;
            }
            if (lockAtLeastFor == null) {
                lockAtLeastFor = Duration.ofSeconds(1);
            }
            if (lockAtMostFor == null) {
                lockAtMostFor = Duration.ofSeconds(30);
            }
        }
    }

    public record Sns(@NotBlank String topicArn) {}

    /**
     * The {@code DEFRA/trade-imports-schemas} release the published events are validated against.
     */
    public record Schemas(@NotBlank String releaseTag) {

        private static final String RAW_CONTENT_HOST =
            "https://raw.githubusercontent.com/DEFRA/trade-imports-schemas/";

        /** The raw-content URL of a file in that repository, at the configured release tag. */
        public String rawContentUrl(String repositoryPath) {
            return RAW_CONTENT_HOST + releaseTag + "/" + repositoryPath;
        }
    }
}
