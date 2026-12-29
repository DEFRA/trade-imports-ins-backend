package uk.gov.defra.trade.imports.ins.backend.configuration;

import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.web.client.RestTemplateBuilder;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.ClientHttpRequestFactory;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestTemplate;
import uk.gov.defra.trade.imports.ins.backend.interceptor.TraceIdPropagationInterceptor;

import java.net.http.HttpClient;
import java.time.Duration;

/**
 * Builds the RestClient and RestTemplate beans on one JDK {@link HttpClient}, which sends every
 * request through the outbound proxy {@link ProxyConfig} names and propagates
 * {@code x-cdp-request-id}.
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

    this.customRequestFactory = factory;
    this.traceIdInterceptor = traceIdInterceptor;
    log.info("HTTP clients configured with the outbound proxy and trace ID propagation");
  }

  /**
   * Creates a RestClient.Builder configured with the outbound proxy and trace ID propagation.
   * RestClient is the modern, recommended HTTP client for Spring Boot 3.2+.
   *
   * <p>Usage:
   *
   * <pre>{@code
   * @Service
   * public class MyService {
   *     private final RestClient restClient;
   *
   *     public MyService(RestClient.Builder builder) {
   *         this.restClient = builder
   *             .baseUrl("https://my-service.example.com")
   *             .build();
   *     }
   * }
   * }</pre>
   */
  @Bean
  public RestClient.Builder restClientBuilder() {
    log.debug("Creating RestClient.Builder with the outbound proxy and trace ID propagation");
    return RestClient.builder()
        .requestFactory(customRequestFactory)
        .requestInterceptor(traceIdInterceptor);
  }

  /**
   * Default RestClient bean configured with the outbound proxy and trace ID propagation.
   * Applications can inject this bean directly.
   */
  @Bean
  public RestClient restClient(RestClient.Builder builder) {
    return builder.build();
  }

  /**
   * Creates a RestTemplateBuilder configured with the outbound proxy and trace ID propagation.
   * RestTemplate is the legacy HTTP client, maintained for backward compatibility.
   */
  @Bean
  public RestTemplateBuilder restTemplateBuilder() {
    log.debug("Creating RestTemplateBuilder with the outbound proxy and trace ID propagation");
    return new RestTemplateBuilder()
        .requestFactory(() -> customRequestFactory)
        .interceptors(traceIdInterceptor);
  }

  /**
   * Default RestTemplate bean configured with the outbound proxy and trace ID propagation.
   * Applications can inject this bean or use the RestTemplateBuilder.
   */
  @Bean
  public RestTemplate restTemplate(RestTemplateBuilder builder) {
    return builder.build();
  }
}
