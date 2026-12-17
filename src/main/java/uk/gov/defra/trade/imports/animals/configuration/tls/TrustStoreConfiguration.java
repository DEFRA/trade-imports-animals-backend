package uk.gov.defra.trade.imports.animals.configuration.tls;

import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.core.Ordered;
import uk.gov.defra.trade.imports.animals.logging.LogFields;
import uk.gov.defra.trade.imports.animals.logging.NamedValuesText;

import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManager;
import javax.net.ssl.TrustManagerFactory;
import javax.net.ssl.X509TrustManager;
import java.security.KeyStore;
import java.security.SecureRandom;
import java.security.cert.CertificateException;
import java.security.cert.X509Certificate;
import java.util.Arrays;

/**
 * Provides the TLS {@link SSLContext} bean, {@link #customSslContext()}.
 */
@Configuration
@Order(Ordered.HIGHEST_PRECEDENCE)
@Slf4j
public class TrustStoreConfiguration {

    private final CertificateLoader certificateLoader;

    public TrustStoreConfiguration(CertificateLoader certificateLoader) {
        this.certificateLoader = certificateLoader;
    }

    /**
     * Builds a TLS context that trusts the JVM's default certificates and, when {@link
     * CertificateLoader} loads one, the custom certificate.
     *
     * @return the TLS context
     * @throws IllegalStateException when the context cannot be built
     */
    @Bean
    public SSLContext customSslContext() {
        log.info("Initializing custom SSL context with CDP certificates");

        try {
            X509Certificate cert = certificateLoader.loadCustomCertificate();

            X509TrustManager combinedTrustManager = createCombinedTrustManager(cert);

            SSLContext sslContext = SSLContext.getInstance("TLS");
            sslContext.init(null, new TrustManager[]{combinedTrustManager}, new SecureRandom());

            LogFields.withTenantMessage(
                    log.atInfo(), NamedValuesText.of("customCertificates", cert == null ? 0 : 1))
                .log("Custom SSL context initialized");

            return sslContext;

        } catch (Exception e) {
            log.error("Failed to initialize custom SSL context", e);
            throw new IllegalStateException("Cannot initialize SSL context", e);
        }
    }

    private X509TrustManager createCombinedTrustManager(X509Certificate cert)
            throws Exception {

        TrustManagerFactory defaultTmf = TrustManagerFactory.getInstance(
            TrustManagerFactory.getDefaultAlgorithm()
        );
        defaultTmf.init((KeyStore) null);

        X509TrustManager defaultTrustManager = Arrays.stream(defaultTmf.getTrustManagers())
            .filter(tm -> tm instanceof X509TrustManager)
            .map(tm -> (X509TrustManager) tm)
            .findFirst()
            .orElseThrow(() -> new IllegalStateException("No default X509TrustManager found"));

        if (cert == null) {
            log.info("No custom certificates found, using default JVM trust store only");
            return defaultTrustManager;
        }

        KeyStore customKeyStore = KeyStore.getInstance(KeyStore.getDefaultType());
        customKeyStore.load(null, null);

        String certificateAlias = "TRUSTSTORE_CDP_ROOT_CA";
        customKeyStore.setCertificateEntry(certificateAlias, cert);

        LogFields.withTenantMessage(
                log.atDebug(), NamedValuesText.of("certificateAlias", certificateAlias))
            .log("Added certificate to custom trust store");
        
        TrustManagerFactory customTmf = TrustManagerFactory.getInstance(
            TrustManagerFactory.getDefaultAlgorithm()
        );
        customTmf.init(customKeyStore);

        X509TrustManager customTrustManager = Arrays.stream(customTmf.getTrustManagers())
            .filter(tm -> tm instanceof X509TrustManager)
            .map(tm -> (X509TrustManager) tm)
            .findFirst()
            .orElseThrow(() -> new IllegalStateException("No custom X509TrustManager found"));

        return new CombinedTrustManager(defaultTrustManager, customTrustManager);
    }

    private static class CombinedTrustManager implements X509TrustManager {

        private final X509TrustManager defaultTrustManager;
        private final X509TrustManager customTrustManager;

        public CombinedTrustManager(X509TrustManager defaultTrustManager,
                                   X509TrustManager customTrustManager) {
            this.defaultTrustManager = defaultTrustManager;
            this.customTrustManager = customTrustManager;
        }

        @Override
        public void checkClientTrusted(X509Certificate[] chain, String authType)
                throws CertificateException {
            try {
                defaultTrustManager.checkClientTrusted(chain, authType);
            } catch (CertificateException e) {
                customTrustManager.checkClientTrusted(chain, authType);
            }
        }

        @Override
        public void checkServerTrusted(X509Certificate[] chain, String authType)
                throws CertificateException {
            try {
                defaultTrustManager.checkServerTrusted(chain, authType);
            } catch (CertificateException e) {
                customTrustManager.checkServerTrusted(chain, authType);
            }
        }

        @Override
        public X509Certificate[] getAcceptedIssuers() {
            X509Certificate[] defaultIssuers = defaultTrustManager.getAcceptedIssuers();
            X509Certificate[] customIssuers = customTrustManager.getAcceptedIssuers();

            X509Certificate[] combined = new X509Certificate[
                defaultIssuers.length + customIssuers.length
            ];
            System.arraycopy(defaultIssuers, 0, combined, 0, defaultIssuers.length);
            System.arraycopy(customIssuers, 0, combined, defaultIssuers.length, customIssuers.length);

            return combined;
        }
    }
}
