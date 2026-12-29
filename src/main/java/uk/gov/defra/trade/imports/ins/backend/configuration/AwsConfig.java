package uk.gov.defra.trade.imports.ins.backend.configuration;

import io.awspring.cloud.sqs.config.SqsMessageListenerContainerFactory;
import java.net.URI;
import java.time.Duration;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.AwsCredentialsProvider;
import software.amazon.awssdk.auth.credentials.DefaultCredentialsProvider;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.core.retry.RetryMode;
import software.amazon.awssdk.http.nio.netty.NettyNioAsyncHttpClient;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.sqs.SqsAsyncClient;
import software.amazon.awssdk.services.sqs.SqsAsyncClientBuilder;
import uk.gov.defra.trade.imports.ins.backend.logging.LogFields;
import uk.gov.defra.trade.imports.ins.backend.logging.NamedValuesText;
import uk.gov.defra.trade.imports.ins.backend.metrics.AwsCallRecorder;
import uk.gov.defra.trade.imports.ins.backend.metrics.ExternalCallRecorder;
import uk.gov.defra.trade.imports.ins.backend.notification.NotificationErrorHandler;

@Slf4j
@Configuration
public class AwsConfig {

    private final String region;
    private final AppAwsConfig appAwsConfig;
    private final ProxyConfig proxyConfig;

    public AwsConfig(
            @Value("${aws.region}") String region,
            AppAwsConfig appAwsConfig,
            ProxyConfig proxyConfig) {
        this.region = region;
        this.appAwsConfig = appAwsConfig;
        this.proxyConfig = proxyConfig;
    }

    @Bean
    public SqsAsyncClient sqsAsyncClient(ExternalCallRecorder externalCallRecorder) {
        SqsAsyncClientBuilder builder = SqsAsyncClient.builder()
            .httpClientBuilder(NettyNioAsyncHttpClient.builder()
                .proxyConfiguration(proxyConfig.awsNettyProxyConfiguration()))
            .region(Region.of(region))
            .credentialsProvider(resolveCredentialsProvider())
            .overrideConfiguration(c -> c
                .retryStrategy(RetryMode.ADAPTIVE_V2)
                .apiCallTimeout(Duration.ofSeconds(30))
                .addExecutionInterceptor(AwsCallRecorder.forSqs(externalCallRecorder)));
        if (hasEndpointOverride()) {
            LogFields.withTenantMessage(
                    log.atInfo(), NamedValuesText.of("endpoint", appAwsConfig.endpointOverride()))
                .log("Using SQS endpoint override");
            builder.endpointOverride(URI.create(appAwsConfig.endpointOverride()));
        }
        return builder.build();
    }

    @Bean
    public SqsMessageListenerContainerFactory<Object> defaultSqsListenerContainerFactory(
            SqsAsyncClient sqsAsyncClient,
            NotificationSqsConfig sqsConfig,
            NotificationErrorHandler errorHandler) {
        return SqsMessageListenerContainerFactory.builder()
            .configure(options -> options
                .maxConcurrentMessages(sqsConfig.maxMessages())
                .maxMessagesPerPoll(sqsConfig.maxMessages())
                .pollTimeout(Duration.ofSeconds(sqsConfig.waitTimeSeconds())))
            .sqsAsyncClient(sqsAsyncClient)
            .errorHandler(errorHandler)
            .build();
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
            log.atWarn()
                .addKeyValue(LogFields.EVENT_REASON, "Endpoint override set without static credentials")
                .log("Using the default AWS credentials provider");
        }
        return DefaultCredentialsProvider.builder().build();
    }
}
