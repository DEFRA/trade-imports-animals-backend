package uk.gov.defra.trade.imports.animals.configuration.tls;

import static org.junit.jupiter.api.Assertions.*;
import static uk.gov.defra.trade.imports.animals.testsupport.CapturedLogs.assertOneLineWithFieldsAndCause;
import static uk.gov.defra.trade.imports.animals.testsupport.CapturedLogs.assertOneLineWithFields;
import static uk.gov.defra.trade.imports.animals.testsupport.CapturedLogs.loggedBy;
import static uk.gov.defra.trade.imports.animals.testsupport.TestCertificates.validCertificateLoader;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.spi.ILoggingEvent;
import java.security.cert.CertificateException;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class CertificateLoaderTest {
    
    private CertificateLoader certificateLoader;
    
    @Test
    void testHandlesNullCertificate() {
        certificateLoader = new CertificateLoader(null);
        assertNull(certificateLoader.loadCustomCertificate(), "Expected a null certificate");
    }
    
    @Test
    void testHandlesEmptyCertificate() {
        certificateLoader = new CertificateLoader("");
        assertNull(certificateLoader.loadCustomCertificate(), "Expected a null certificate");

    }
    
    @Test
    void testHandlesValidCertificate() {
        certificateLoader = validCertificateLoader();
        assertNotNull(certificateLoader.loadCustomCertificate());
    }

    @Test
    void testHandlesInvalidCertificate() {
        certificateLoader = new CertificateLoader("invalid");
        certificateLoader.loadCustomCertificate();
        assertNull(certificateLoader.loadCustomCertificate(), "Expected a null certificate");

    }

    @Test
    void loadCustomCertificate_shouldLogTheSubjectUnderAFixedMessage() {
        certificateLoader = validCertificateLoader();
        List<X509Certificate> loaded = new ArrayList<>();

        List<ILoggingEvent> lines = loggedBy(CertificateLoader.class,
            () -> loaded.add(certificateLoader.loadCustomCertificate()));

        assertOneLineWithFields(
            lines,
            Level.INFO,
            "Successfully loaded certificate",
            Map.of(
                "tenant.message",
                "subject " + loaded.getFirst().getSubjectX500Principal().getName()));
    }

    @Test
    void loadCustomCertificate_shouldLogAFixedMessage_whenTheCertificateCannotBeParsed() {
        certificateLoader = new CertificateLoader("invalid");

        List<ILoggingEvent> lines =
            loggedBy(CertificateLoader.class, certificateLoader::loadCustomCertificate);

        assertOneLineWithFieldsAndCause(
            lines,
            Level.ERROR,
            "Failed to parse the custom certificate; continuing without it",
            Map.of(),
            CertificateException.class,
            "Could not parse certificate: java.io.IOException: Empty input");
    }

    @Test
    void loadCustomCertificate_shouldLogAFixedMessage_whenNoCertificateIsSet() {
        certificateLoader = new CertificateLoader("");

        List<ILoggingEvent> lines =
            loggedBy(CertificateLoader.class, certificateLoader::loadCustomCertificate);

        assertOneLineWithFields(lines, Level.INFO, "No custom certificates to load", Map.of());
    }
}
