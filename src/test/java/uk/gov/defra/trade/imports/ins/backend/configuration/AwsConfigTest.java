package uk.gov.defra.trade.imports.ins.backend.configuration;

import static org.assertj.core.api.Assertions.assertThat;
import static uk.gov.defra.trade.imports.ins.backend.testsupport.CapturedLogs.assertOneLineWithFields;
import static uk.gov.defra.trade.imports.ins.backend.testsupport.CapturedLogs.loggedBy;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.spi.ILoggingEvent;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.auth.credentials.AwsCredentials;
import software.amazon.awssdk.auth.credentials.DefaultCredentialsProvider;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.services.sqs.SqsAsyncClient;
import uk.gov.defra.trade.imports.ins.backend.logging.LogFields;
import uk.gov.defra.trade.imports.ins.backend.metrics.ExternalCallRecorder;
import uk.gov.defra.trade.imports.ins.backend.metrics.LastCallOutcomes;

class AwsConfigTest {

    private static final ExternalCallRecorder EXTERNAL_CALL_RECORDER =
        new ExternalCallRecorder(new SimpleMeterRegistry(), new LastCallOutcomes());

    private static final String REGION = "eu-west-2";
    private static final String ENDPOINT = "http://localhost:4566";
    private static final String ACCESS_KEY = "test-access-key";
    private static final String SECRET_KEY = "test-secret-key";

    @Test
    void sqsAsyncClient_shouldBuild_whenNoEndpointOrStaticCredentials() {
        // Given
        AwsConfig awsConfig = new AwsConfig(REGION, new AppAwsConfig(null, null, null), new ProxyConfig(""));

        // When
        SqsAsyncClient client = awsConfig.sqsAsyncClient(EXTERNAL_CALL_RECORDER);

        // Then
        assertThat(client).isNotNull();
        client.close();
    }

    @Test
    void sqsAsyncClient_shouldBuildWithStaticCredentials_whenEndpointAndBothCredsAreSet() {
        // Given
        AwsConfig awsConfig = new AwsConfig(REGION, new AppAwsConfig(ENDPOINT, ACCESS_KEY, SECRET_KEY), new ProxyConfig(""));

        // When
        SqsAsyncClient client = awsConfig.sqsAsyncClient(EXTERNAL_CALL_RECORDER);

        // Then
        assertThat(client).isNotNull();
        assertThat(client.serviceClientConfiguration().credentialsProvider())
            .isInstanceOfSatisfying(StaticCredentialsProvider.class, provider -> {
                AwsCredentials credentials = provider.resolveCredentials();
                assertThat(credentials.accessKeyId()).isEqualTo(ACCESS_KEY);
                assertThat(credentials.secretAccessKey()).isEqualTo(SECRET_KEY);
            });
        client.close();
    }

    @Test
    void sqsAsyncClient_withEndpointOverride_logsTheEndpointOnce() {
        AwsConfig awsConfig = new AwsConfig(REGION, new AppAwsConfig(ENDPOINT, ACCESS_KEY, SECRET_KEY), new ProxyConfig(""));

        List<ILoggingEvent> lines = loggedBy(AwsConfig.class, Level.INFO,
            () -> awsConfig.sqsAsyncClient(EXTERNAL_CALL_RECORDER).close());

        assertOneLineWithFields(
            lines,
            Level.INFO,
            "Using SQS endpoint override",
            Map.of(LogFields.TENANT_MESSAGE, "endpoint " + ENDPOINT));
    }

    @Test
    void sqsAsyncClient_withoutEndpointOverride_logsNothing() {
        AwsConfig awsConfig = new AwsConfig(REGION, new AppAwsConfig(null, null, null), new ProxyConfig(""));

        List<ILoggingEvent> lines = loggedBy(AwsConfig.class, Level.INFO,
            () -> awsConfig.sqsAsyncClient(EXTERNAL_CALL_RECORDER).close());

        assertThat(lines).isEmpty();
    }

    @Test
    void sqsAsyncClient_shouldFallBackToDefaultCredentials_whenEndpointSetButAccessKeyIsNull() {
        // Given
        AwsConfig awsConfig = new AwsConfig(REGION, new AppAwsConfig(ENDPOINT, null, SECRET_KEY), new ProxyConfig(""));

        // When
        SqsAsyncClient client = awsConfig.sqsAsyncClient(EXTERNAL_CALL_RECORDER);

        // Then
        assertThat(client).isNotNull();
        assertThat(client.serviceClientConfiguration().credentialsProvider())
            .isInstanceOf(DefaultCredentialsProvider.class);
        client.close();
    }

    @Test
    void sqsAsyncClient_withEndpointOverrideButNoStaticCredentials_warnsOnceWithTheReason() {
        AwsConfig awsConfig = new AwsConfig(REGION, new AppAwsConfig(ENDPOINT, null, SECRET_KEY), new ProxyConfig(""));

        List<ILoggingEvent> lines = loggedBy(AwsConfig.class, Level.WARN,
            () -> awsConfig.sqsAsyncClient(EXTERNAL_CALL_RECORDER).close());

        assertOneLineWithFields(
            lines,
            Level.WARN,
            "Using the default AWS credentials provider",
            Map.of(LogFields.EVENT_REASON, "Endpoint override set without static credentials"));
    }

    @Test
    void sqsAsyncClient_shouldFallBackToDefaultCredentials_whenEndpointSetButSecretKeyIsNull() {
        // Given
        AwsConfig awsConfig = new AwsConfig(REGION, new AppAwsConfig(ENDPOINT, ACCESS_KEY, null), new ProxyConfig(""));

        // When
        SqsAsyncClient client = awsConfig.sqsAsyncClient(EXTERNAL_CALL_RECORDER);

        // Then
        assertThat(client).isNotNull();
        assertThat(client.serviceClientConfiguration().credentialsProvider())
            .isInstanceOf(DefaultCredentialsProvider.class);
        client.close();
    }

    @Test
    void sqsAsyncClient_shouldFallBackToDefaultCredentials_whenEndpointSetButAccessKeyIsBlank() {
        // Given
        AwsConfig awsConfig = new AwsConfig(REGION, new AppAwsConfig(ENDPOINT, "", SECRET_KEY), new ProxyConfig(""));

        // When
        SqsAsyncClient client = awsConfig.sqsAsyncClient(EXTERNAL_CALL_RECORDER);

        // Then
        assertThat(client).isNotNull();
        assertThat(client.serviceClientConfiguration().credentialsProvider())
            .isInstanceOf(DefaultCredentialsProvider.class);
        client.close();
    }

    @Test
    void sqsAsyncClient_shouldFallBackToDefaultCredentials_whenEndpointSetButSecretKeyIsBlank() {
        // Given
        AwsConfig awsConfig = new AwsConfig(REGION, new AppAwsConfig(ENDPOINT, ACCESS_KEY, ""), new ProxyConfig(""));

        // When
        SqsAsyncClient client = awsConfig.sqsAsyncClient(EXTERNAL_CALL_RECORDER);

        // Then
        assertThat(client).isNotNull();
        assertThat(client.serviceClientConfiguration().credentialsProvider())
            .isInstanceOf(DefaultCredentialsProvider.class);
        client.close();
    }
}
