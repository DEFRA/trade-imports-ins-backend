package uk.gov.defra.trade.imports.ins.backend.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import io.floci.testcontainers.FlociContainer;
import java.io.ByteArrayInputStream;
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
import java.util.concurrent.TimeUnit;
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
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.iam.IamClient;
import software.amazon.awssdk.services.sqs.SqsAsyncClient;
import software.amazon.awssdk.services.sts.StsClient;
import software.amazon.awssdk.services.sts.model.GetWebIdentityTokenResponse;
import uk.gov.defra.trade.imports.ins.backend.testsupport.ContainerImages;

@DirtiesContext
class AwsThroughCdpProxyIT extends IntegrationBase {

    private static final String FLOCI_TLS_HOST = "localhost.floci.io";
    private static final int HTTPS_PORT = 443;
    private static final int SQUID_PORT = 3128;
    private static final char[] TRUST_STORE_PASSWORD = "changeit".toCharArray();
    private static final List<String> JVM_TRUST_STORE_PROPERTIES = List.of(
        "javax.net.ssl.trustStore", "javax.net.ssl.trustStorePassword", "javax.net.ssl.trustStoreType");

    private static final Network NETWORK = Network.newNetwork();

    @SuppressWarnings("resource")
    private static final FlociContainer FLOCI_OVER_TLS = new FlociContainer(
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

    static {
        Startables.deepStart(FLOCI_OVER_TLS, SQUID).join();
        trustOnlyCertificatesIssuedBy(FLOCI_OVER_TLS.getTlsCertificate());
        enableOutboundWebIdentityFederation();
    }

    @DynamicPropertySource
    static void registerCdpStsPath(DynamicPropertyRegistry registry) {
        registry.add("address-lookup.enabled", () -> "true");
        registry.add("address-lookup.api-url", () -> "http://localhost:8087/addresses");
        registry.add("address-lookup.tenant-id", () -> "11111111-1111-1111-1111-111111111111");
        registry.add("address-lookup.oauth-token-url", () -> "http://localhost:8087/token");
        registry.add("address-lookup.client-id", () -> "22222222-2222-2222-2222-222222222222");
        registry.add("address-lookup.client-scope", () -> "33333333-3333-3333-3333-333333333333/.default");
        registry.add("address-lookup.sts-endpoint-override", () -> "https://" + FLOCI_TLS_HOST);
        registry.add("HTTP_PROXY",
            () -> "http://%s:%d".formatted(SQUID.getHost(), SQUID.getMappedPort(SQUID_PORT)));
    }

    @AfterAll
    static void restoreJvmTrustStore() {
        JVM_TRUST_STORE_PROPERTIES.forEach(System::clearProperty);
    }

    @Autowired
    private StsClient addressLookupStsClient;

    @Autowired
    private SqsAsyncClient sqsAsyncClient;

    @Test
    void startup_withHttpProxySet_leavesTheJvmWideProxySettingsUnset() {
        assertThat(List.of("http.proxyHost", "http.proxyPort", "https.proxyHost", "https.proxyPort"))
            .allSatisfy(property -> assertThat(System.getProperty(property)).as(property).isNull());
        assertThat(ProxySelector.getDefault().select(URI.create("https://" + FLOCI_TLS_HOST)))
            .containsExactly(Proxy.NO_PROXY);
    }

    @Test
    void listQueues_withHttpProxyPropertyPointingAtSquid_reachesTheQueueWithSquidLoggingNothing() throws Exception {
        String sqsAuthority = URI.create(FLOCI.getEndpoint()).getAuthority();

        assertThat(sqsAsyncClient.listQueues().get(30, TimeUnit.SECONDS).queueUrls()).contains(queueUrl);
        assertThat(squidAccessLog()).noneMatch(line -> line.contains(sqsAuthority));
    }

    @Test
    void getWebIdentityToken_shouldMintAToken_whenStsIsReachedOverHttpsThroughTheProxy() throws Exception {
        long tunnelsBefore = tunnelsToFloci();

        GetWebIdentityTokenResponse token = addressLookupStsClient.getWebIdentityToken(request -> request
            .audience("api://AzureADTokenExchange")
            .signingAlgorithm("RS256")
            .durationSeconds(900));

        assertThat(token.webIdentityToken()).isNotBlank();
        await().atMost(Duration.ofSeconds(30)).untilAsserted(() ->
            assertThat(tunnelsToFloci()).isGreaterThan(tunnelsBefore));
    }

    private static List<String> squidAccessLog() throws IOException, InterruptedException {
        return SQUID.execInContainer("cat", "/var/log/squid/access.log").getStdout().lines().toList();
    }

    private static long tunnelsToFloci() throws IOException, InterruptedException {
        return squidAccessLog().stream()
            .filter(line -> line.contains("TCP_TUNNEL/200")
                && line.contains("CONNECT " + FLOCI_TLS_HOST + ":" + HTTPS_PORT))
            .count();
    }

    private static void enableOutboundWebIdentityFederation() {
        try (IamClient iam = IamClient.builder()
            .endpointOverride(URI.create(FLOCI_OVER_TLS.getEndpoint()))
            .region(Region.of(AWS_REGION))
            .credentialsProvider(StaticCredentialsProvider.create(
                AwsBasicCredentials.create(FLOCI_OVER_TLS.getAccessKey(), FLOCI_OVER_TLS.getSecretKey())))
            .build()) {
            iam.enableOutboundWebIdentityFederation(request -> { });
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
