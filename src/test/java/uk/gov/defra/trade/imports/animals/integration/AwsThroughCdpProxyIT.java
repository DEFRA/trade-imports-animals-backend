package uk.gov.defra.trade.imports.animals.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import io.floci.testcontainers.FlociContainer;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.net.Proxy;
import java.net.ProxySelector;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.security.cert.CertificateFactory;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.Network;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.images.builder.Transferable;
import org.testcontainers.lifecycle.Startables;
import uk.gov.defra.trade.imports.animals.testsupport.ContainerImages;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.sns.SnsClient;
import software.amazon.awssdk.services.sns.model.PublishResponse;
import uk.gov.defra.trade.imports.animals.s3.S3DocumentService;

@DirtiesContext
class AwsThroughCdpProxyIT extends IntegrationBase {

    private static final String AWS_REGION = "eu-west-2";
    private static final String FLOCI_TLS_HOST = "localhost.floci.io";
    private static final int HTTPS_PORT = 443;
    private static final int SQUID_PORT = 3128;
    private static final String DOCUMENTS_BUCKET = "trade-imports-animals-documents";
    private static final String DOCUMENT_KEY = "health-certificate.pdf";
    private static final byte[] DOCUMENT = "accompanying document".getBytes(StandardCharsets.UTF_8);
    private static final String TOPIC_NAME = "aws-through-cdp-proxy-it";
    private static final char[] TRUST_STORE_PASSWORD = "changeit".toCharArray();
    private static final List<String> JVM_TRUST_STORE_PROPERTIES = List.of(
        "javax.net.ssl.trustStore", "javax.net.ssl.trustStorePassword", "javax.net.ssl.trustStoreType");

    private static final Network NETWORK = Network.newNetwork();

    @SuppressWarnings("resource")
    private static final FlociContainer FLOCI = new FlociContainer(
        ContainerImages.named("floci"))
        .withRegion(AWS_REGION)
        .withTlsConfig(tls -> tls.enabled(true).selfSigned(true).awsHttpsPort(HTTPS_PORT))
        .withNetwork(NETWORK)
        .withNetworkAliases(FLOCI_TLS_HOST);

    @SuppressWarnings("resource")
    private static final GenericContainer<?> SQUID = new GenericContainer<>(
        ContainerImages.named("squid"))
        .withNetwork(NETWORK)
        .withExposedPorts(SQUID_PORT)
        .withCopyToContainer(Transferable.of("""
            http_port 3128
            http_access allow all
            cache deny all
            access_log stdio:/var/log/squid/access.log
            read_timeout 2 seconds
            """), "/etc/squid/squid.conf")
        .waitingFor(Wait.forLogMessage(".*Accepting HTTP Socket connections.*", 1));

    private static final String TOPIC_ARN;

    static {
        Startables.deepStart(FLOCI, SQUID).join();
        trustOnlyCertificatesIssuedBy(FLOCI.getTlsCertificate());
        seedDocument();
        TOPIC_ARN = createTopic();
    }

    @DynamicPropertySource
    static void registerCdpAwsPath(DynamicPropertyRegistry registry) {
        registry.add("app.aws.endpoint-override", () -> "https://" + FLOCI_TLS_HOST);
        registry.add("app.aws.access-key-id", FLOCI::getAccessKey);
        registry.add("app.aws.secret-access-key", FLOCI::getSecretKey);
        registry.add("HTTP_PROXY",
            () -> "http://%s:%d".formatted(SQUID.getHost(), SQUID.getMappedPort(SQUID_PORT)));
    }

    @AfterAll
    static void restoreJvmTrustStore() {
        JVM_TRUST_STORE_PROPERTIES.forEach(System::clearProperty);
    }

    @Autowired
    private S3DocumentService s3DocumentService;

    @Autowired
    private SnsClient snsClient;

    @Test
    void startup_withHttpProxySet_leavesTheJvmWideProxySettingsUnset() {
        assertThat(List.of("http.proxyHost", "http.proxyPort", "https.proxyHost", "https.proxyPort"))
            .allSatisfy(property -> assertThat(System.getProperty(property)).as(property).isNull());
        assertThat(ProxySelector.getDefault().select(URI.create("https://" + FLOCI_TLS_HOST)))
            .containsExactly(Proxy.NO_PROXY);
    }

    @Test
    void streamToOutput_shouldStreamTheDocument_whenS3IsReachedOverHttpsThroughTheProxy() throws Exception {
        long tunnelsBefore = tunnelsToFloci();
        ByteArrayOutputStream streamed = new ByteArrayOutputStream();

        s3DocumentService.streamToOutput(DOCUMENT_KEY, streamed);

        assertThat(streamed.toByteArray()).isEqualTo(DOCUMENT);
        assertSquidTunnelledAnotherCallToFloci(tunnelsBefore);
    }

    @Test
    void publish_shouldReturnAMessageId_whenSnsIsReachedOverHttpsThroughTheProxy() throws Exception {
        long tunnelsBefore = tunnelsToFloci();

        PublishResponse response =
            snsClient.publish(publish -> publish.topicArn(TOPIC_ARN).message("{}"));

        assertThat(response.messageId()).isNotBlank();
        assertSquidTunnelledAnotherCallToFloci(tunnelsBefore);
    }

    private static void assertSquidTunnelledAnotherCallToFloci(long tunnelsBefore) {
        await().atMost(Duration.ofSeconds(30)).untilAsserted(() ->
            assertThat(tunnelsToFloci()).isGreaterThan(tunnelsBefore));
    }

    private static long tunnelsToFloci() throws IOException, InterruptedException {
        return SQUID.execInContainer("cat", "/var/log/squid/access.log").getStdout().lines()
            .filter(line -> line.contains("TCP_TUNNEL/200")
                && line.contains("CONNECT " + FLOCI_TLS_HOST + ":" + HTTPS_PORT))
            .count();
    }

    private static void seedDocument() {
        try (S3Client s3 = FlociClients.s3Client(FLOCI, AWS_REGION)) {
            s3.createBucket(bucket -> bucket.bucket(DOCUMENTS_BUCKET));
            s3.putObject(put -> put.bucket(DOCUMENTS_BUCKET).key(DOCUMENT_KEY),
                RequestBody.fromBytes(DOCUMENT));
        }
    }

    private static String createTopic() {
        try (SnsClient sns = FlociClients.pointedAt(FLOCI, AWS_REGION, SnsClient.builder()).build()) {
            return sns.createTopic(topic -> topic.name(TOPIC_NAME)).topicArn();
        }
    }

    private static void trustOnlyCertificatesIssuedBy(String caPem) {
        try {
            KeyStore trustStore = KeyStore.getInstance("PKCS12");
            trustStore.load(null, null);
            trustStore.setCertificateEntry("floci-local-ca", CertificateFactory.getInstance("X.509")
                .generateCertificate(new ByteArrayInputStream(caPem.getBytes(StandardCharsets.US_ASCII))));
            Path trustStoreFile = Files.createTempFile("floci-local-ca", ".p12");
            trustStoreFile.toFile().deleteOnExit();
            try (OutputStream out = Files.newOutputStream(trustStoreFile)) {
                trustStore.store(out, TRUST_STORE_PASSWORD);
            }
            System.setProperty("javax.net.ssl.trustStore", trustStoreFile.toString());
            System.setProperty("javax.net.ssl.trustStorePassword", new String(TRUST_STORE_PASSWORD));
            System.setProperty("javax.net.ssl.trustStoreType", "PKCS12");
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }
}
