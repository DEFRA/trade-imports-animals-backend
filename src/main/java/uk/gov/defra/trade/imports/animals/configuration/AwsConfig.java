package uk.gov.defra.trade.imports.animals.configuration;

import java.net.URI;
import java.time.Duration;
import java.util.Set;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.AwsCredentialsProvider;
import software.amazon.awssdk.auth.credentials.DefaultCredentialsProvider;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.core.retry.RetryMode;
import software.amazon.awssdk.http.apache5.Apache5HttpClient;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.S3ClientBuilder;
import software.amazon.awssdk.services.s3.S3Configuration;
import software.amazon.awssdk.services.sns.SnsClient;
import software.amazon.awssdk.services.sns.SnsClientBuilder;
import uk.gov.defra.trade.imports.animals.metrics.AwsCallRecorder;
import uk.gov.defra.trade.imports.animals.metrics.Dependency;
import uk.gov.defra.trade.imports.animals.metrics.ExternalCallRecorder;
import uk.gov.defra.trade.imports.animals.logging.LogFields;
import uk.gov.defra.trade.imports.animals.logging.NamedValuesText;

@Slf4j
@Configuration
public class AwsConfig {

    private final String region;
    private final AppAwsConfig appAwsConfig;
    private final ExternalCallRecorder externalCallRecorder;
    private final ProxyConfig proxyConfig;

    public AwsConfig(
        @Value("${aws.region}") String region,
        AppAwsConfig appAwsConfig,
        ExternalCallRecorder externalCallRecorder,
        ProxyConfig proxyConfig) {
        this.region = region;
        this.appAwsConfig = appAwsConfig;
        this.externalCallRecorder = externalCallRecorder;
        this.proxyConfig = proxyConfig;
    }

    @Bean
    public S3Client s3Client() {
        S3ClientBuilder builder = S3Client.builder()
            .httpClientBuilder(httpClientBuilder())
            .region(Region.of(region))
            .credentialsProvider(resolveCredentialsProvider())
            .overrideConfiguration(c -> c
                .retryStrategy(RetryMode.ADAPTIVE_V2)
                .apiCallTimeout(Duration.ofSeconds(30))
                .apiCallAttemptTimeout(Duration.ofSeconds(10)));
        applyS3EndpointOverride(builder);
        return builder.build();
    }

    @Bean
    public SnsClient snsClient() {
        SnsClientBuilder builder = SnsClient.builder()
            .httpClientBuilder(httpClientBuilder())
            .region(Region.of(region))
            .credentialsProvider(resolveCredentialsProvider())
            .overrideConfiguration(c -> c
                .retryStrategy(RetryMode.ADAPTIVE_V2)
                .apiCallTimeout(Duration.ofSeconds(30))
                .apiCallAttemptTimeout(Duration.ofSeconds(10))
                .addExecutionInterceptor(new AwsCallRecorder(
                    externalCallRecorder, Dependency.SNS, Set.of("publish"))));
        applyEndpointOverride(builder);
        return builder.build();
    }

    private Apache5HttpClient.Builder httpClientBuilder() {
        return Apache5HttpClient.builder().proxyConfiguration(proxyConfig.awsProxyConfiguration());
    }

    private boolean hasEndpointOverride() {
        return appAwsConfig.endpointOverride() != null
            && !appAwsConfig.endpointOverride().isBlank();
    }

    private boolean hasStaticCredentials() {
        return appAwsConfig.accessKeyId() != null
            && !appAwsConfig.accessKeyId().isBlank()
            && appAwsConfig.secretAccessKey() != null
            && !appAwsConfig.secretAccessKey().isBlank();
    }

    private AwsCredentialsProvider resolveCredentialsProvider() {
        if (hasEndpointOverride() && hasStaticCredentials()) {
            return StaticCredentialsProvider.create(
                AwsBasicCredentials.create(appAwsConfig.accessKeyId(), appAwsConfig.secretAccessKey()));
        }
        if (hasEndpointOverride()) {
            log.warn("APP_AWS_ENDPOINT_OVERRIDE is set but static credentials are absent — falling back to DefaultCredentialsProvider");
        }
        return DefaultCredentialsProvider.builder().build();
    }

    private void applyS3EndpointOverride(S3ClientBuilder builder) {
        if (!hasEndpointOverride()) {
            return;
        }
        builder.endpointOverride(loggedEndpointOverride("Using S3 endpoint override"))
            .serviceConfiguration(S3Configuration.builder()
                .pathStyleAccessEnabled(true)
                .build());
    }

    private void applyEndpointOverride(SnsClientBuilder builder) {
        if (!hasEndpointOverride()) {
            return;
        }
        builder.endpointOverride(loggedEndpointOverride("Using SNS endpoint override"));
    }

    private URI loggedEndpointOverride(String message) {
        LogFields.withTenantMessage(
                log.atInfo(), NamedValuesText.of("endpoint", appAwsConfig.endpointOverride()))
            .log(message);
        return URI.create(appAwsConfig.endpointOverride());
    }
}
