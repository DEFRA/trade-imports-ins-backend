package uk.gov.defra.trade.imports.ins.backend.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import io.floci.testcontainers.FlociContainer;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.security.cert.CertificateFactory;
import java.time.Duration;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.MongoDBContainer;
import org.testcontainers.lifecycle.Startables;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.sqs.SqsClient;
import software.amazon.awssdk.services.sqs.model.CreateQueueRequest;
import software.amazon.awssdk.services.sqs.model.QueueAttributeName;
import software.amazon.awssdk.services.sqs.model.SendMessageRequest;
import uk.gov.defra.trade.imports.ins.backend.notification.AggregatedNotification;
import uk.gov.defra.trade.imports.ins.backend.notification.AggregatedNotificationRepository;
import uk.gov.defra.trade.imports.ins.backend.testsupport.ContainerImages;
import uk.gov.defra.trade.imports.ins.backend.testsupport.NotificationEventEnvelope;

@SpringBootTest
@ActiveProfiles("integration-test")
class NotificationQueueOverTlsIT {

    private static final String AWS_REGION = "eu-west-2";
    private static final String TLS_QUEUE_NAME = "trade_imports_ins_notifications_tls.fifo";
    private static final String AGGREGATE_ID = "Imports.Notification.GBN-AG.GBN-AG-26-101";
    private static final String ORGANISATION_ID = "5900001";
    private static final char[] TRUST_STORE_PASSWORD = "changeit".toCharArray();
    private static final List<String> JVM_TRUST_STORE_PROPERTIES = List.of(
        "javax.net.ssl.trustStore", "javax.net.ssl.trustStorePassword", "javax.net.ssl.trustStoreType");

    @SuppressWarnings("resource")
    private static final FlociContainer FLOCI_OVER_TLS = new FlociContainer(
        ContainerImages.named("floci"))
        .withRegion(AWS_REGION)
        .withTlsConfig(tls -> tls.enabled(true).selfSigned(true));

    @SuppressWarnings("resource")
    private static final MongoDBContainer MONGO = new MongoDBContainer(ContainerImages.named("mongo"));

    private static final Map<String, String> PREVIOUS_JVM_TRUST_STORE = new HashMap<>();

    private static final String TLS_QUEUE_URL;

    static {
        JVM_TRUST_STORE_PROPERTIES.forEach(name -> PREVIOUS_JVM_TRUST_STORE.put(name, System.getProperty(name)));
        Startables.deepStart(FLOCI_OVER_TLS, MONGO).join();
        trustOnlyCertificatesIssuedBy(FLOCI_OVER_TLS.getTlsCertificate());
        TLS_QUEUE_URL = createQueue();
    }

    @DynamicPropertySource
    static void registerTlsQueue(DynamicPropertyRegistry registry) {
        registry.add("spring.data.mongodb.uri", MONGO::getReplicaSetUrl);
        registry.add("aws.sqs.notification.queue-url", () -> TLS_QUEUE_URL);
        registry.add("app.aws.endpoint-override", NotificationQueueOverTlsIT::httpsEndpoint);
        registry.add("app.aws.access-key-id", FLOCI_OVER_TLS::getAccessKey);
        registry.add("app.aws.secret-access-key", FLOCI_OVER_TLS::getSecretKey);
    }

    @AfterAll
    static void restoreJvmTrustStore() {
        PREVIOUS_JVM_TRUST_STORE.forEach((name, value) -> {
            if (value == null) {
                System.clearProperty(name);
            } else {
                System.setProperty(name, value);
            }
        });
    }

    @Autowired
    private AggregatedNotificationRepository repository;

    @Test
    void notificationEdited_isReceivedOverHttpsAndStored() {
        sendToTlsQueue(NotificationEventEnvelope.withData(
            AGGREGATE_ID,
            1,
            ORGANISATION_ID,
            NotificationEventEnvelope.NOTIFICATION_EDITED,
            """
            {
              "exchangedDocument": {
                "identifier": "GBN-AG-26-101",
                "notificationStatusCode": "DRAFT",
                "issueDateTime": "2026-08-19T10:00:00Z"
              }
            }
            """));

        await().atMost(Duration.ofSeconds(30)).untilAsserted(() ->
            assertThat(repository.findById(AGGREGATE_ID).map(AggregatedNotification::getReferenceNumber))
                .hasValue("GBN-AG-26-101"));
    }

    private static String httpsEndpoint() {
        return "https://%s:%d".formatted(FLOCI_OVER_TLS.getHost(), FLOCI_OVER_TLS.getMappedPort(FlociContainer.PORT));
    }

    private static String createQueue() {
        try (SqsClient sqs = plainHttpSqsClient()) {
            String queueUrl = sqs.createQueue(CreateQueueRequest.builder()
                .queueName(TLS_QUEUE_NAME)
                .attributes(new EnumMap<>(Map.of(
                    QueueAttributeName.FIFO_QUEUE, "true",
                    QueueAttributeName.CONTENT_BASED_DEDUPLICATION, "true")))
                .build())
                .queueUrl();
            return httpsEndpoint() + URI.create(queueUrl).getPath();
        }
    }

    private static void sendToTlsQueue(String body) {
        try (SqsClient sqs = plainHttpSqsClient()) {
            sqs.sendMessage(SendMessageRequest.builder()
                .queueUrl(TLS_QUEUE_URL)
                .messageBody(body)
                .messageGroupId(AGGREGATE_ID)
                .messageDeduplicationId(UUID.randomUUID().toString())
                .build());
        }
    }

    private static SqsClient plainHttpSqsClient() {
        return SqsClient.builder()
            .endpointOverride(URI.create(FLOCI_OVER_TLS.getEndpoint()))
            .region(Region.of(AWS_REGION))
            .credentialsProvider(StaticCredentialsProvider.create(
                AwsBasicCredentials.create(FLOCI_OVER_TLS.getAccessKey(), FLOCI_OVER_TLS.getSecretKey())))
            .build();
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
