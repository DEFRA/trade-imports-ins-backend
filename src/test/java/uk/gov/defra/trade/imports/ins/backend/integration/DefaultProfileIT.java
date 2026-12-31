package uk.gov.defra.trade.imports.ins.backend.integration;

import static org.assertj.core.api.Assertions.assertThat;

import org.bson.Document;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.resttestclient.TestRestTemplate;
import org.springframework.boot.resttestclient.autoconfigure.AutoConfigureTestRestTemplate;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.core.env.Environment;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.index.IndexInfo;
import org.springframework.http.HttpStatus;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.images.builder.Transferable;
import uk.gov.defra.trade.imports.ins.backend.addresslookup.AddressLookupProperties;
import uk.gov.defra.trade.imports.ins.backend.notification.AggregatedNotification;
import uk.gov.defra.trade.imports.ins.backend.testsupport.ContainerImages;
import uk.gov.defra.trade.imports.ins.backend.testsupport.LocalhostTlsCertificate;

@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = "logging.config=classpath:logback-integration-test.xml")
@AutoConfigureTestRestTemplate
class DefaultProfileIT {

    private static final int MONGO_PORT = 27017;
    private static final String CERTIFICATE_KEY_FILE = "/etc/mongo/tls/localhost.pem";
    private static final String CA_FILE = "/etc/mongo/tls/ca.pem";
    private static final LocalhostTlsCertificate CERTIFICATE = LocalhostTlsCertificate.create();

    @SuppressWarnings("resource")
    private static final GenericContainer<?> MONGO_REQUIRING_TLS = new GenericContainer<>(
        ContainerImages.named("mongo"))
        .withExposedPorts(MONGO_PORT)
        .withCopyToContainer(Transferable.of(CERTIFICATE.certificateAndKeyPem()), CERTIFICATE_KEY_FILE)
        .withCopyToContainer(Transferable.of(CERTIFICATE.certificatePem()), CA_FILE)
        .withCommand("--tlsMode", "requireTLS", "--tlsCertificateKeyFile", CERTIFICATE_KEY_FILE,
            "--tlsCAFile", CA_FILE, "--tlsAllowConnectionsWithoutCertificates")
        .waitingFor(Wait.forLogMessage(".*Waiting for connections.*", 1));

    static {
        MONGO_REQUIRING_TLS.start();
    }

    @DynamicPropertySource
    static void cdpVariables(DynamicPropertyRegistry registry) {
        registry.add("MONGO_URI", () -> "mongodb://%s:%d/?tls=true".formatted(
            MONGO_REQUIRING_TLS.getHost(), MONGO_REQUIRING_TLS.getMappedPort(MONGO_PORT)));
        registry.add("TRUSTSTORE_CDP_ROOT_CA", CERTIFICATE::base64CertificatePem);
        registry.add("ENVIRONMENT", () -> "dev");
        registry.add("AWS_EMF_ENVIRONMENT", () -> "Local");
        registry.add("NOTIFICATION_SQS_QUEUE_URL",
            () -> "https://sqs.eu-west-2.amazonaws.com/000000000000/trade_imports_animals_eu_notifications_ins_backend.fifo");
        registry.add("address-lookup.api-url",
            () -> "https://dev-api-gateway.azure.defra.cloud/api/address-lookup/v2.1/addresses");
        registry.add("ADDRESS_LOOKUP_OAUTH_TOKEN_URL",
            () -> "https://login.microsoftonline.com/00000000-0000-0000-0000-000000000000/oauth2/v2.0/token");
        registry.add("ADDRESS_LOOKUP_TENANT_ID", () -> "00000000-0000-0000-0000-000000000000");
        registry.add("ADDRESS_LOOKUP_CLIENT_ID", () -> "00000000-0000-0000-0000-000000000000");
        registry.add("ADDRESS_LOOKUP_CLIENT_SCOPE", () -> "api://00000000-0000-0000-0000-000000000000/.default");
    }

    @Autowired
    private Environment environment;

    @Autowired
    private MongoTemplate mongoTemplate;

    @Autowired
    private AddressLookupProperties addressLookupProperties;

    @Autowired
    private ApplicationContext applicationContext;

    @Autowired
    private TestRestTemplate restTemplate;

    @Test
    void bindsTheAddressLookupSettingsFromTheCdpVariableNames() {
        assertThat(addressLookupProperties.apiUrl())
            .isEqualTo("https://dev-api-gateway.azure.defra.cloud/api/address-lookup/v2.1/addresses");
        assertThat(addressLookupProperties.oauthTokenUrl())
            .isEqualTo("https://login.microsoftonline.com/00000000-0000-0000-0000-000000000000/oauth2/v2.0/token");
        assertThat(addressLookupProperties.tenantId()).isEqualTo("00000000-0000-0000-0000-000000000000");
        assertThat(addressLookupProperties.clientId()).isEqualTo("00000000-0000-0000-0000-000000000000");
        assertThat(addressLookupProperties.clientScope())
            .isEqualTo("api://00000000-0000-0000-0000-000000000000/.default");
    }

    @Test
    void startsWithNoProfileActive() {
        assertThat(environment.getActiveProfiles()).isEmpty();
    }

    @Test
    void reachesMongoOverTlsTrustingTheCdpRootCertificate() {
        Document reply = mongoTemplate.executeCommand(new Document("ping", 1));

        assertThat(reply.get("ok", Number.class).intValue()).isEqualTo(1);
    }

    @Test
    void usesTheConfiguredDatabaseWhenOnlyTheMongoUriIsSet() {
        assertThat(mongoTemplate.getDb().getName()).isEqualTo("trade-imports-ins-backend");
    }

    @Test
    void createsTheNotificationIndexesAtStartup() {
        assertThat(mongoTemplate.indexOps(AggregatedNotification.class).getIndexInfo())
            .extracting(IndexInfo::getName)
            .contains(AggregatedNotification.ORGANISATION_STATUS_SORT_INDEX, "referenceNumber");
    }

    @Test
    void registersNoMongoHealthCheck() {
        assertThat(applicationContext.containsBean("mongoHealthContributor")).isFalse();
        assertThat(applicationContext.containsBean("mongoHealthIndicator")).isFalse();
    }

    @Test
    void answersNotFoundForTheApiDocsAndSwaggerUi() {
        assertThat(restTemplate.getForEntity("/v3/api-docs", String.class).getStatusCode())
            .isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(restTemplate.getForEntity("/swagger-ui/index.html", String.class).getStatusCode())
            .isEqualTo(HttpStatus.NOT_FOUND);
    }
}
