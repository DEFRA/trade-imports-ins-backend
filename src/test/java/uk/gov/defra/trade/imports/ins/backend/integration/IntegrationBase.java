package uk.gov.defra.trade.imports.ins.backend.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

import io.floci.testcontainers.FlociContainer;
import java.net.URI;
import java.time.Duration;
import java.util.EnumMap;
import java.util.Map;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.resttestclient.autoconfigure.AutoConfigureTestRestTemplate;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.testcontainers.containers.MongoDBContainer;
import org.testcontainers.lifecycle.Startables;
import org.testcontainers.utility.DockerImageName;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.sqs.SqsClient;
import software.amazon.awssdk.services.sqs.model.CreateQueueRequest;
import software.amazon.awssdk.services.sqs.model.GetQueueAttributesRequest;
import software.amazon.awssdk.services.sqs.model.GetQueueUrlRequest;
import software.amazon.awssdk.services.sqs.model.MessageAttributeValue;
import software.amazon.awssdk.services.sqs.model.PurgeQueueInProgressException;
import software.amazon.awssdk.services.sqs.model.PurgeQueueRequest;
import software.amazon.awssdk.services.sqs.model.QueueAttributeName;
import software.amazon.awssdk.services.sqs.model.SendMessageRequest;
import uk.gov.defra.trade.imports.ins.backend.filter.TraderOrganisationHeaderFilter;
import uk.gov.defra.trade.imports.ins.backend.notification.NotificationSqsListener;
import uk.gov.defra.trade.imports.ins.backend.testsupport.ContainerImages;

@Slf4j
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureMockMvc
@AutoConfigureTestRestTemplate
@ActiveProfiles("integration-test")
abstract class IntegrationBase {

    static final String AWS_REGION = "eu-west-2";
    static final String QUEUE_NAME = "trade_imports_ins_notifications.fifo";
    protected static final String ORGANISATION_ID = "5900001";

    static final FlociContainer FLOCI = new FlociContainer(
        ContainerImages.named("floci"))
        .withRegion(AWS_REGION);

    static final DockerImageName MONGO_IMAGE = ContainerImages.named("mongo");

    static final MongoDBContainer MONGO_CONTAINER = new MongoDBContainer(MONGO_IMAGE)
        .withExposedPorts(27017);

    static final String queueUrl;

    static {
        Startables.deepStart(MONGO_CONTAINER, FLOCI).join();
        try (SqsClient sqs = localSqsClient()) {
            sqs.createQueue(CreateQueueRequest.builder()
                .queueName(QUEUE_NAME)
                .attributes(new EnumMap<>(Map.of(
                    QueueAttributeName.FIFO_QUEUE, "true",
                    QueueAttributeName.CONTENT_BASED_DEDUPLICATION, "true")))
                .build());
            queueUrl = sqs.getQueueUrl(GetQueueUrlRequest.builder().queueName(QUEUE_NAME).build()).queueUrl();
        }
    }

    @Autowired
    protected MockMvc mockMvc;

    @Autowired
    protected MongoTemplate mongoTemplate;

    protected static MockHttpServletRequestBuilder listNotificationsFor(String organisationId) {
        return get("/notifications")
            .header(TraderOrganisationHeaderFilter.ORGANISATION_ID_HEADER, organisationId);
    }

    @DynamicPropertySource
    static void setProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.data.mongodb.uri", MONGO_CONTAINER::getReplicaSetUrl);
        registry.add("spring.data.mongodb.ssl.enabled", () -> "false");
        registry.add("aws.sqs.notification.queue-url", () -> queueUrl);
        registry.add("aws.sqs.notification.wait-time-seconds", () -> "1");
        registry.add("app.aws.endpoint-override", FLOCI::getEndpoint);
        registry.add("app.aws.access-key-id", FLOCI::getAccessKey);
        registry.add("app.aws.secret-access-key", FLOCI::getSecretKey);
    }

    protected static String sendToSqs(String body, String messageGroupId) {
        return sendToSqs(body, messageGroupId, Map.of());
    }

    protected static String sendToSqs(String body, String messageGroupId, String correlationId) {
        return sendToSqs(body, messageGroupId, Map.of(
            NotificationSqsListener.CORRELATION_ID_ATTRIBUTE,
            MessageAttributeValue.builder().dataType("String").stringValue(correlationId).build()));
    }

    private static String sendToSqs(
        String body, String messageGroupId, Map<String, MessageAttributeValue> messageAttributes) {
        try (SqsClient sqs = localSqsClient()) {
            return sqs.sendMessage(SendMessageRequest.builder()
                .queueUrl(queueUrl)
                .messageBody(body)
                .messageGroupId(messageGroupId)
                .messageDeduplicationId(java.util.UUID.randomUUID().toString())
                .messageAttributes(messageAttributes)
                .build())
                .messageId();
        }
    }

    protected static void purgeQueue() {
        try (SqsClient sqs = localSqsClient()) {
            sqs.purgeQueue(PurgeQueueRequest.builder().queueUrl(queueUrl).build());
        } catch (PurgeQueueInProgressException e) {
            log.debug("Queue purge already in progress, skipping it", e);
        }
    }

    protected static void awaitQueueEmpty() {
        await().atMost(Duration.ofSeconds(30)).untilAsserted(() -> {
            try (SqsClient sqs = localSqsClient()) {
                var attrs = sqs.getQueueAttributes(GetQueueAttributesRequest.builder()
                    .queueUrl(queueUrl)
                    .attributeNames(
                        QueueAttributeName.APPROXIMATE_NUMBER_OF_MESSAGES,
                        QueueAttributeName.APPROXIMATE_NUMBER_OF_MESSAGES_NOT_VISIBLE)
                    .build()).attributes();
                int visible = Integer.parseInt(attrs.get(QueueAttributeName.APPROXIMATE_NUMBER_OF_MESSAGES));
                int inFlight = Integer.parseInt(attrs.get(QueueAttributeName.APPROXIMATE_NUMBER_OF_MESSAGES_NOT_VISIBLE));
                assertThat(visible + inFlight).isZero();
            }
        });
    }

    private static SqsClient localSqsClient() {
        return SqsClient.builder()
            .endpointOverride(URI.create(FLOCI.getEndpoint()))
            .region(Region.of(AWS_REGION))
            .credentialsProvider(StaticCredentialsProvider.create(
                AwsBasicCredentials.create(FLOCI.getAccessKey(), FLOCI.getSecretKey())))
            .build();
    }
}
