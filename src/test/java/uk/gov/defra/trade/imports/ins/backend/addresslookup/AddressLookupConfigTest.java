package uk.gov.defra.trade.imports.ins.backend.addresslookup;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.headerDoesNotExist;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static uk.gov.defra.trade.imports.ins.backend.testsupport.CapturedLogs.loggedBy;
import static uk.gov.defra.trade.imports.ins.backend.testsupport.CapturedLogs.loggedLinesOf;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.spi.ILoggingEvent;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.security.oauth2.client.OAuth2ClientAutoConfiguration;
import org.springframework.boot.test.context.assertj.AssertableApplicationContext;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClient;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientManager;
import org.springframework.security.oauth2.client.registration.ClientRegistration;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.ClientAuthenticationMethod;
import org.springframework.security.oauth2.core.OAuth2AccessToken;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;
import software.amazon.awssdk.services.sts.StsClient;
import uk.gov.defra.trade.imports.ins.backend.configuration.ProxyConfig;
import uk.gov.defra.trade.imports.ins.backend.testsupport.CapturedLogs.LoggedLine;

class AddressLookupConfigTest {

    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
        .withBean(ObjectMapper.class, ObjectMapper::new)
        .withBean(RestClient.Builder.class, RestClient::builder)
        .withConfiguration(AutoConfigurations.of(OAuth2ClientAutoConfiguration.class))
        .withUserConfiguration(
            ProxyConfig.class, AddressLookupConfig.class, FederatedTokenConfig.class, AddressLookupController.class)
        .withPropertyValues(
            "aws.region=eu-west-2",
            "cdp.proxyUrl=",
            "address-lookup.api-url=http://localhost:8087/addresses",
            "address-lookup.tenant-id=11111111-1111-1111-1111-111111111111",
            "address-lookup.oauth-token-url=http://localhost:8087/token",
            "address-lookup.client-id=22222222-2222-2222-2222-222222222222",
            "address-lookup.client-scope=33333333-3333-3333-3333-333333333333/.default",
            "address-lookup.audience=api://AzureADTokenExchange",
            "address-lookup.signing-algorithm=RS256",
            "address-lookup.assertion-duration-seconds=900",
            "address-lookup.max-results=100",
            "address-lookup.default-postcode=SW1A 1AA");

    @Test
    void beans_shouldLoad_whenAddressLookupIsEnabled() {
        contextRunner.withPropertyValues("address-lookup.enabled=true")
            .run(context -> {
                assertThat(context).hasSingleBean(AddressLookupController.class);
                assertThat(context).hasSingleBean(AddressLookupClient.class);
                assertThat(context).hasSingleBean(OAuth2AuthorizedClientManager.class);
                assertThat(context).hasSingleBean(StsClient.class);
            });
    }

    @Test
    void clientRegistration_shouldComeFromTheAddressLookupSettings_whenAddressLookupIsEnabled() {
        contextRunner.withPropertyValues("address-lookup.enabled=true")
            .run(context -> {
                ClientRegistration registration = context.getBean(ClientRegistrationRepository.class)
                    .findByRegistrationId(FederatedTokenConfig.CLIENT_REGISTRATION_ID);

                assertThat(registration.getClientId()).isEqualTo("22222222-2222-2222-2222-222222222222");
                assertThat(registration.getScopes())
                    .containsExactly("33333333-3333-3333-3333-333333333333/.default");
                assertThat(registration.getProviderDetails().getTokenUri()).isEqualTo("http://localhost:8087/token");
                assertThat(registration.getClientAuthenticationMethod()).isEqualTo(ClientAuthenticationMethod.NONE);
                assertThat(registration.getAuthorizationGrantType())
                    .isEqualTo(AuthorizationGrantType.CLIENT_CREDENTIALS);
            });
    }

    @Test
    void beans_shouldBeAbsent_whenAddressLookupIsDisabled() {
        contextRunner.withPropertyValues("address-lookup.enabled=false")
            .run(AddressLookupConfigTest::assertAbsent);
    }

    @Test
    void beans_shouldBeAbsent_whenAddressLookupEnabledIsUnset() {
        contextRunner.run(AddressLookupConfigTest::assertAbsent);
    }

    @ParameterizedTest
    @ValueSource(strings = {"dev", "local"})
    void beans_shouldBeAbsent_whenTheDevOrLocalProfileIsActiveAndAddressLookupIsNotEnabled(String profile) {
        contextRunner.withPropertyValues("spring.profiles.active=" + profile)
            .run(AddressLookupConfigTest::assertAbsent);
    }

    @Test
    void beans_shouldBeAbsent_whenNoAddressLookupSettingsAreSet() {
        new ApplicationContextRunner()
            .withBean(ObjectMapper.class, ObjectMapper::new)
            .withConfiguration(AutoConfigurations.of(OAuth2ClientAutoConfiguration.class))
            .withUserConfiguration(AddressLookupConfig.class, AddressLookupController.class)
            .run(AddressLookupConfigTest::assertAbsent);
    }

