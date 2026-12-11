package uk.gov.defra.trade.imports.animals.configuration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.RETURNS_SELF;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;
import static uk.gov.defra.trade.imports.animals.testsupport.CapturedLogs.assertOneLine;
import static uk.gov.defra.trade.imports.animals.testsupport.CapturedLogs.keyValues;
import static uk.gov.defra.trade.imports.animals.testsupport.CapturedLogs.loggedBy;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.spi.ILoggingEvent;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import software.amazon.awssdk.services.sts.StsClient;
import software.amazon.awssdk.services.sts.StsClientBuilder;
import software.amazon.awssdk.services.sts.model.GetWebIdentityTokenRequest;
import software.amazon.awssdk.services.sts.model.GetWebIdentityTokenResponse;
import software.amazon.awssdk.services.sts.model.StsException;
import uk.gov.defra.trade.imports.animals.exceptions.TradeImportsAnimalsBackendException;

class AwsConfigTest {

    private static final String ENDPOINT = "http://floci.example:4566";

    private AwsConfig awsConfigWith(AppAwsConfig appAwsConfig) {
        return new AwsConfig("eu-west-2", "audience", 300, appAwsConfig, null);
    }

    @Test
    void s3Client_withEndpointOverride_logsTheEndpointOnce() {
        AwsConfig awsConfig = awsConfigWith(new AppAwsConfig(ENDPOINT, "key", "secret"));

        List<ILoggingEvent> events = loggedBy(AwsConfig.class, () -> awsConfig.s3Client().close());

        ILoggingEvent event = assertOneLine(events, Level.INFO, "Using S3 endpoint override");
        assertThat(keyValues(event).get("tenant.message")).isEqualTo("endpoint " + ENDPOINT);
    }

    @Test
    void snsClient_withEndpointOverride_logsTheEndpointOnce() {
        AwsConfig awsConfig = awsConfigWith(new AppAwsConfig(ENDPOINT, "key", "secret"));

        List<ILoggingEvent> events = loggedBy(AwsConfig.class, () -> awsConfig.snsClient().close());

        ILoggingEvent event = assertOneLine(events, Level.INFO, "Using SNS endpoint override");
        assertThat(keyValues(event).get("tenant.message")).isEqualTo("endpoint " + ENDPOINT);
    }

    @Test
    void s3Client_withoutEndpointOverride_logsNothing() {
        AwsConfig awsConfig = awsConfigWith(new AppAwsConfig("", "", ""));

        List<ILoggingEvent> events = loggedBy(AwsConfig.class, () -> awsConfig.s3Client().close());

        assertThat(events).isEmpty();
    }

    @Test
    void getWebIdentityToken_whenStsRefuses_throwsTheFixedMessageWithTheStsExceptionAsCause() {
        StsException stsFailure =
            (StsException) StsException.builder().message("Not authorised for audience").build();
        StsClient stsClient = mock(StsClient.class);
        when(stsClient.getWebIdentityToken(any(GetWebIdentityTokenRequest.class))).thenThrow(stsFailure);
        AwsConfig awsConfig = awsConfigWith(new AppAwsConfig("", "", ""));

        try (MockedStatic<StsClient> _ = stsClientBuilderReturning(stsClient)) {
            assertThatThrownBy(awsConfig::getWebIdentityToken)
                .isInstanceOf(TradeImportsAnimalsBackendException.class)
                .hasMessage("Sts connection error")
                .hasCause(stsFailure);
        }
    }

    @Test
    void getWebIdentityToken_whenStsIssuesAToken_returnsItAndLogsWhenItWasIssued() {
        StsClient stsClient = mock(StsClient.class);
        when(stsClient.getWebIdentityToken(any(GetWebIdentityTokenRequest.class)))
            .thenReturn(GetWebIdentityTokenResponse.builder().webIdentityToken("token-1").build());
        AwsConfig awsConfig = awsConfigWith(new AppAwsConfig("", "", ""));
        List<String> tokens = new ArrayList<>();

        try (MockedStatic<StsClient> _ = stsClientBuilderReturning(stsClient)) {
            List<ILoggingEvent> events = loggedBy(
                AwsConfig.class, () -> tokens.add(awsConfig.getWebIdentityToken()));

            ILoggingEvent event = assertOneLine(events, Level.INFO, "STS WebIdentityToken issued");
            assertThat(keyValues(event).get("tenant.message").toString()).startsWith("issuedAt ");
        }

        assertThat(tokens).containsExactly("token-1");
    }

    private static MockedStatic<StsClient> stsClientBuilderReturning(StsClient stsClient) {
        StsClientBuilder builder = mock(StsClientBuilder.class, RETURNS_SELF);
        when(builder.build()).thenReturn(stsClient);
        MockedStatic<StsClient> sts = mockStatic(StsClient.class);
        sts.when(StsClient::builder).thenReturn(builder);
        return sts;
    }
}
