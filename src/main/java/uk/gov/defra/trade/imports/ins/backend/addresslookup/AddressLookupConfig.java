package uk.gov.defra.trade.imports.ins.backend.addresslookup;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.io.IOException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpRequest;
import org.springframework.http.client.ClientHttpRequestExecution;
import org.springframework.http.client.ClientHttpResponse;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientManager;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientService;
import org.springframework.security.oauth2.client.web.client.OAuth2ClientHttpRequestInterceptor;
import org.springframework.web.client.RestClient;
import uk.gov.defra.trade.imports.ins.backend.logging.LogFields;
import uk.gov.defra.trade.imports.ins.backend.logging.NamedValuesText;

/**
 * Builds the address lookup client, with its token chain from {@link FederatedTokenConfig}, only
 * when {@code address-lookup.enabled} is {@code true}.
 */
@Configuration
@ConditionalOnProperty(prefix = "address-lookup", name = "enabled", havingValue = "true")
@EnableConfigurationProperties(AddressLookupProperties.class)
@Import(FederatedTokenConfig.class)
@Slf4j
class AddressLookupConfig {

    private static final Authentication ADDRESS_LOOKUP_PRINCIPAL = new AnonymousAuthenticationToken(
        FederatedTokenConfig.CLIENT_REGISTRATION_ID,
        FederatedTokenConfig.CLIENT_REGISTRATION_ID,
        AuthorityUtils.createAuthorityList("ROLE_ANONYMOUS"));

    @Bean
    AddressLookupClient addressLookupClient(
        RestClient.Builder restClientBuilder,
        OAuth2AuthorizedClientManager addressLookupAuthorizedClientManager,
        OAuth2AuthorizedClientService addressLookupAuthorizedClientService,
        AddressLookupProperties properties,
        ObjectMapper objectMapper,
        ObjectProvider<MeterRegistry> meterRegistry) {
        LogFields.withTenantMessage(
                log.atInfo(),
                NamedValuesText.of(
                    "apiUrl", properties.apiUrl(),
                    "entraTenantId", properties.tenantId(),
                    "clientId", properties.clientId(),
                    "scope", properties.clientScope(),
                    "maxResults", properties.maxResults(),
                    "stsEndpointOverride",
                    properties.stsEndpointOverride() == null
                            || properties.stsEndpointOverride().isBlank()
                        ? "none (real AWS STS)"
                        : properties.stsEndpointOverride()))
            .log("Address lookup enabled");
        return new AddressLookupClient(
            createAddressLookupRestClient(
                restClientBuilder.clone(), addressLookupAuthorizedClientManager, properties),
            properties,
            new AddressLookupMapper(objectMapper),
            addressLookupAuthorizedClientService,
            new AddressLookupMetrics(meterRegistry.getIfAvailable(SimpleMeterRegistry::new)));
    }

    static RestClient createAddressLookupRestClient(
        RestClient.Builder restClientBuilder,
        OAuth2AuthorizedClientManager authorizedClientManager,
        AddressLookupProperties properties) {
        OAuth2ClientHttpRequestInterceptor oauthInterceptor =
            new OAuth2ClientHttpRequestInterceptor(authorizedClientManager);
        oauthInterceptor.setClientRegistrationIdResolver(request -> FederatedTokenConfig.CLIENT_REGISTRATION_ID);
        oauthInterceptor.setPrincipalResolver(request -> ADDRESS_LOOKUP_PRINCIPAL);
        return restClientBuilder
            .baseUrl(properties.apiUrl())
            .requestInterceptor(oauthInterceptor)
            .requestInterceptor(AddressLookupConfig::logAuthorizationSchemeAndTokenLength)
            .build();
    }

    private static ClientHttpResponse logAuthorizationSchemeAndTokenLength(
        HttpRequest request, byte[] body, ClientHttpRequestExecution execution) throws IOException {
        String authorization = request.getHeaders().getFirst(HttpHeaders.AUTHORIZATION);
        LogFields.withTenantMessage(
                log.atInfo(),
                NamedValuesText.of(
                    "authorizationScheme",
                    authorization == null ? "ABSENT" : authorization.split(" ")[0],
                    "tokenLength",
                    authorization == null ? null : authorization.length() - 7))
            .log("Calling the lookup");
        return execution.execute(request, body);
    }
}
