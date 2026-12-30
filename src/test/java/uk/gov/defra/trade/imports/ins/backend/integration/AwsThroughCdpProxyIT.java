package uk.gov.defra.trade.imports.ins.backend.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

import java.io.IOException;
import java.net.Proxy;
import java.net.ProxySelector;
import java.net.URI;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.images.builder.Transferable;
import software.amazon.awssdk.core.exception.SdkException;
import software.amazon.awssdk.services.sts.StsClient;
import uk.gov.defra.trade.imports.ins.backend.testsupport.ContainerImages;

@DirtiesContext
class AwsThroughCdpProxyIT extends IntegrationBase {

    private static final String UNREACHABLE_STS_HOST = "sts.invalid";
    private static final int SQUID_PORT = 3128;
    private static final String ACCESS_LOG = "/var/log/squid/access.log";

    @SuppressWarnings("resource")
    private static final GenericContainer<?> SQUID = new GenericContainer<>(
        ContainerImages.named("squid"))
        .withExposedPorts(SQUID_PORT)
        .withCopyToContainer(Transferable.of("""
            http_port %d
            http_access allow all
            cache deny all
            access_log stdio:%s
            """.formatted(SQUID_PORT, ACCESS_LOG)), "/etc/squid/squid.conf")
        .waitingFor(Wait.forListeningPort());

    static {
        SQUID.start();
    }

    @DynamicPropertySource
    static void registerCdpStsPath(DynamicPropertyRegistry registry) {
        registry.add("address-lookup.api-url", () -> "http://localhost:8087/addresses");
        registry.add("address-lookup.tenant-id", () -> "11111111-1111-1111-1111-111111111111");
        registry.add("address-lookup.oauth-token-url", () -> "http://localhost:8087/token");
        registry.add("address-lookup.client-id", () -> "22222222-2222-2222-2222-222222222222");
        registry.add("address-lookup.client-scope", () -> "33333333-3333-3333-3333-333333333333/.default");
        registry.add("address-lookup.sts-endpoint-override", () -> "https://" + UNREACHABLE_STS_HOST);
        registry.add("HTTP_PROXY",
            () -> "http://%s:%d".formatted(SQUID.getHost(), SQUID.getMappedPort(SQUID_PORT)));
    }

    @Autowired
    private StsClient addressLookupStsClient;

    @Test
    void startup_withHttpProxySet_leavesTheJvmWideProxySettingsUnset() {
        assertThat(List.of("http.proxyHost", "http.proxyPort", "https.proxyHost", "https.proxyPort"))
            .allSatisfy(property -> assertThat(System.getProperty(property)).as(property).isNull());
        assertThat(ProxySelector.getDefault().select(URI.create("https://" + UNREACHABLE_STS_HOST)))
            .containsExactly(Proxy.NO_PROXY);
    }

    @Test
    void getWebIdentityToken_shouldOpenAConnectTunnelThroughTheProxy() {
        assertThatThrownBy(() -> addressLookupStsClient.getWebIdentityToken(request -> request
            .audience("api://AzureADTokenExchange")
            .signingAlgorithm("RS256")
            .durationSeconds(900)))
            .isInstanceOf(SdkException.class);

        await().atMost(Duration.ofSeconds(30)).untilAsserted(() ->
            assertThat(squidAccessLog()).anyMatch(line -> line.contains("CONNECT " + UNREACHABLE_STS_HOST + ":443")));
    }

    private static List<String> squidAccessLog() throws IOException, InterruptedException {
        return SQUID.execInContainer("cat", ACCESS_LOG).getStdout().lines().toList();
    }
}
