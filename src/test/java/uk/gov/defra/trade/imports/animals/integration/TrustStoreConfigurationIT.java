package uk.gov.defra.trade.imports.animals.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static uk.gov.defra.trade.imports.animals.testsupport.TestCertificates.validCertificateLoader;

import java.security.cert.X509Certificate;
import javax.net.ssl.SSLContext;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import uk.gov.defra.trade.imports.animals.configuration.tls.CertificateLoader;

/**
 * Integration tests for TLS certificate handling and SSLContext configuration.
 * <p>
 * Tests verify that the application can:
 * 1. Create SSLContext combining JVM defaults (no custom certificates in test env)
 * 2. Load and parse base64-encoded X509 certificates
 * 3. Handle empty certificate scenarios gracefully
 * <p>
 * Note: These tests run without TRUSTSTORE_* environment variables set,
 * so they test the "no custom certificates" path. This is the most common
 * scenario and ensures the application works without custom CAs.
 */

class TrustStoreConfigurationIT extends IntegrationBase {

    @Autowired
    private SSLContext customSslContext;

    @Test
    void customSslContext_shouldBeConfigured() {
        // Given: Application started without custom certificates

        // When: SSLContext is injected

        // Then: SSLContext should be configured with default trust store
        assertThat(customSslContext).isNotNull();
        assertThat(customSslContext.getProtocol()).isEqualTo("TLS");
    }

    @Test
    void certificateLoader_shouldReturnNullWhenNoCertificate() {
        // When: Loading certificates
        CertificateLoader loader = new CertificateLoader(null);
        X509Certificate cert = loader.loadCustomCertificate();

        // Then: Should return null
        assertThat(cert)
            .as("Should return null when no certificate found")
            .isNull();
    }

    @Test
    void certificateLoader_shouldLoadValidCertificateWhenProvided() {
        CertificateLoader loader = validCertificateLoader();

        // When: Loading certificates
        X509Certificate cert = loader.loadCustomCertificate();

        // Then: Certificate should be successfully loaded
        assertThat(cert)
            .as("Should load 1 certificate")
            .isNotNull();

        assertThat(cert.getSubjectX500Principal().getName())
            .as("Certificate subject should contain GB")
            .contains("GB");
    }

}
