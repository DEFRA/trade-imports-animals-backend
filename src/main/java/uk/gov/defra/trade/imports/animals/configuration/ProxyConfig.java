package uk.gov.defra.trade.imports.animals.configuration;

import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Configuration;

import java.net.InetSocketAddress;
import java.net.ProxySelector;
import java.net.URI;
import uk.gov.defra.trade.imports.animals.logging.LogFields;
import uk.gov.defra.trade.imports.animals.logging.NamedValuesText;

/**
 * Routes every outbound HTTP and HTTPS request through the proxy named by {@code HTTP_PROXY}
 * ({@code http://host:port}), by setting the JVM proxy system properties and the default
 * {@link ProxySelector}. With no {@code HTTP_PROXY}, connections are direct.
 */
@Configuration
@Slf4j
public class ProxyConfig {

    @Value("${cdp.proxyUrl}")
    private String httpProxy;
    
    @PostConstruct
    public void configureProxy() {

        if (httpProxy == null || httpProxy.isEmpty()) {
            log.info("No HTTP_PROXY configured - using direct connections");
            return;
        }

        try {
            URI proxyUri = URI.create(httpProxy);
            String proxyHost = proxyUri.getHost();
            int proxyPort = proxyUri.getPort();

            if (proxyHost == null || proxyPort == -1) {
                LogFields.withContext(
                        log.atWarn(),
                        null,
                        NamedValuesText.of("proxy", redactCredentials(httpProxy), "expected", "http://host:port"))
                    .log("Invalid HTTP_PROXY format");
                return;
            }

            System.setProperty("http.proxyHost", proxyHost);
            System.setProperty("http.proxyPort", String.valueOf(proxyPort));
            System.setProperty("https.proxyHost", proxyHost);
            System.setProperty("https.proxyPort", String.valueOf(proxyPort));

            ProxySelector.setDefault(ProxySelector.of(
                new InetSocketAddress(proxyHost, proxyPort)
            ));

            LogFields.withContext(
                    log.atInfo(), null, NamedValuesText.of("host", proxyHost, "port", proxyPort))
                .log("HTTP proxy configured");

        } catch (IllegalArgumentException e) {
            LogFields.withContext(
                    log.atError(),
                    null,
                    NamedValuesText.of(
                        "proxy", redactCredentials(httpProxy), "errorClass", e.getClass().getSimpleName()))
                .log("Failed to parse HTTP_PROXY");
        }
    }

    static String redactCredentials(String proxyUrl) {
        return proxyUrl.replaceFirst("(?s)^([^/@]*//)?.*@", "$1***@");
    }
}
