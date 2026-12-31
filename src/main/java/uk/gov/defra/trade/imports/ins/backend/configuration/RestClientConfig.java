package uk.gov.defra.trade.imports.ins.backend.configuration;

import java.net.http.HttpClient;
import java.time.Duration;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.ClientHttpRequestFactory;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;
import uk.gov.defra.trade.imports.ins.backend.interceptor.TraceIdPropagationInterceptor;

/**
 * Builds the RestClient beans on one JDK {@link HttpClient}, which sends every request through
 * the outbound proxy {@link ProxyConfig} names and propagates {@code x-cdp-request-id}.
 */
@Configuration
@Slf4j
public class RestClientConfig {

  private final ClientHttpRequestFactory customRequestFactory;
  private final TraceIdPropagationInterceptor traceIdInterceptor;

  public RestClientConfig(
      TraceIdPropagationInterceptor traceIdInterceptor,
      ProxyConfig proxyConfig) {
    HttpClient httpClient = HttpClient.newBuilder()
        .proxy(proxyConfig.proxySelector())
        .connectTimeout(Duration.ofSeconds(10))
        .build();
    JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(httpClient);
    factory.setReadTimeout(Duration.ofSeconds(30));
    factory.enableCompression(false);

    this.customRequestFactory = factory;
    this.traceIdInterceptor = traceIdInterceptor;
    log.info("HTTP clients configured with the outbound proxy and trace ID propagation");
  }

  /**
   * A RestClient.Builder that sends through the outbound proxy and propagates the trace id.
   */
  @Bean
  public RestClient.Builder restClientBuilder() {
    log.debug("Creating RestClient.Builder with the outbound proxy and trace ID propagation");
    return RestClient.builder()
        .requestFactory(customRequestFactory)
        .requestInterceptor(traceIdInterceptor);
  }

  /**
   * A RestClient built from {@link #restClientBuilder()}.
   */
  @Bean
  public RestClient restClient(RestClient.Builder builder) {
    return builder.build();
  }
}
