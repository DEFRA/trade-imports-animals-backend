package uk.gov.defra.trade.imports.animals.logging;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.joran.JoranConfigurator;
import ch.qos.logback.classic.util.LogbackMDCAdapter;
import ch.qos.logback.core.joran.spi.JoranException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

class LogbackSpringConfigTest {

  @Test
  void logbackSpring_shouldWriteEachLineToTheConsoleAsEcsJson() throws JoranException, IOException {
    LoggerContext context = new LoggerContext();
    context.setMDCAdapter(new LogbackMDCAdapter());
    context.putProperty("service.name", "trade-imports-animals-backend");
    context.putProperty("service.version", "1.2.3");
    JoranConfigurator configurator = new JoranConfigurator();
    configurator.setContext(context);
    configurator.doConfigure(getClass().getResource("/logback-spring.xml"));
    Logger logger = context.getLogger(LogbackSpringConfigTest.class);
    ByteArrayOutputStream console = new ByteArrayOutputStream();
    PrintStream systemOut = System.out;

    System.setOut(new PrintStream(console, true, StandardCharsets.UTF_8));
    try {
      logger.info("Console line");
    } finally {
      System.setOut(systemOut);
      context.stop();
    }

    System.err.println("DEBUGSTATUS " + context.getStatusManager().getCopyOfStatusList());
    System.err.println("DEBUGCONSOLE " + console);
    JsonNode line = new ObjectMapper().readTree(console.toString(StandardCharsets.UTF_8));
    assertThat(line.path("message").asText()).isEqualTo("Console line");
    assertThat(line.path("log.level").asText()).isEqualTo("INFO");
    assertThat(line.path("service.name").asText()).isEqualTo("trade-imports-animals-backend");
    assertThat(line.path("service.version").asText()).isEqualTo("1.2.3");
    assertThat(line.path("log").path("logger").asText())
        .isEqualTo(LogbackSpringConfigTest.class.getName());
  }
}
