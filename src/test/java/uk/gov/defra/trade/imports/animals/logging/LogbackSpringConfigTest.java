package uk.gov.defra.trade.imports.animals.logging;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.joran.JoranConfigurator;
import ch.qos.logback.classic.util.LogbackMDCAdapter;
import ch.qos.logback.core.joran.spi.JoranException;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import uk.gov.defra.trade.imports.animals.testsupport.CapturedConsole;

class LogbackSpringConfigTest {

  @Test
  void logbackSpring_shouldWriteEachLineToTheConsoleAsEcsJson() throws JoranException {
    LoggerContext context = new LoggerContext();
    context.setMDCAdapter(new LogbackMDCAdapter());
    context.putProperty("service.name", "trade-imports-animals-backend");
    context.putProperty("service.version", "1.2.3");
    JoranConfigurator configurator = new JoranConfigurator();
    configurator.setContext(context);
    configurator.doConfigure(getClass().getResource("/logback-spring.xml"));
    Logger logger = context.getLogger(LogbackSpringConfigTest.class);

    CapturedConsole console = CapturedConsole.captureSystemOut();
    try (console) {
      logger.info("Console line");
    } finally {
      context.stop();
    }

    JsonNode line = console.firstJsonLineWithMessage("Console line");
    assertThat(line.path("log.level").asText()).isEqualTo("INFO");
    assertThat(line.path("service.name").asText()).isEqualTo("trade-imports-animals-backend");
    assertThat(line.path("service.version").asText()).isEqualTo("1.2.3");
    assertThat(line.path("log").path("logger").asText())
        .isEqualTo(LogbackSpringConfigTest.class.getName());
  }
}
