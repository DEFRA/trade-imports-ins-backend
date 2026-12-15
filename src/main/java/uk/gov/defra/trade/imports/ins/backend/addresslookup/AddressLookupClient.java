package uk.gov.defra.trade.imports.ins.backend.addresslookup;

import java.io.IOException;
import java.time.Duration;
import java.util.Arrays;
import java.util.stream.Stream;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpHeaders;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientService;
import org.springframework.security.oauth2.core.OAuth2AuthorizationException;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import software.amazon.awssdk.core.exception.SdkException;
import uk.gov.defra.trade.imports.ins.backend.logging.LogFields;
import uk.gov.defra.trade.imports.ins.backend.logging.NamedValuesText;

@Slf4j
class AddressLookupClient {

    private final RestClient restClient;
    private final AddressLookupProperties properties;
    private final AddressLookupMapper mapper;
    private final OAuth2AuthorizedClientService authorizedClientService;
    private final AddressLookupMetrics metrics;

    AddressLookupClient(
        RestClient restClient,
        AddressLookupProperties properties,
        AddressLookupMapper mapper,
        OAuth2AuthorizedClientService authorizedClientService,
        AddressLookupMetrics metrics) {
        this.restClient = restClient;
        this.properties = properties;
        this.mapper = mapper;
        this.authorizedClientService = authorizedClientService;
        this.metrics = metrics;
    }

    AddressLookupResponse lookupByPostcode(String postcode) {
        return searchAndRecordMetrics(AddressLookupResponse.Mode.POSTCODE, postcode);
    }

    AddressLookupResponse lookupByFind(String find) {
        return searchAndRecordMetrics(AddressLookupResponse.Mode.FIND, find);
    }

    private AddressLookupResponse searchAndRecordMetrics(AddressLookupResponse.Mode mode, String term) {
        AddressLookupResponse response = runSearch(mode, term);
        metrics.recordSearch(response);
        return response;
    }

    private AddressLookupResponse runSearch(AddressLookupResponse.Mode mode, String term) {
        AddressLookupResponse.Query query = new AddressLookupResponse.Query(mode, term);
        long start = System.currentTimeMillis();
        LookupTimingsRecorder.start();
        try {
            AddressLookupResponse response = get(query);
            if (response.failureReason() == AddressLookupResponse.FailureReason.HTTP_401) {
                response = retryWithAFreshToken(query);
            }
            LogFields.withTenantMessage(
                    log.atInfo()
                        .addKeyValue(
                            LogFields.EVENT_DURATION,
                            Duration.ofMillis(System.currentTimeMillis() - start).toNanos()),
                    searchedByMessage(
                        mode,
                        "outcome", response.outcome(),
                        "results", response.returnedResults()))
                .log("Address lookup completed");
            return response.withTimings(LookupTimingsRecorder.finish());
        } catch (ResourceAccessException ex) {
            LogFields.withTenantMessage(log.atWarn(), searchedByMessage(mode))
                .setCause(ex)
                .log("Address lookup timed out or was unreachable");
            return AddressLookupResponse.failed(query, AddressLookupResponse.FailureReason.TIMEOUT)
                .withTimings(LookupTimingsRecorder.finish());
        } catch (OAuth2AuthorizationException ex) {
            LogFields.withTenantMessage(log.atWarn(), searchedByMessage(mode))
                .setCause(ex)
                .log("Address lookup token exchange failed");
            return AddressLookupResponse.failed(query, AddressLookupResponse.FailureReason.TOKEN_FAILED)
                .withTimings(LookupTimingsRecorder.finish());
        } catch (SdkException ex) {
            LogFields.withTenantMessage(log.atWarn(), searchedByMessage(mode))
                .setCause(ex)
                .log("Address lookup could not mint an STS assertion");
            return AddressLookupResponse.failed(query, AddressLookupResponse.FailureReason.STS_FAILED)
                .withTimings(LookupTimingsRecorder.finish());
        }
    }

    private static String searchedByMessage(
        AddressLookupResponse.Mode mode, Object... furtherNamesAndValues) {
        return NamedValuesText.of(
            Stream.concat(
                    Stream.of("searchedBy", mode.parameterName()),
                    Arrays.stream(furtherNamesAndValues))
                .toArray());
    }

    private AddressLookupResponse get(AddressLookupResponse.Query query) {
        long start = System.currentTimeMillis();
        try {
            return restClient.get()
                .uri(uriBuilder -> uriBuilder
                    .queryParam(query.mode().parameterName(), query.term())
                    .queryParam("maxresults", properties.maxResults())
                    .build())
                .exchange((request, httpResponse) -> map(query, httpResponse));
        } finally {
            LookupTimingsRecorder.recordLookup(System.currentTimeMillis() - start);
        }
    }

    private AddressLookupResponse retryWithAFreshToken(AddressLookupResponse.Query query) {
        log.warn("Address lookup was refused with 401; evicting the cached token and retrying once");
        authorizedClientService.removeAuthorizedClient(
            FederatedTokenConfig.CLIENT_REGISTRATION_ID, FederatedTokenConfig.CLIENT_REGISTRATION_ID);
        return get(query);
    }

    private AddressLookupResponse map(
        AddressLookupResponse.Query query, RestClient.RequestHeadersSpec.ConvertibleClientHttpResponse response)
        throws IOException {
        String body = response.bodyTo(String.class);
        String responseBody = body != null ? body : "";
        if (!response.getStatusCode().is2xxSuccessful()) {
            logRefusal(response.getStatusCode().value(), response.getHeaders());
        }
        return mapper.map(query, response.getStatusCode(), response.getHeaders().getContentType(), responseBody);
    }

    private void logRefusal(int status, HttpHeaders headers) {
        LogFields.withTenantMessage(
                log.atWarn().addKeyValue(LogFields.HTTP_RESPONSE_STATUS_CODE, status),
                NamedValuesText.of("wwwAuthenticate", headers.getFirst(HttpHeaders.WWW_AUTHENTICATE)))
            .log("Address lookup refused the call");
    }
}
