package uk.gov.defra.trade.imports.animals.logging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.entry;
import static uk.gov.defra.trade.imports.animals.testsupport.CapturedLogs.keyValues;
import static uk.gov.defra.trade.imports.animals.testsupport.CapturedLogs.loggedBy;

import java.util.Map;
import java.util.function.UnaryOperator;

import lombok.extern.slf4j.Slf4j;
import org.junit.jupiter.api.Test;
import org.slf4j.spi.LoggingEventBuilder;

@Slf4j
class LogFieldsTest {

    @Test
  void withReference_shouldAddNoKey_whenTheReferenceNumberIsNull() {
    assertThat(keyValuesOfALine(line -> LogFields.withReference(line, null))).isEmpty();
  }

  @Test
  void withReference_shouldAddTheReferenceNumberAsEventReference() {
    assertThat(keyValuesOfALine(line -> LogFields.withReference(line, "GBN-AG-26-ABC123")))
        .containsExactly(entry("event.reference", "GBN-AG-26-ABC123"));
  }

  @Test
  void withUserId_shouldAddNoKey_whenTheUserIdIsNull() {
    assertThat(keyValuesOfALine(line -> LogFields.withUserId(line, null))).isEmpty();
  }

  @Test
  void withUserId_shouldAddTheIdAsUserId() {
    assertThat(keyValuesOfALine(line -> LogFields.withUserId(line, "contact-123")))
        .containsExactly(entry("user.id", "contact-123"));
  }

  @Test
  void withTenantMessage_shouldAddNoKey_whenTheTextIsNull() {
    assertThat(keyValuesOfALine(line -> LogFields.withTenantMessage(line, null))).isEmpty();
  }

  @Test
  void withTenantMessage_shouldAddTheTextAsTenantMessage() {
    assertThat(keyValuesOfALine(line -> LogFields.withTenantMessage(line, "attempt 1")))
        .containsExactly(entry("tenant.message", "attempt 1"));
  }

  @Test
  void withReason_shouldAddNoKey_whenTheReasonIsNull() {
    assertThat(keyValuesOfALine(line -> LogFields.withReason(line, null))).isEmpty();
  }

  @Test
  void withReason_shouldAddTheReasonAsEventReason() {
    assertThat(keyValuesOfALine(line -> LogFields.withReason(line, "Expected digit")))
        .containsExactly(entry("event.reason", "Expected digit"));
  }

  private static Map<String, Object> keyValuesOfALine(UnaryOperator<LoggingEventBuilder> fields) {
    return keyValues(
        loggedBy(LogFieldsTest.class, () -> fields.apply(log.atInfo()).log("A line")).getFirst());
  }
}
