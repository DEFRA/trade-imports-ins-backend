package uk.gov.defra.trade.imports.ins.backend.configuration;

import static org.assertj.core.api.Assertions.assertThat;

import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.web.client.RestClient;
import uk.gov.defra.trade.imports.ins.backend.interceptor.TraceIdPropagationInterceptor;

class RestClientConfigTest {

    private final AtomicReference<Headers> receivedHeaders = new AtomicReference<>();
    private HttpServer server;

    @BeforeEach
    void startServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/", exchange -> {
            receivedHeaders.set(exchange.getRequestHeaders());
            exchange.sendResponseHeaders(204, -1);
            exchange.close();
        });
        server.start();
    }

    @AfterEach
    void stopServer() {
        server.stop(0);
    }

    @Test
    void restClient_shouldSendNoAcceptEncodingHeader() {
        RestClientConfig config = new RestClientConfig(
            new TraceIdPropagationInterceptor("x-cdp-request-id"), new ProxyConfig(""));
        RestClient restClient = config.restClient(config.restClientBuilder());

        restClient.get()
            .uri("http://127.0.0.1:%d/anything".formatted(server.getAddress().getPort()))
            .retrieve()
            .toBodilessEntity();

        assertThat(receivedHeaders.get().keySet()).noneMatch("accept-encoding"::equalsIgnoreCase);
    }
}
