package uk.gov.defra.trade.imports.animals.configuration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static uk.gov.defra.trade.imports.animals.testsupport.CapturedLogs.assertCause;
import static uk.gov.defra.trade.imports.animals.testsupport.CapturedLogs.assertOneLine;
import static uk.gov.defra.trade.imports.animals.testsupport.CapturedLogs.keyValues;
import static uk.gov.defra.trade.imports.animals.testsupport.CapturedLogs.loggedBy;
import static uk.gov.defra.trade.imports.animals.utils.TransientMongoFailure.unknownCommitResultOnServerShutdown;
import static uk.gov.defra.trade.imports.animals.utils.TransientMongoFailure.writeConflictOnOutboxCreation;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.spi.ILoggingEvent;
import com.mongodb.MongoException;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.data.mongodb.MongoDatabaseFactory;

class CommitRetryingMongoTransactionManagerTest {

    private static final long RETRY_WINDOW_MS = 1000;
    private static final long BACKOFF_MS = 10;

    @Test
    void doCommit_shouldCommitOnce_whenTheCommitSucceeds() throws Exception {
        CommitProbe probe = new CommitProbe(RETRY_WINDOW_MS);

        probe.commit();

        assertThat(probe.commits()).isEqualTo(1);
    }

    @Test
    void doCommit_shouldReCommitAndSucceed_whenTheFirstCommitResultIsUnknown() throws Exception {
        CommitProbe probe = new CommitProbe(RETRY_WINDOW_MS);
        probe.failNextCommits(1, unknownCommitResultOnServerShutdown());

        probe.commit();

        assertThat(probe.commits()).isEqualTo(2);
    }

    @Test
    void doCommit_shouldPropagate_whenTheCommitFailsWithoutTheUnknownResultLabel() {
        MongoException failure = writeConflictOnOutboxCreation();
        CommitProbe probe = new CommitProbe(RETRY_WINDOW_MS);
        probe.failNextCommits(Integer.MAX_VALUE, failure);

        assertThatThrownBy(probe::commit).isSameAs(failure);

        assertThat(probe.commits()).isEqualTo(1);
    }

    @Test
    void doCommit_shouldRethrowTheFailureAndLogEachUnknownResult_whenTheRetryDeadlinePasses() {
        MongoException failure = unknownCommitResultOnServerShutdown();
        CommitProbe probe = new CommitProbe(RETRY_WINDOW_MS);
        probe.failNextCommits(Integer.MAX_VALUE, failure);

        List<ILoggingEvent> events = loggedBy(
            CommitRetryingMongoTransactionManager.class,
            () -> assertThatThrownBy(probe::commit).isSameAs(failure));

        assertThat(probe.commits()).isGreaterThan(1);
        List<ILoggingEvent> warnings =
            events.stream().filter(event -> event.getLevel() == Level.WARN).toList();
        assertThat(warnings).hasSize(probe.commits());
        for (int attempt = 1; attempt <= warnings.size(); attempt++) {
            ILoggingEvent warning = warnings.get(attempt - 1);
            assertThat(warning.getFormattedMessage()).isEqualTo("Mongo commit result unknown");
            assertThat(keyValues(warning)).containsEntry("tenant.message", "attempt " + attempt);
            assertCause(warning, failure.getClass(), failure.getMessage());
        }
        ILoggingEvent error = assertOneLine(
            events.stream().filter(event -> event.getLevel() == Level.ERROR).toList(),
            Level.ERROR,
            "Mongo commit result still unknown");
        assertThat(keyValues(error)).containsEntry(
            "tenant.message",
            "attempts " + probe.commits() + ", retryTimeoutMs " + RETRY_WINDOW_MS);
        assertCause(error, failure.getClass(), failure.getMessage());
    }

    private static final class CommitProbe extends CommitRetryingMongoTransactionManager {

        private final MongoTransactionObject transactionObject = mock(MongoTransactionObject.class);
        private final AtomicInteger commits = new AtomicInteger();
        private final AtomicInteger failuresRemaining = new AtomicInteger();
        private MongoException failure;

        private CommitProbe(long timeoutMs) {
            super(mock(MongoDatabaseFactory.class), timeoutMs, BACKOFF_MS);
            doAnswer(invocation -> {
                commits.incrementAndGet();
                if (failuresRemaining.getAndUpdate(left -> Math.max(0, left - 1)) > 0) {
                    throw failure;
                }
                return null;
            }).when(transactionObject).commitTransaction();
        }

        private void failNextCommits(int failures, MongoException commitFailure) {
            this.failure = commitFailure;
            failuresRemaining.set(failures);
        }

        private void commit() throws Exception {
            doCommit(transactionObject);
        }

        private int commits() {
            return commits.get();
        }
    }
}