    /**
     * The startup log distinguishes a real AWS STS from a simulator, and treats a blank override
     * as no override. All three cases load the same beans — only the logged value differs — so
     * these assert the context still comes up rather than the text itself.
     */
    @Test
    void beans_shouldLoad_whenStsEndpointOverrideIsSet() {
        contextRunner
            .withPropertyValues(
                "address-lookup.enabled=true",
                "address-lookup.sts-endpoint-override=http://localhost:8087/simulator/sts")
            .run(context -> {
                assertThat(context).hasSingleBean(AddressLookupClient.class);
                assertThat(context).hasSingleBean(StsClient.class);
            });
    }

    @Test
    void beans_shouldLoad_whenStsEndpointOverrideIsBlank() {
        contextRunner
            .withPropertyValues("address-lookup.enabled=true", "address-lookup.sts-endpoint-override=   ")
            .run(context -> {
                assertThat(context).hasSingleBean(AddressLookupClient.class);
                assertThat(context).hasSingleBean(StsClient.class);
            });
    }

    @Test
    void addressLookupClient_shouldLogTheEntraTenantIdAndTheSettingsUnderAFixedMessage_whenTheBeanIsCreated() {
        List<ILoggingEvent> lines = loggedBy(AddressLookupConfig.class, () ->
            contextRunner.withPropertyValues("address-lookup.enabled=true")
                .run(context -> assertThat(context).hasSingleBean(AddressLookupClient.class)));

        assertThat(loggedLinesOf(lines)).containsExactly(new LoggedLine(
            Level.INFO,
            "Address lookup enabled",
            Map.of("tenant.message",
                "apiUrl http://localhost:8087/addresses, "
                    + "entraTenantId 11111111-1111-1111-1111-111111111111, "
                    + "clientId 22222222-2222-2222-2222-222222222222, "
                    + "scope 33333333-3333-3333-3333-333333333333/.default, "
                    + "maxResults 100, "
                    + "stsEndpointOverride none (real AWS STS)")));
    }

    /**
     * The second interceptor exists to prove whether a bearer reached the gateway, so both of its
     * outcomes matter: a token resolved, and no token resolved at all.
     */
    @Test
    void addressLookupRestClient_shouldAttachTheBearer_whenATokenIsAuthorized() {
        // Given
        RestClient.Builder restClientBuilder = RestClient.builder();
        MockRestServiceServer mockServer = MockRestServiceServer.bindTo(restClientBuilder).build();
        mockServer.expect(method(HttpMethod.GET))
            .andExpect(header(HttpHeaders.AUTHORIZATION, "Bearer test-access-token"))
            .andRespond(withStatus(HttpStatus.NO_CONTENT));
        RestClient restClient = AddressLookupConfig.createAddressLookupRestClient(
            restClientBuilder, fixedTokenManager("test-access-token"), properties());

        // When
        restClient.get().uri("/addresses").retrieve().toBodilessEntity();

        // Then
        mockServer.verify();
    }

    @Test
    void addressLookupRestClient_shouldStillCall_whenNoTokenIsAuthorized() {
        // Given — a manager that authorizes nothing, so Spring Security attaches no header
        RestClient.Builder restClientBuilder = RestClient.builder();
        MockRestServiceServer mockServer = MockRestServiceServer.bindTo(restClientBuilder).build();
        mockServer.expect(method(HttpMethod.GET))
            .andExpect(headerDoesNotExist(HttpHeaders.AUTHORIZATION))
            .andRespond(withStatus(HttpStatus.NO_CONTENT));
        RestClient restClient = AddressLookupConfig.createAddressLookupRestClient(
            restClientBuilder, request -> null, properties());

        // When
        restClient.get().uri("/addresses").retrieve().toBodilessEntity();

        // Then
        mockServer.verify();
    }

    private static OAuth2AuthorizedClientManager fixedTokenManager(String tokenValue) {
        ClientRegistration registration = ClientRegistration
            .withRegistrationId(FederatedTokenConfig.CLIENT_REGISTRATION_ID)
            .clientId("22222222-2222-2222-2222-222222222222")
            .clientAuthenticationMethod(ClientAuthenticationMethod.NONE)
            .authorizationGrantType(AuthorizationGrantType.CLIENT_CREDENTIALS)
            .tokenUri("http://localhost:8087/token")
            .build();
        OAuth2AccessToken accessToken = new OAuth2AccessToken(
            OAuth2AccessToken.TokenType.BEARER, tokenValue, Instant.now(), Instant.now().plusSeconds(3600));
        return request -> new OAuth2AuthorizedClient(registration, "address-lookup", accessToken);
    }

    private static AddressLookupProperties properties() {
        return new AddressLookupProperties(
            "http://localhost:8087/addresses",
            "http://localhost:8087/token",
            "11111111-1111-1111-1111-111111111111",
            "22222222-2222-2222-2222-222222222222",
            "33333333-3333-3333-3333-333333333333/.default",
            "api://AzureADTokenExchange",
            "RS256",
            900,
            100,
            "SW1A 1AA",
            null);
    }

    private static void assertAbsent(AssertableApplicationContext context) {
        assertThat(context).doesNotHaveBean(AddressLookupController.class);
        assertThat(context).doesNotHaveBean(AddressLookupClient.class);
        assertThat(context).doesNotHaveBean(OAuth2AuthorizedClientManager.class);
        assertThat(context).doesNotHaveBean(StsClient.class);
    }
}
