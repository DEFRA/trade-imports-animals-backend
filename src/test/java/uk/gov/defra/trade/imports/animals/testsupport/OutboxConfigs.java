package uk.gov.defra.trade.imports.animals.testsupport;

import java.time.Duration;
import uk.gov.defra.trade.imports.animals.configuration.OutboxConfig;

/** {@link OutboxConfig} values built from the settings the service runs with. */
public final class OutboxConfigs {

    public static final String TOPIC_ARN = "arn:aws:sns:eu-west-2:000000000000:test-topic.fifo";
    public static final String SCHEMAS_RELEASE_TAG = "release-gbn-ag-20261214-01";

    private static final long INTERVAL_MS = 2000;
    private static final int BATCH_SIZE = 10;
    private static final int MAX_EVENTS_PER_RUN = 500;

    private OutboxConfigs() {}

    public static OutboxConfig outboxConfig() {
        return outboxConfigWithTopicArn(TOPIC_ARN);
    }

    public static OutboxConfig outboxConfigWithTopicArn(String topicArn) {
        return new OutboxConfig(poller(MAX_EVENTS_PER_RUN, null, null),
            new OutboxConfig.Sns(topicArn), schemas());
    }

    public static OutboxConfig outboxConfigWithMaxEventsPerRun(int maxEventsPerRun) {
        return new OutboxConfig(poller(maxEventsPerRun, null, null),
            new OutboxConfig.Sns(TOPIC_ARN), schemas());
    }

    public static OutboxConfig outboxConfigWithPollerLocks(
        Duration lockAtLeastFor, Duration lockAtMostFor) {
        return new OutboxConfig(poller(MAX_EVENTS_PER_RUN, lockAtLeastFor, lockAtMostFor),
            new OutboxConfig.Sns(TOPIC_ARN), schemas());
    }

    private static OutboxConfig.Poller poller(
        int maxEventsPerRun, Duration lockAtLeastFor, Duration lockAtMostFor) {
        return new OutboxConfig.Poller(
            INTERVAL_MS, BATCH_SIZE, maxEventsPerRun, lockAtLeastFor, lockAtMostFor, true);
    }

    private static OutboxConfig.Schemas schemas() {
        return new OutboxConfig.Schemas(SCHEMAS_RELEASE_TAG);
    }
}
